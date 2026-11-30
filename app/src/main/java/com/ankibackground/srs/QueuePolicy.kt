package com.ankibackground.srs

import com.ankibackground.data.CardDao
import com.ankibackground.data.CardEntity
import com.ankibackground.data.StudyCounts
import kotlinx.coroutines.flow.Flow
import java.time.ZoneId

object QueuePolicy {
    private const val LEARN_AHEAD_MILLIS = 20 * 60 * 1_000L

    /**
     * Show due learning and reviews before new cards. When those run out, show learning cards
     * within the learn-ahead window, avoiding an immediate repeat if another card is available.
     */
    suspend fun next(
        cards: CardDao,
        now: Long,
        dailyNewLimit: Int,
        audioSignature: String?,
        justReviewedId: Long? = null
    ): CardEntity? {
        val day = StudyWindow(now)
        cards.nextPreparedDue(now, day.start, day.nextStart, audioSignature)?.let { return it }
        if (remainingNew(dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)) > 0) {
            cards.nextPreparedNew(audioSignature)?.let { return it }
        }
        return cards.nextPreparedLearning(day.learnAheadLimit, day.nextStart, audioSignature, justReviewedId)
    }

    suspend fun hasEligibleCards(
        cards: CardDao,
        now: Long,
        dailyNewLimit: Int
    ): Boolean {
        val day = StudyWindow(now)
        return cards.hasEligibleCards(
            now = now,
            dayStart = day.start,
            nextDayStart = day.nextStart,
            learnAheadLimit = day.learnAheadLimit,
            allowNew = remainingNew(dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)) > 0
        )
    }

    fun observeStudyCounts(
        cards: CardDao,
        now: Long,
        audioSignature: String?,
        deckId: Long? = null
    ): Flow<StudyCounts> {
        val day = StudyWindow(now)
        return cards.observeStudyCounts(
            now, day.key, day.start, day.nextStart, day.learnAheadLimit, audioSignature, deckId
        )
    }

    fun remainingNew(dailyNewLimit: Int, introducedToday: Int): Int =
        (dailyNewLimit - introducedToday).coerceAtLeast(0)

    private class StudyWindow(now: Long, zone: ZoneId = ZoneId.systemDefault()) {
        private val date = StudyDay.date(now, zone)
        val key = date.toString()
        val start = StudyDay.startsAt(date, zone)
        val nextStart = StudyDay.startsAt(date.plusDays(1), zone)
        val learnAheadLimit = now + LEARN_AHEAD_MILLIS
    }
}
