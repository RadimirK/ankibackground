package com.ankibackground.session

import com.ankibackground.data.CardEntity
import com.ankibackground.data.DEFAULT_DESIRED_RETENTION_PERCENT
import com.ankibackground.data.DeckEntity
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.ScheduledCard
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.serialization.Serializable
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

private val basicRatings = listOf(Rating.GOOD, Rating.AGAIN)
private val allRatings = listOf(Rating.AGAIN, Rating.HARD, Rating.GOOD, Rating.EASY)

internal fun sessionRatings(fourRatingsEnabled: Boolean): List<Rating> =
    if (fourRatingsEnabled) allRatings else basicRatings

internal val Rating.label: String get() = when (this) {
    Rating.AGAIN -> "Again"
    Rating.HARD -> "Hard"
    Rating.GOOD -> "Good"
    Rating.EASY -> "Easy"
}

data class RatingInterval(val due: Long, val label: String)

internal fun scheduleGrade(card: CardEntity, rating: Rating, now: Long, deck: DeckEntity?): ScheduledCard =
    FsrsScheduler.schedule(
        card = card,
        rating = rating,
        nowMillis = now,
        desiredRetentionPercent = deck?.desiredRetentionPercent ?: DEFAULT_DESIRED_RETENTION_PERCENT,
        fsrsWeights = deck?.fsrsWeights,
        learningSteps = deck?.learningSteps,
        relearningSteps = deck?.relearningSteps
    )

internal fun ScheduledCard.intervalFrom(now: Long): RatingInterval {
    val days = ChronoUnit.DAYS.between(StudyDay.date(now), StudyDay.date(due))
    val seconds = ceil((due - now) / 1_000.0).toLong().coerceAtLeast(1)
    val label = when {
        days > 0 -> "$days d"
        else -> listOf(
            (seconds / 3600).takeIf { it > 0 }?.let { "$it hr" },
            (seconds / 60 % 60).takeIf { it > 0 }?.let { "$it min" },
            (seconds % 60).takeIf { it > 0 }?.let { "$it s" }
        ).filterNotNull().joinToString(" ")
    }
    return RatingInterval(due, label)
}

@Serializable
internal data class ReviewScheduleBefore(
    val step: Int?,
    val lastReview: Long?,
    val reps: Int,
    val lapses: Int,
    val introducedOn: String?,
    val updatedAt: Long
) {
    constructor(card: CardEntity) : this(
        card.fsrsStep, card.lastReview, card.reps, card.lapses, card.introducedOn, card.updatedAt
    )
}
