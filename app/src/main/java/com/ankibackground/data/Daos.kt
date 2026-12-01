package com.ankibackground.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

private const val AUDIO_READY = "(audioSignature = '$RECORDED_AUDIO_SIGNATURE' OR " +
    "audioSignature = :signature OR (:signature = '$CACHED_AUDIO_SIGNATURE' AND audioSignature IS NOT NULL))"
private const val DECK_ORDER = "ORDER BY MAX(importedAt, selectedAt) DESC, id"
private const val ACTIVE_DECK = "deckId = COALESCE((SELECT id FROM decks $DECK_ORDER LIMIT 1), deckId)"
private const val LEARNING = "fsrsState IN (1, 3)"
private const val DUE_NOW = "(suspended = 0 AND fsrsState != 0 AND due < :nextDayStart AND " +
    "(due <= :now OR fsrsState = 2 OR lastReview < :dayStart))"
private const val LEARN_AHEAD = "(suspended = 0 AND $LEARNING AND due <= :learnAheadLimit AND due < :nextDayStart)"
private const val STUDY_DUE = "($DUE_NOW OR $LEARN_AHEAD)"
// First grades written by earlier versions carried a midnight-based date label.
private const val INTRODUCED_TODAY = "(id IN (SELECT cardId FROM reviews WHERE wasNew " +
    "AND ratedAt >= :dayStart AND ratedAt < :nextDayStart) OR (introducedOn = :day " +
    "AND NOT EXISTS (SELECT 1 FROM reviews WHERE cardId = cards.id AND wasNew)))"

data class StudyCounts(
    val total: Int,
    val due: Int,
    val newCards: Int,
    val introducedToday: Int,
    val prepared: Int,
    val preparedDue: Int,
    val preparedNew: Int
)

data class LibraryClockBoundary(val lastDue: Long?, val lastLearningDue: Long?)

data class AudioStudyCandidate(
    @Embedded val card: CardEntity,
    val dueNow: Boolean,
    val learnAhead: Boolean
)

@Dao
interface CardDao {
    @Query("SELECT * FROM cards WHERE id > :after ORDER BY id LIMIT 256")
    suspend fun backupBatch(after: Long): List<CardEntity>

    @Query("SELECT * FROM decks $DECK_ORDER LIMIT 1")
    suspend fun queueDeck(): DeckEntity?

    @Query("SELECT wasNew FROM reviews JOIN cards ON cards.id = reviews.cardId WHERE $ACTIVE_DECK ORDER BY ratedAt DESC, reviews.rowid DESC LIMIT 1")
    suspend fun lastGradeWasNew(): Boolean?

    @Query("SELECT * FROM cards ORDER BY sortIndex, id")
    suspend fun all(): List<CardEntity>

    @Query("SELECT * FROM cards WHERE $ACTIVE_DECK ORDER BY sortIndex, id")
    suspend fun allForActiveDeck(): List<CardEntity>

    @Query("SELECT * FROM cards WHERE deckId = :deckId ORDER BY sortIndex, id")
    suspend fun allForDeck(deckId: Long): List<CardEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM cards WHERE deckId = :deckId AND audioPreparationError IS NOT NULL)")
    suspend fun hasAudioPreparationFailures(deckId: Long): Boolean

    @Query(
        "SELECT *, $DUE_NOW AS dueNow, $LEARN_AHEAD AS learnAhead " +
            "FROM cards WHERE deckId = :deckId ORDER BY sortIndex, id"
    )
    suspend fun preparationCandidates(
        deckId: Long, now: Long, dayStart: Long, nextDayStart: Long, learnAheadLimit: Long
    ): List<AudioStudyCandidate>

    @Query(
        "SELECT *, $DUE_NOW AS dueNow, $LEARN_AHEAD AS learnAhead FROM cards " +
            "WHERE (deckId = :deckId OR (:deckId IS NULL AND $ACTIVE_DECK)) AND $AUDIO_READY"
    )
    fun observeAudioCandidates(
        deckId: Long?, now: Long, dayStart: Long, nextDayStart: Long, learnAheadLimit: Long, signature: String?
    ): Flow<List<AudioStudyCandidate>>

    @Query("SELECT sourceLanguage FROM cards WHERE deckId = :deckId ORDER BY sortIndex, id LIMIT 1")
    fun observeSourceLanguageForDeck(deckId: Long): Flow<String?>

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun byId(id: Long): CardEntity?

    @Query("SELECT * FROM cards WHERE sourceKey = :sourceKey")
    suspend fun bySourceKey(sourceKey: String): CardEntity?

    @Query(
        "SELECT (SELECT MAX(due) FROM cards WHERE deckId = :deckId AND suspended = 0 " +
            "AND fsrsState != 0 AND due <= :now) AS lastDue, " +
            "(SELECT MAX(due) FROM cards WHERE deckId = :deckId AND suspended = 0 " +
            "AND $LEARNING AND due <= :aheadLimit) AS lastLearningDue"
    )
    suspend fun libraryClockBoundary(deckId: Long, now: Long, aheadLimit: Long): LibraryClockBoundary

    @Query("SELECT MIN(due) FROM cards WHERE deckId = :deckId AND fsrsState != 0 AND NOT suspended AND due > :now")
    fun observeNextRepeat(deckId: Long, now: Long): Flow<Long?>

    @Query("SELECT MIN(due) FROM cards WHERE deckId = :deckId AND fsrsState != 0 AND NOT suspended AND due > :now")
    suspend fun nextRepeat(deckId: Long, now: Long): Long?

    @Query(
        "SELECT * FROM cards WHERE $ACTIVE_DECK AND $AUDIO_READY AND $DUE_NOW " +
            "ORDER BY CASE WHEN $LEARNING AND due <= :now THEN 0 ELSE 1 END, due, sortIndex, id LIMIT :limit OFFSET :offset"
    )
    suspend fun preparedDueCandidates(
        now: Long, dayStart: Long, nextDayStart: Long, signature: String?, limit: Int, offset: Int
    ): List<CardEntity>

    @Query(
        "SELECT * FROM cards WHERE $ACTIVE_DECK AND $AUDIO_READY AND suspended = 0 AND fsrsState = 0 " +
            "ORDER BY sortIndex, id LIMIT :limit OFFSET :offset"
    )
    suspend fun preparedNewCandidates(signature: String?, limit: Int, offset: Int): List<CardEntity>

    @Query(
        "SELECT * FROM cards WHERE $ACTIVE_DECK AND $AUDIO_READY AND $LEARN_AHEAD " +
            "ORDER BY id = :justReviewedId, due, sortIndex, id LIMIT :limit OFFSET :offset"
    )
    suspend fun preparedLearningCandidates(
        learnAheadLimit: Long,
        nextDayStart: Long,
        signature: String?,
        justReviewedId: Long?,
        limit: Int,
        offset: Int
    ): List<CardEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM cards WHERE $ACTIVE_DECK " +
            "AND ($STUDY_DUE OR (:allowNew AND suspended = 0 AND fsrsState = 0)))"
    )
    suspend fun hasEligibleCards(
        now: Long,
        dayStart: Long,
        nextDayStart: Long,
        learnAheadLimit: Long,
        allowNew: Boolean
    ): Boolean

    @Query("SELECT COUNT(*) FROM cards WHERE $ACTIVE_DECK AND $INTRODUCED_TODAY")
    suspend fun introducedOn(day: String, dayStart: Long, nextDayStart: Long): Int

    @Query("SELECT COUNT(*) FROM cards")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM cards WHERE deckId = :deckId")
    suspend fun countForDeck(deckId: Long): Int

    @Query("SELECT COUNT(*) FROM cards WHERE $ACTIVE_DECK AND suspended = 0 AND fsrsState = 0")
    suspend fun newCount(): Int

    @Query(
        """
        SELECT COUNT(*) AS total,
            COUNT(CASE WHEN $STUDY_DUE THEN 1 END) AS due,
            COUNT(CASE WHEN suspended = 0 AND fsrsState = 0 THEN 1 END) AS newCards,
            COUNT(CASE WHEN $INTRODUCED_TODAY THEN 1 END) AS introducedToday,
            COUNT(CASE WHEN $AUDIO_READY THEN 1 END) AS prepared,
            COUNT(CASE WHEN $AUDIO_READY AND $STUDY_DUE THEN 1 END)
                AS preparedDue,
            COUNT(CASE WHEN $AUDIO_READY AND suspended = 0 AND fsrsState = 0 THEN 1 END)
                AS preparedNew
        FROM cards
        WHERE deckId = :deckId OR (:deckId IS NULL AND $ACTIVE_DECK)
        """
    )
    fun observeStudyCounts(
        now: Long,
        day: String,
        dayStart: Long,
        nextDayStart: Long,
        learnAheadLimit: Long,
        signature: String?,
        deckId: Long?
    ): Flow<StudyCounts>

    @Query("SELECT * FROM cards WHERE id = :id")
    fun observeById(id: Long): Flow<CardEntity?>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(card: CardEntity): Long

    @Update
    suspend fun update(card: CardEntity)

    @Query(
        "UPDATE cards SET fsrsState = :state, fsrsStep = :step, stability = :stability, " +
            "difficulty = :difficulty, due = :due, lastReview = :lastReview, reps = :reps, " +
            "lapses = :lapses, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun updateSchedule(
        id: Long,
        state: Int,
        step: Int?,
        stability: Double?,
        difficulty: Double?,
        due: Long,
        lastReview: Long,
        reps: Int,
        lapses: Int,
        updatedAt: Long
    )

    @Query(
        "UPDATE cards SET fsrsState = :state, fsrsStep = :step, stability = :stability, " +
            "difficulty = :difficulty, due = :due, lastReview = :lastReview, reps = :reps, " +
            "lapses = :lapses, introducedOn = :introducedOn, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun restoreSchedule(
        id: Long,
        state: Int,
        step: Int?,
        stability: Double?,
        difficulty: Double?,
        due: Long,
        lastReview: Long?,
        reps: Int,
        lapses: Int,
        introducedOn: String?,
        updatedAt: Long
    )

    @Query("UPDATE cards SET introducedOn = :day WHERE id = :id AND introducedOn IS NULL")
    suspend fun markIntroduced(id: Long, day: String)

    @Query(
        "UPDATE cards SET wordTtsPath = :wordTtsPath, exampleTtsPath = :exampleTtsPath, " +
            "answerAudioPathsJson = :answerPathsJson, audioSignature = :signature, " +
            "audioPreparedAt = :preparedAt, audioPreparationError = NULL WHERE id = :id"
    )
    suspend fun updateAudio(
        id: Long,
        wordTtsPath: String?,
        exampleTtsPath: String?,
        answerPathsJson: String,
        signature: String,
        preparedAt: Long
    )

    @Query("UPDATE cards SET audioPreparationError = :message WHERE id = :id")
    suspend fun updateAudioPreparationError(id: Long, message: String?)

    @Query(
        "UPDATE cards SET answerAudioPathsJson = NULL, audioSignature = NULL, audioPreparedAt = NULL " +
            "WHERE audioSignature IS NULL OR audioSignature != '$RECORDED_AUDIO_SIGNATURE'"
    )
    suspend fun clearAllAudioPreparation()
}

@Dao
interface ReviewDao {
    @Query("SELECT * FROM reviews WHERE rowid > :after ORDER BY rowid LIMIT 256")
    suspend fun backupBatch(after: Long): List<ReviewEntity>

    @Query("SELECT rowid FROM reviews WHERE presentationId = :id")
    suspend fun backupRowId(id: String): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(review: ReviewEntity): Long

    @Query("SELECT * FROM reviews WHERE presentationId = :presentationId")
    suspend fun byPresentation(presentationId: String): ReviewEntity?

    @Query("DELETE FROM reviews WHERE presentationId = :presentationId")
    suspend fun delete(presentationId: String)

    @Query("SELECT COUNT(*) FROM reviews WHERE ratedAt >= :from AND ratedAt < :to")
    suspend fun countBetween(from: Long, to: Long): Int

    @Query("SELECT * FROM reviews ORDER BY ratedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ReviewEntity>>
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM session_state WHERE id = 1")
    suspend fun get(): SessionStateEntity?

    @Query("SELECT * FROM session_state WHERE id = 1")
    fun observe(): Flow<SessionStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(state: SessionStateEntity)
}

@Dao
interface ImportDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRestoredSettings(pending: PendingRestoreSettings)

    @Query("SELECT * FROM pending_restore_settings WHERE id = 1")
    suspend fun pendingSettings(): PendingRestoreSettings?

    @Query("DELETE FROM pending_restore_settings WHERE id = 1")
    suspend fun appliedSettings()

    @Query("SELECT * FROM import_state WHERE id = 1")
    suspend fun get(): ImportStateEntity?

    @Query("SELECT * FROM import_state WHERE id = 1")
    fun observe(): Flow<ImportStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(state: ImportStateEntity)

    @Query("SELECT * FROM decks $DECK_ORDER LIMIT 1")
    fun observeDeck(): Flow<DeckEntity?>

    @Query("SELECT * FROM decks $DECK_ORDER LIMIT 1")
    suspend fun getActiveDeck(): DeckEntity?

    @Query("SELECT * FROM decks WHERE id = :deckId")
    suspend fun deckById(deckId: Long): DeckEntity?

    @Query("SELECT * FROM decks $DECK_ORDER")
    fun observeDecks(): Flow<List<DeckEntity>>

    @Query("SELECT * FROM decks $DECK_ORDER")
    suspend fun allDecks(): List<DeckEntity>

    @Query(
        "UPDATE decks SET selectedAt = MAX(:selectedAt, " +
            "(SELECT MAX(MAX(importedAt, selectedAt)) FROM decks) + 1) WHERE id = :deckId"
    )
    suspend fun selectDeck(deckId: Long, selectedAt: Long)

    @Query("UPDATE decks SET dailyNewLimit = :dailyNewLimit, desiredRetentionPercent = :desiredRetentionPercent WHERE id = :deckId")
    suspend fun setStudySettings(deckId: Long, dailyNewLimit: Int?, desiredRetentionPercent: Int)

    @Query("UPDATE decks SET learningSteps = :learning, relearningSteps = :relearning, learnAheadMinutes = :ahead, newCardOrder = :orderName WHERE id = :id")
    suspend fun setQueueOptions(id: Long, learning: String, relearning: String, ahead: Int, orderName: String)

    @Query("UPDATE decks SET fsrsWeights = :fsrsWeights WHERE id = :deckId")
    suspend fun setFsrsWeights(deckId: Long, fsrsWeights: String?)

    @Query("UPDATE decks SET playbackOrder = :playbackOrder WHERE id = :deckId")
    suspend fun setPlaybackOrder(deckId: Long, playbackOrder: String?)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDeck(deck: DeckEntity)
}

@Dao
interface PreparationRunDao {
    @Query("SELECT * FROM preparation_runs WHERE deckId = :deckId")
    suspend fun get(deckId: Long): PreparationRunEntity?

    @Query("SELECT * FROM preparation_runs")
    suspend fun all(): List<PreparationRunEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(run: PreparationRunEntity)
}
