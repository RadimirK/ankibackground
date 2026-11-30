package com.ankibackground.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

const val RECORDED_AUDIO_SIGNATURE = "recorded-v1"
internal const val CACHED_AUDIO_SIGNATURE = "use-cached-audio"
const val DEFAULT_DESIRED_RETENTION_PERCENT = 90

enum class QueueOrder(val storageKey: String) {
    REVIEWS_FIRST("REVIEWS_FIRST"),
    NEW_FIRST("NEW_FIRST"),
    MIXED("MIXED");

    companion object {
        fun fromStorage(key: String): QueueOrder = entries.find { it.storageKey == key } ?: REVIEWS_FIRST
    }
}

enum class CardStudyState(val storageCode: Int) {
    NEW(0), LEARNING(1), REVIEW(2), RELEARNING(3);

    companion object {
        fun fromCode(code: Int): CardStudyState? = entries.find { it.storageCode == code }
    }
}

/**
 * A single imported card. Content fields are refreshed on re-import; all fsrs* fields and
 * review history are preserved.
 */
@Entity(
    tableName = "cards",
    indices = [
        Index(value = ["sourceKey"], unique = true),
        Index(value = ["due"]),
        Index(value = ["sortIndex"]),
        Index(value = ["fsrsState"]),
        Index(value = ["introducedOn"])
    ]
)
@kotlinx.serialization.Serializable
data class CardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val deckId: Long = 0L,
    val sourceKey: String,
    val noteId: Long,
    val ankiCardId: Long,
    val guid: String,
    val sortIndex: Int,
    val word: String,
    val front: String,
    val formsJson: String,
    val definitionsJson: String,
    val example: String,
    val translation: String,
    val wordAudioPath: String? = null,
    val exampleAudioPath: String? = null,
    val wordTtsPath: String? = null,
    val exampleTtsPath: String? = null,
    val answerAudioPathsJson: String? = null,
    val audioSignature: String? = null,
    val audioPreparedAt: Long? = null,
    // FSRS: 0 = new, 1 = learning, 2 = review, 3 = relearning
    val fsrsState: Int = 0,
    val fsrsStep: Int? = null,
    val stability: Double? = null,
    val difficulty: Double? = null,
    val due: Long = 0L,
    val lastReview: Long? = null,
    val reps: Int = 0,
    val lapses: Int = 0,
    val introducedOn: String? = null,
    val updatedAt: Long = 0L,
    val explanationAudioPath: String? = null,
    @ColumnInfo(defaultValue = "'de'") val sourceLanguage: String = "de",
    @ColumnInfo(defaultValue = "0") val suspended: Boolean = false,
    @ColumnInfo(defaultValue = "NULL") val audioPreparationError: String? = null
) {
    val studyState: CardStudyState get() = CardStudyState.fromCode(fsrsState) ?: CardStudyState.LEARNING
    val isNew: Boolean get() = studyState == CardStudyState.NEW
}

@Entity(tableName = "decks")
@kotlinx.serialization.Serializable
data class DeckEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val cardCount: Int,
    val archiveName: String?,
    val importedAt: Long,
    @ColumnInfo(defaultValue = "0") val selectedAt: Long = 0L,
    val dailyNewLimit: Int? = null,
    @ColumnInfo(defaultValue = "$DEFAULT_DESIRED_RETENTION_PERCENT")
    val desiredRetentionPercent: Int = DEFAULT_DESIRED_RETENTION_PERCENT,
    val fsrsWeights: String? = null,
    val playbackOrder: String? = null,
    val learningSteps: String? = null,
    val relearningSteps: String? = null,
    @ColumnInfo(defaultValue = "20") val learnAheadMinutes: Int = 20,
    @ColumnInfo(defaultValue = "'REVIEWS_FIRST'") val newCardOrder: String = QueueOrder.REVIEWS_FIRST.storageKey
) {
    val queueOrder: QueueOrder get() = QueueOrder.fromStorage(newCardOrder)
}

/**
 * One immutable presentation of a card. The primary key is generated when the card is first
 * shown and is reused after process death, which makes grading idempotent.
 */
@Entity(
    tableName = "reviews",
    indices = [Index(value = ["cardId"]), Index(value = ["ratedAt"]), Index(value = ["studyDay"])]
)
@kotlinx.serialization.Serializable
data class ReviewEntity(
    @PrimaryKey val presentationId: String,
    val cardId: Long,
    val cardSourceKey: String,
    val presentedAt: Long,
    val ratedAt: Long,
    val rating: Int,
    val wasNew: Boolean,
    val studyDay: String,
    val stateBefore: Int,
    val stateAfter: Int,
    val stabilityBefore: Double?,
    val stabilityAfter: Double?,
    val difficultyBefore: Double?,
    val difficultyAfter: Double?,
    val dueBefore: Long,
    val dueAfter: Long,
    val scheduleBeforeJson: String? = null
)

@Entity(tableName = "session_state")
data class SessionStateEntity(
    @PrimaryKey val id: Int = 1,
    val active: Boolean = false,
    val cardId: Long? = null,
    val side: String = Side.QUESTION.name,
    val presentationId: String? = null,
    val presentationStartedAt: Long = 0L,
    val paused: Boolean = false,
    val sessionStartedAt: Long = 0L,
    val finishedAt: Long? = null,
    val reviewedCount: Int = 0,
    val goodCount: Int = 0,
    val againCount: Int = 0,
    val deckId: Long = 0L,
    val undoPresentationId: String? = null,
    @ColumnInfo(defaultValue = "0") val hardCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val easyCount: Int = 0
)

@Entity(tableName = "import_state")
data class ImportStateEntity(
    @PrimaryKey val id: Int = 1,
    val status: String = "NONE",
    val archiveName: String? = null,
    val message: String? = null,
    val cardsImported: Int = 0,
    val updatedAt: Long = 0L
)

enum class Side { QUESTION, ANSWER }

@Entity(tableName = "preparation_runs")
data class PreparationRunEntity(
    @PrimaryKey val deckId: Long,
    val status: String,
    val retryFailedOnly: Boolean,
    val protectedPathsJson: String,
    val message: String?
)

@Entity(tableName = "pending_restore_settings")
data class PendingRestoreSettings(
    @PrimaryKey val id: Int = 1,
    val settingsJson: String
)
