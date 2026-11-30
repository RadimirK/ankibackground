package com.ankibackground.srs

import com.ankibackground.data.CardStudyState
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DEFAULT_DESIRED_RETENTION_PERCENT
import io.github.openspacedrepetition.Card
import io.github.openspacedrepetition.Rating
import io.github.openspacedrepetition.Scheduler
import io.github.openspacedrepetition.State
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit.DAYS
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

data class ScheduledCard(
    val state: CardStudyState,
    val step: Int?,
    val stability: Double?,
    val difficulty: Double?,
    val due: Long,
    val lastReview: Long,
    val reps: Int,
    val lapses: Int
)

/**
 * FSRS-6 with Anki's default weights, learning steps and study-day cutoff.
 * Anki's interval jitter is disabled so scheduling is deterministic.
 */
object FsrsScheduler {
    const val ALGORITHM = "FSRS-6"
    const val IMPLEMENTATION = "io.github.open-spaced-repetition:fsrs:1.0.0"
    const val DESIRED_RETENTION = DEFAULT_DESIRED_RETENTION_PERCENT / 100.0
    const val MIN_DESIRED_RETENTION_PERCENT = 70
    const val MAX_DESIRED_RETENTION_PERCENT = 99

    private const val MAX_REVIEW_DAYS = 36_500

    // https://github.com/open-spaced-repetition/fsrs-rs/blob/v6.6.2/src/inference.rs
    // java-fsrs 1.0.0 ships a different default parameter set.
    private val ankiWeights = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
        1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
        1.8729, 0.5425, 0.0912, 0.0658, 0.1542
    )
    private val defaultScheduler = buildScheduler(DESIRED_RETENTION, ankiWeights, null, null)

    fun schedule(
        card: CardEntity,
        rating: Rating,
        nowMillis: Long,
        desiredRetentionPercent: Int = DEFAULT_DESIRED_RETENTION_PERCENT,
        fsrsWeights: String? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        learningSteps: String? = null,
        relearningSteps: String? = null
    ): ScheduledCard {
        val now = Instant.ofEpochMilli(nowMillis)
        val today = StudyDay.date(nowMillis, zone)
        val previousReviewDay = card.lastReview?.let { StudyDay.date(it, zone) }
        val elapsedDays = previousReviewDay?.let { DAYS.between(it, today).coerceAtLeast(0) } ?: 0
        val deckScheduler = schedulerFor(desiredRetentionPercent, fsrsWeights, learningSteps, relearningSteps)
        val builder = Card.builder()
            .cardId(card.id.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .due(Instant.ofEpochMilli(if (card.isNew) nowMillis else card.due))

        if (card.isNew) {
            builder.state(State.LEARNING).step(0)
        } else {
            // java-fsrs measures whole 24-hour intervals between instants.
            builder
                .state(card.studyState.toFsrsState())
                .step(card.fsrsStep?.let { step ->
                    val size = if (card.studyState == CardStudyState.RELEARNING) deckScheduler.relearningSteps.size else deckScheduler.learningSteps.size
                    step.coerceIn(0, (size - 1).coerceAtLeast(0))
                })
                .stability(card.stability?.coerceIn(Scheduler.STABILITY_MIN, MAX_REVIEW_DAYS.toDouble()))
                .difficulty(card.difficulty?.coerceIn(1.0, 10.0))
                .lastReview(now.minus(elapsedDays, DAYS))
        }

        val before = builder.build()
        val scheduled = deckScheduler.reviewCard(before, rating, now).card
        val stability = ankiStability(before, scheduled, rating, elapsedDays)
        val due = if (scheduled.state == State.REVIEW) {
            val previousDays = if (before.state == State.REVIEW && previousReviewDay != null) {
                DAYS.between(previousReviewDay, StudyDay.date(card.due, zone))
                    .coerceIn(0, MAX_REVIEW_DAYS.toLong()).toInt()
            } else {
                0
            }
            val interval = reviewDays(
                before, rating, now, elapsedDays, stability, previousDays, deckScheduler
            )
            StudyDay.startsAt(today.plusDays(interval.toLong()), zone)
        } else {
            val stepDue = scheduled.due.toEpochMilli()
            val stepDay = StudyDay.date(stepDue, zone)
            if (stepDay == today) stepDue else StudyDay.startsAt(stepDay, zone)
        }
        return ScheduledCard(
            state = scheduled.state.toStudyState(),
            step = scheduled.step,
            stability = stability,
            difficulty = before.difficulty?.let { nextDifficulty(it, rating, deckScheduler.parameters) }
                ?: scheduled.difficulty,
            due = due,
            lastReview = nowMillis,
            reps = card.reps + 1,
            lapses = card.lapses + if (rating == Rating.AGAIN && card.studyState == CardStudyState.REVIEW) 1 else 0
        )
    }

    private fun reviewDays(
        card: Card,
        rating: Rating,
        now: Instant,
        elapsedDays: Long,
        stability: Double,
        previousDays: Int,
        scheduler: Scheduler
    ): Int {
        fun intervalFor(stabilityForRating: Double, minimum: Int = 1): Int {
            val interval = stabilityForRating / scheduler.factor *
                (scheduler.desiredRetention.pow(1.0 / scheduler.decay) - 1.0)
            val rounded = interval.roundToInt()
            val preservePrevious = when {
                previousDays == 0 -> 0
                rounded > previousDays -> previousDays + 1
                previousDays <= reviewFuzzUpperBound(interval) -> previousDays
                else -> 0
            }
            return maxOf(rounded, preservePrevious, minimum).coerceIn(1, MAX_REVIEW_DAYS)
        }

        fun intervalForRating(otherRating: Rating, minimum: Int = 1): Int {
            val result = scheduler.reviewCard(card, otherRating, now).card
            val otherStability = ankiStability(card, result, otherRating, elapsedDays)
            return intervalFor(otherStability, minimum)
        }

        // Anki orders passing review intervals and gives Easy the longer interval on graduation.
        val minimum = when {
            card.state == State.REVIEW && rating == Rating.GOOD ->
                intervalForRating(Rating.HARD) + 1
            card.state == State.REVIEW && rating == Rating.EASY ->
                intervalForRating(Rating.GOOD, intervalForRating(Rating.HARD) + 1) + 1
            rating == Rating.EASY -> intervalForRating(Rating.GOOD) + 1
            else -> 1
        }
        return intervalFor(stability, minimum)
    }

    // Anki retains a previous interval if it still fits the new interval's fuzz range.
    private fun reviewFuzzUpperBound(interval: Double): Int {
        val bounded = interval.coerceIn(1.0, MAX_REVIEW_DAYS.toDouble())
        val delta = if (bounded < 2.5) 0.0 else {
            1.0 + (bounded.coerceAtMost(7.0) - 2.5) * 0.15 +
                (bounded.coerceIn(7.0, 20.0) - 7.0) * 0.1 +
                (bounded.coerceAtLeast(20.0) - 20.0) * 0.05
        }
        return (bounded + delta).roundToInt().coerceAtMost(MAX_REVIEW_DAYS)
    }

    private fun ankiStability(card: Card, scheduled: Card, rating: Rating, elapsedDays: Long): Double {
        val stability = requireNotNull(scheduled.stability).coerceAtMost(MAX_REVIEW_DAYS.toDouble())
        // The Java library applies this same-day floor only to Good and Easy.
        return if (rating == Rating.HARD && elapsedDays == 0L) {
            maxOf(stability, card.stability ?: stability)
        } else {
            stability
        }
    }

    private fun nextDifficulty(difficulty: Double, rating: Rating, weights: DoubleArray): Double {
        // Anki clamps difficulty after mean reversion toward the raw initial Easy difficulty.
        val initialEasy = weights[4] - exp(3.0 * weights[5]) + 1.0
        val change = weights[6] * (Rating.GOOD.value - rating.value)
        val adjusted = difficulty + (10.0 - difficulty) * change / 9.0
        return (adjusted + weights[7] * (initialEasy - adjusted)).coerceIn(1.0, 10.0)
    }

    private fun schedulerFor(desiredRetentionPercent: Int, fsrsWeights: String?, learning: String?, relearning: String?): Scheduler {
        val retention = desiredRetentionPercent
            .coerceIn(MIN_DESIRED_RETENTION_PERCENT, MAX_DESIRED_RETENTION_PERCENT) / 100.0
        val parameters = fsrsWeights?.let { FsrsWeights.parse(it).getOrNull()?.toDoubleArray() }
        if (retention == DESIRED_RETENTION && parameters == null && learning == null && relearning == null) return defaultScheduler
        return buildScheduler(retention, parameters ?: ankiWeights, learning, relearning)
    }

    private fun buildScheduler(retention: Double, parameters: DoubleArray, learning: String?, relearning: String?): Scheduler =
        Scheduler.builder()
            .parameters(parameters)
            .desiredRetention(retention)
            .learningSteps(parseSteps(learning ?: "1 10") ?: parseSteps("1 10")!!)
            .relearningSteps(parseSteps(relearning ?: "10") ?: arrayOf(Duration.ofMinutes(10)))
            .maximumInterval(MAX_REVIEW_DAYS)
            .enableFuzzing(false)
            .build()

    internal fun parseSteps(text: String): Array<Duration>? {
        if (text.isBlank()) return emptyArray()
        return text.trim().split(Regex("\\s+")).map {
            val minutes = it.toDoubleOrNull() ?: return null
            if (!minutes.isFinite() || minutes <= 0 || minutes > MAX_REVIEW_DAYS * 1440.0) return null
            Duration.ofMillis((minutes * 60_000).toLong().coerceAtLeast(1))
        }.toTypedArray()
    }

    private fun CardStudyState.toFsrsState(): State = when (this) {
        CardStudyState.NEW, CardStudyState.LEARNING -> State.LEARNING
        CardStudyState.REVIEW -> State.REVIEW
        CardStudyState.RELEARNING -> State.RELEARNING
    }

    private fun State.toStudyState(): CardStudyState = when (this) {
        State.LEARNING -> CardStudyState.LEARNING
        State.REVIEW -> CardStudyState.REVIEW
        State.RELEARNING -> CardStudyState.RELEARNING
    }
}
