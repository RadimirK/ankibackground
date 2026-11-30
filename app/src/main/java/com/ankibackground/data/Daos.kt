package com.ankibackground.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class StudyCounts(
    val total: Int,
    val due: Int,
    val newCards: Int,
    val introducedToday: Int,
    val prepared: Int,
    val preparedDue: Int,
    val preparedNew: Int
)

@Dao
interface CardDao {
    @Query("SELECT * FROM cards ORDER BY sortIndex, id")
    suspend fun all(): List<CardEntity>

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun byId(id: Long): CardEntity?

    @Query("SELECT * FROM cards WHERE sourceKey = :sourceKey")
    suspend fun bySourceKey(sourceKey: String): CardEntity?

    @Query(
        "SELECT * FROM cards WHERE audioSignature = :signature AND fsrsState != 0 AND due <= :now " +
            "AND (:excludeId IS NULL OR id != :excludeId) ORDER BY due, sortIndex, id LIMIT 1"
    )
    suspend fun nextPreparedDue(now: Long, signature: String, excludeId: Long?): CardEntity?

    @Query(
        "SELECT * FROM cards WHERE audioSignature = :signature AND fsrsState = 0 " +
            "AND (:excludeId IS NULL OR id != :excludeId) " +
            "ORDER BY sortIndex, id LIMIT 1"
    )
    suspend fun nextPreparedNew(signature: String, excludeId: Long?): CardEntity?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM cards WHERE (:excludeId IS NULL OR id != :excludeId) " +
            "AND ((fsrsState != 0 AND due <= :now) OR (:allowNew AND fsrsState = 0)))"
    )
    suspend fun hasEligibleCards(now: Long, allowNew: Boolean, excludeId: Long?): Boolean

    @Query("SELECT COUNT(*) FROM cards WHERE introducedOn = :day")
    suspend fun introducedOn(day: String): Int

    @Query("SELECT COUNT(*) FROM cards")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM cards WHERE fsrsState = 0")
    suspend fun newCount(): Int

    @Query(
        """
        SELECT COUNT(*) AS total,
            COUNT(CASE WHEN fsrsState != 0 AND due <= :now THEN 1 END) AS due,
            COUNT(CASE WHEN fsrsState = 0 THEN 1 END) AS newCards,
            COUNT(CASE WHEN introducedOn = :day THEN 1 END) AS introducedToday,
            COUNT(CASE WHEN audioSignature = :signature THEN 1 END) AS prepared,
            COUNT(CASE WHEN audioSignature = :signature AND fsrsState != 0 AND due <= :now THEN 1 END)
                AS preparedDue,
            COUNT(CASE WHEN audioSignature = :signature AND fsrsState = 0 THEN 1 END)
                AS preparedNew
        FROM cards
        """
    )
    fun observeStudyCounts(now: Long, day: String, signature: String?): Flow<StudyCounts>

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

    @Query("UPDATE cards SET introducedOn = :day WHERE id = :id AND introducedOn IS NULL")
    suspend fun markIntroduced(id: Long, day: String)

    @Query(
        "UPDATE cards SET wordTtsPath = :wordTtsPath, exampleTtsPath = :exampleTtsPath, " +
            "answerAudioPathsJson = :answerPathsJson, audioSignature = :signature, " +
            "audioPreparedAt = :preparedAt WHERE id = :id"
    )
    suspend fun updateAudio(
        id: Long,
        wordTtsPath: String?,
        exampleTtsPath: String?,
        answerPathsJson: String,
        signature: String,
        preparedAt: Long
    )

    @Query("UPDATE cards SET answerAudioPathsJson = NULL, audioSignature = NULL, audioPreparedAt = NULL")
    suspend fun clearAllAudioPreparation()
}

@Dao
interface ReviewDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(review: ReviewEntity): Long

    @Query("SELECT * FROM reviews WHERE presentationId = :presentationId")
    suspend fun byPresentation(presentationId: String): ReviewEntity?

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
    @Query("SELECT * FROM import_state WHERE id = 1")
    suspend fun get(): ImportStateEntity?

    @Query("SELECT * FROM import_state WHERE id = 1")
    fun observe(): Flow<ImportStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(state: ImportStateEntity)

    @Query("SELECT * FROM decks ORDER BY importedAt DESC LIMIT 1")
    fun observeDeck(): Flow<DeckEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDeck(deck: DeckEntity)
}
