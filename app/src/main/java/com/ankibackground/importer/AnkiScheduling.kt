package com.ankibackground.importer

import com.ankibackground.data.CardStudyState
import com.ankibackground.data.CardStudyState.*
import com.ankibackground.data.CardEntity
import com.ankibackground.data.ReviewEntity
import com.ankibackground.srs.StudyDay
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.pow

private const val LEARNING_QUEUE = 1
private const val SUSPENDED_QUEUE = -1
private const val DAY_LEARNING_QUEUE = 3
private const val LEARNING_LOG = 0
private const val REVIEW_LOG = 1
private const val RELEARNING_LOG = 2
private const val FILTERED_LOG = 3
private const val EARLIEST_TIMESTAMP_SECONDS = 1_000_000_000L

internal class AnkiStudyCalendar(
    creationSeconds: Long?,
    val schedulerVersion: Int,
    offsetMinutesWest: Int?,
    private val zone: ZoneId = ZoneId.systemDefault()
) {
    // Anki stores its collection's creation date and offsets in minutes west of UTC.
    private val origin: LocalDate? = creationSeconds?.takeIf { it > 0 }?.let {
        val creationZone = offsetMinutesWest?.let { minutes ->
            ZoneOffset.ofTotalSeconds(-minutes.coerceIn(-18 * 60, 18 * 60) * 60)
        } ?: zone
        Instant.ofEpochSecond(it).atZone(creationZone).toLocalDate()
    }

    fun dayDue(days: Long): Long = origin?.let { StudyDay.startsAt(it.plusDays(days), zone) } ?: 0L

    fun intervalDue(answeredAt: Long, interval: Int): Long = when {
        interval > 0 -> StudyDay.startsAt(StudyDay.date(answeredAt, zone).plusDays(interval.toLong()), zone)
        interval < 0 -> answeredAt - interval.toLong() * 1_000L
        else -> 0L
    }

    fun studyDay(millis: Long): String = StudyDay.key(millis, zone)
}

internal data class AnkiCardSchedule(
    val type: Int,
    val queue: Int,
    val due: Long,
    val interval: Int,
    val easeFactor: Int,
    val reps: Int,
    val lapses: Int,
    val remainingSteps: Int?,
    val data: JSONObject?,
    val filtered: Boolean
) {
    val sortPosition: Int?
        get() = data?.optInt("pos", -1)?.takeIf { it >= 0 }
            ?: due.takeIf { type == NEW.storageCode && it in 0..Int.MAX_VALUE.toLong() }?.toInt()

    fun applyTo(
        card: CardEntity,
        calendar: AnkiStudyCalendar,
        history: List<AnkiReview>,
        learningSteps: Int,
        relearningSteps: Int,
        historicalRetention: Double
    ): CardEntity {
        val importedState = CardStudyState.fromCode(type) ?: NEW
        val state = when (importedState) {
            REVIEW -> when {
                // In scheduler v1 a lapsed review remains a review-type card in a learning queue.
                calendar.schedulerVersion == 1 && (queue == LEARNING_QUEUE || queue == DAY_LEARNING_QUEUE) &&
                    !filtered -> RELEARNING
                else -> REVIEW
            }
            NEW, LEARNING, RELEARNING -> importedState
        }
        val stepCount = when (state) {
            LEARNING -> learningSteps
            RELEARNING -> relearningSteps
            NEW, REVIEW -> 0
        }
        val step = if (stepCount > 0) {
            val left = remainingSteps?.rem(1_000)?.takeIf { it > 0 } ?: stepCount
            (stepCount - left).coerceIn(0, stepCount - 1)
        } else null
        val dueMillis = when {
            state == NEW -> 0L
            state != REVIEW && due >= EARLIEST_TIMESTAMP_SECONDS -> due * 1_000L
            else -> calendar.dayDue(due)
        }
        val lastGrade = history.lastOrNull { it.affectsSchedule }?.ratedAt
        val lastReviewFromData = data?.optLong("lrt")?.takeIf { it > 0 }?.times(1_000)
        val lastReview = when {
            state == NEW -> null
            lastGrade != null || lastReviewFromData != null -> maxOf(lastGrade ?: 0L, lastReviewFromData ?: 0L)
            state == REVIEW && interval > 0 && dueMillis > 0 -> calendar.dayDue(due - interval)
            else -> null
        }
        val memory = if (state == NEW) null else readMemory()
            ?: estimateMemory(interval, easeFactor, historicalRetention)
        return card.copy(
            fsrsState = state.storageCode,
            fsrsStep = step,
            stability = memory?.first,
            difficulty = memory?.second,
            due = dueMillis,
            lastReview = lastReview,
            reps = reps,
            lapses = lapses,
            introducedOn = history.firstOrNull()?.takeIf { it.kind == LEARNING_LOG }
                ?.let { calendar.studyDay(it.ratedAt) },
            suspended = queue == SUSPENDED_QUEUE
        )
    }

    private fun readMemory(): Pair<Double, Double>? {
        val stability = data?.optDouble("s")?.takeIf { it.isFinite() && it > 0 } ?: return null
        val difficulty = data.optDouble("d").takeIf { it in 1.0..10.0 } ?: return null
        return stability to difficulty
    }

    // Estimate memory from a legacy card's SM-2 interval and ease using default FSRS-6 weights.
    // https://github.com/open-spaced-repetition/fsrs-rs/blob/v6.6.2/src/inference.rs
    private fun estimateMemory(interval: Int, factor: Int, retention: Double): Pair<Double, Double> {
        val decay = -0.1542
        val stability = if (interval > 0) {
            interval * (0.9.pow(1.0 / decay) - 1.0) / (retention.pow(1.0 / decay) - 1.0)
        } else {
            0.212
        }
        val difficulty = if (factor in 100..1_100) {
            (factor / 1_000.0 - 0.1) * 9.0 + 1.0
        } else {
            val ease = factor.takeIf { it > 1_100 }?.div(1_000.0) ?: 2.5
            11.0 - (ease - 1.0) / (exp(1.8722) * stability.pow(-0.1666) * expm1((1.0 - retention) * 0.796))
        }
        return stability.coerceIn(0.001, 36_500.0) to difficulty.coerceIn(1.0, 10.0)
    }
}

internal data class AnkiReview(
    val ratedAt: Long,
    val rating: Int,
    val kind: Int,
    val interval: Int,
    val easeFactor: Int,
    val duration: Long
) {
    val affectsSchedule: Boolean get() = kind != FILTERED_LOG || easeFactor != 0

    fun toEntity(
        card: CardEntity,
        calendar: AnkiStudyCalendar,
        previous: AnkiReview?,
        next: AnkiReview?
    ): ReviewEntity {
        val before = stateBefore(first = previous == null)
        val after = when {
            !affectsSchedule -> before
            next != null -> next.stateBefore(first = false)
            before == NEW || before == LEARNING -> if (interval <= 0) LEARNING else REVIEW
            interval <= 0 -> RELEARNING
            else -> REVIEW
        }
        return ReviewEntity(
            presentationId = "anki:${card.sourceKey}:$ratedAt",
            cardId = card.id,
            cardSourceKey = card.sourceKey,
            presentedAt = ratedAt - duration.coerceAtMost(ratedAt),
            ratedAt = ratedAt,
            rating = normalizedGrade(calendar.schedulerVersion),
            wasNew = before == NEW,
            studyDay = calendar.studyDay(ratedAt),
            stateBefore = before.storageCode,
            stateAfter = after.storageCode,
            stabilityBefore = null,
            stabilityAfter = null,
            difficultyBefore = previous?.recordedDifficulty(),
            difficultyAfter = recordedDifficulty(),
            dueBefore = previous?.let { calendar.intervalDue(it.ratedAt, it.interval) } ?: 0L,
            dueAfter = calendar.intervalDue(ratedAt, interval)
        )
    }

    private fun normalizedGrade(schedulerVersion: Int): Int =
        // V1 learning, relearning, and filtered decks used Again / Good / Easy.
        if (schedulerVersion == 1 && kind != REVIEW_LOG && rating in 2..3) rating + 1 else rating

    private fun recordedDifficulty(): Double? = easeFactor.takeIf { it in 100..1_100 }
        ?.let { (it / 1_000.0 - 0.1) * 9.0 + 1.0 }

    private fun stateBefore(first: Boolean): CardStudyState = when (kind) {
        LEARNING_LOG -> if (first) NEW else LEARNING
        REVIEW_LOG, FILTERED_LOG -> REVIEW
        RELEARNING_LOG -> RELEARNING
        else -> REVIEW
    }
}
