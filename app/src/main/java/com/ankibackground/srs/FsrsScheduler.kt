package com.ankibackground.srs

import com.ankibackground.data.CardEntity
import com.ankibackground.data.DEFAULT_DESIRED_RETENTION_PERCENT
import io.github.openspacedrepetition.Card
import io.github.openspacedrepetition.Rating
import io.github.openspacedrepetition.Scheduler
import io.github.openspacedrepetition.State
import java.time.Instant

data class ScheduledCard(
    val state: Int,
    val step: Int?,
    val stability: Double?,
    val difficulty: Double?,
    val due: Long,
    val lastReview: Long,
    val reps: Int,
    val lapses: Int
)

/**
 * FSRS-6 through the official open-spaced-repetition implementation, pinned to 1.0.0.
 * Fuzzing is disabled so scheduling is deterministic.
 */
object FsrsScheduler {
    const val ALGORITHM = "FSRS-6"
    const val IMPLEMENTATION = "io.github.open-spaced-repetition:fsrs:1.0.0"
    const val DESIRED_RETENTION = DEFAULT_DESIRED_RETENTION_PERCENT / 100.0
    const val MIN_DESIRED_RETENTION_PERCENT = 70
    const val MAX_DESIRED_RETENTION_PERCENT = 99

    val scheduler: Scheduler = Scheduler.builder()
        .desiredRetention(DESIRED_RETENTION)
        .enableFuzzing(false)
        .build()

    fun schedule(
        card: CardEntity,
        rating: Rating,
        nowMillis: Long,
        desiredRetentionPercent: Int = DEFAULT_DESIRED_RETENTION_PERCENT,
        fsrsWeights: String? = null
    ): ScheduledCard {
        val now = Instant.ofEpochMilli(nowMillis)
        val builder = Card.builder()
            .cardId(card.id.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .due(Instant.ofEpochMilli(if (card.isNew) nowMillis else card.due))

        if (card.isNew) {
            builder.state(State.LEARNING).step(0)
        } else {
            builder
                .state(stateOf(card.fsrsState))
                .step(card.fsrsStep)
                .stability(card.stability)
                .difficulty(card.difficulty)
                .lastReview(card.lastReview?.let { Instant.ofEpochMilli(it) })
        }

        val deckScheduler = schedulerFor(desiredRetentionPercent, fsrsWeights)
        val result = deckScheduler.reviewCard(builder.build(), rating, now)
        val scheduled = result.card
        return ScheduledCard(
            state = stateValue(scheduled.state),
            step = scheduled.step,
            stability = scheduled.stability,
            difficulty = scheduled.difficulty,
            due = scheduled.due.toEpochMilli(),
            lastReview = scheduled.lastReview?.toEpochMilli() ?: nowMillis,
            reps = card.reps + 1,
            lapses = card.lapses + if (rating == Rating.AGAIN && card.fsrsState == 2) 1 else 0
        )
    }

    private fun schedulerFor(desiredRetentionPercent: Int, fsrsWeights: String?): Scheduler {
        val retention = desiredRetentionPercent
            .coerceIn(MIN_DESIRED_RETENTION_PERCENT, MAX_DESIRED_RETENTION_PERCENT) / 100.0
        val parameters = fsrsWeights?.let { FsrsWeights.parse(it).getOrNull()?.toDoubleArray() }
        if (retention == DESIRED_RETENTION && parameters == null) return scheduler

        val builder = Scheduler.builder().desiredRetention(retention).enableFuzzing(false)
        if (parameters != null) builder.parameters(parameters)
        return builder.build()
    }

    fun stateOf(value: Int): State = when (value) {
        2 -> State.REVIEW
        3 -> State.RELEARNING
        else -> State.LEARNING
    }

    fun stateValue(state: State): Int = when (state) {
        State.REVIEW -> 2
        State.RELEARNING -> 3
        State.LEARNING -> 1
    }
}
