package com.ankibackground.srs

import com.ankibackground.data.CardDao
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.StudyCounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import java.time.ZoneId

object QueuePolicy {


    /**
     * Show due learning and reviews before new cards. When those run out, show learning cards
     * within the learn-ahead window, avoiding an immediate repeat if another card is available.
     */
    suspend fun next(
        cards: CardDao,
        now: Long,
        dailyNewLimit: Int,
        audioSignature: String?,
        justReviewedId: Long? = null,
        usableAudio: suspend (CardEntity) -> Boolean = { true }
    ): CardEntity? {
        val deck = cards.queueDeck()
        val day = StudyWindow(now, deck?.learnAheadMinutes ?: 20)
        val due = firstUsable(usableAudio) {
            cards.nextPreparedDue(now, day.start, day.nextStart, audioSignature, it)
        }
        val lastWasNew = if (deck?.newCardOrder == "MIXED") cards.lastGradeWasNew() else null
        if (due != null && (due.fsrsState != 2 || reviewsFirst(deck, lastWasNew))) return due
        if (remainingNew(dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)) > 0) {
            firstUsable(usableAudio) { cards.nextPreparedNew(audioSignature, it) }?.let { return it }
        }
        return due ?: firstUsable(usableAudio) {
            cards.nextPreparedLearning(day.learnAheadLimit, day.nextStart, audioSignature, justReviewedId, it)
        }
    }

    private suspend fun firstUsable(
        usableAudio: suspend (CardEntity) -> Boolean,
        load: suspend (Int) -> CardEntity?
    ): CardEntity? {
        var offset = 0
        while (true) {
            val card = load(offset++) ?: return null
            if (usableAudio(card)) return card
        }
    }

    private fun reviewsFirst(deck: DeckEntity?, lastWasNew: Boolean?): Boolean =
        when (deck?.newCardOrder) {
            "NEW_FIRST" -> false
            "MIXED" -> lastWasNew != false
            else -> true
        }

    internal suspend fun preparationOrder(
        cards: CardDao, now: Long, dailyNewLimit: Int, deck: DeckEntity?
    ): List<CardEntity> {
        val day = StudyWindow(now, deck?.learnAheadMinutes ?: 20)
        val newLimit = remainingNew(
            dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)
        )
        val candidates = cards.preparationCandidates(
            deck?.id ?: 0L, now, day.start, day.nextStart, day.learnAheadLimit
        )
        val (due, later) = candidates.partition { it.dueNow }
        val orderedDue = due.map { it.card }.sortedWith(
            compareBy<CardEntity> { (it.fsrsState != 1 && it.fsrsState != 3) || it.due > now }
                .thenBy { it.due }.thenBy { it.sortIndex }.thenBy { it.id }
        )
        val (new, laterReviews) = later.partition { it.card.isNew && !it.card.suspended }
        val (ahead, future) = laterReviews.partition { it.learnAhead }
        val eligibleNew = ArrayDeque(new.take(newLimit).map { it.card })
        val reviews = ArrayDeque(orderedDue)
        var lastWasNew = if (deck?.newCardOrder == "MIXED") cards.lastGradeWasNew() else null
        val ready = buildList {
            while (reviews.isNotEmpty() && eligibleNew.isNotEmpty()) {
                val next = if (reviews.first().fsrsState != 2 || reviewsFirst(deck, lastWasNew)) {
                    reviews.removeFirst()
                } else {
                    eligibleNew.removeFirst()
                }
                add(next)
                lastWasNew = next.isNew
            }
            addAll(reviews)
            addAll(eligibleNew)
        }
        return ready + ahead.map { it.card }.sortedBy { it.due } +
            new.drop(newLimit).map { it.card } + future.map { it.card }
    }

    suspend fun hasEligibleCards(
        cards: CardDao,
        now: Long,
        dailyNewLimit: Int
    ): Boolean {
        val day = StudyWindow(now, cards.queueDeck()?.learnAheadMinutes ?: 20)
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
        deckId: Long? = null,
        learnAheadMinutes: Int = 20,
        usableAudio: ((CardEntity) -> Boolean)? = null
    ): Flow<StudyCounts> {
        val day = StudyWindow(now, learnAheadMinutes)
        val counts = cards.observeStudyCounts(
            now, day.key, day.start, day.nextStart, day.learnAheadLimit, audioSignature, deckId
        )
        if (usableAudio == null) return counts
        val candidates = cards.observeAudioCandidates(
            deckId, now, day.start, day.nextStart, day.learnAheadLimit, audioSignature
        )
        return combine(counts, candidates) { totals, eligible ->
            val prepared = eligible.filter { usableAudio(it.card) }
            totals.copy(
                prepared = prepared.size,
                preparedDue = prepared.count { it.dueNow || it.learnAhead },
                preparedNew = prepared.count { it.card.isNew && !it.card.suspended }
            )
        }.flowOn(Dispatchers.IO)
    }

    fun remainingNew(dailyNewLimit: Int, introducedToday: Int): Int =
        (dailyNewLimit - introducedToday).coerceAtLeast(0)

    private class StudyWindow(now: Long, ahead: Int, zone: ZoneId = ZoneId.systemDefault()) {
        private val date = StudyDay.date(now, zone)
        val key = date.toString()
        val start = StudyDay.startsAt(date, zone)
        val nextStart = StudyDay.startsAt(date.plusDays(1), zone)
        val learnAheadLimit = now + ahead.coerceIn(0, 1440) * 60_000L
    }
}
