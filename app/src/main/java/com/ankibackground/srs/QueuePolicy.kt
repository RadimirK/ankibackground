package com.ankibackground.srs

import com.ankibackground.data.CardDao
import com.ankibackground.data.CardEntity
import com.ankibackground.data.CardStudyState
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.QueueOrder
import com.ankibackground.data.StudyCounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import java.time.ZoneId

object QueuePolicy {
    private const val CANDIDATE_BATCH_SIZE = 32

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
        val order = deck?.queueOrder ?: QueueOrder.REVIEWS_FIRST
        val day = StudyWindow(now, deck?.learnAheadMinutes ?: 20)
        val due = firstUsable(usableAudio) { limit, offset ->
            cards.preparedDueCandidates(now, day.start, day.nextStart, audioSignature, limit, offset)
        }
        val lastWasNew = if (order == QueueOrder.MIXED) cards.lastGradeWasNew() else null
        if (due != null && (due.studyState != CardStudyState.REVIEW || reviewsFirst(order, lastWasNew))) return due
        if (remainingNew(dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)) > 0) {
            firstUsable(usableAudio) { limit, offset ->
                cards.preparedNewCandidates(audioSignature, limit, offset)
            }?.let { return it }
        }
        return due ?: firstUsable(usableAudio) { limit, offset ->
            cards.preparedLearningCandidates(
                day.learnAheadLimit, day.nextStart, audioSignature, justReviewedId, limit, offset
            )
        }
    }

    private suspend fun firstUsable(
        usableAudio: suspend (CardEntity) -> Boolean,
        load: suspend (limit: Int, offset: Int) -> List<CardEntity>
    ): CardEntity? {
        var offset = 0
        // Most selections use the first row. Fetch larger pages once a file check fails.
        var limit = 1
        while (true) {
            val candidates = load(limit, offset)
            for (card in candidates) {
                if (usableAudio(card)) return card
            }
            if (candidates.size < limit) return null
            offset += candidates.size
            limit = CANDIDATE_BATCH_SIZE
        }
    }

    private fun reviewsFirst(order: QueueOrder, lastWasNew: Boolean?): Boolean =
        when (order) {
            QueueOrder.NEW_FIRST -> false
            QueueOrder.MIXED -> lastWasNew != false
            QueueOrder.REVIEWS_FIRST -> true
        }

    internal suspend fun preparationOrder(
        cards: CardDao, now: Long, dailyNewLimit: Int, deck: DeckEntity?
    ): List<CardEntity> {
        val order = deck?.queueOrder ?: QueueOrder.REVIEWS_FIRST
        val day = StudyWindow(now, deck?.learnAheadMinutes ?: 20)
        val newLimit = remainingNew(
            dailyNewLimit, cards.introducedOn(day.key, day.start, day.nextStart)
        )
        val candidates = cards.preparationCandidates(
            deck?.id ?: 0L, now, day.start, day.nextStart, day.learnAheadLimit
        )
        val (due, later) = candidates.partition { it.dueNow }
        val orderedDue = due.map { it.card }.sortedWith(
            compareBy<CardEntity> {
                val state = CardStudyState.fromCode(it.fsrsState)
                (state != CardStudyState.LEARNING && state != CardStudyState.RELEARNING) || it.due > now
            }
                .thenBy { it.due }.thenBy { it.sortIndex }.thenBy { it.id }
        )
        val (new, laterReviews) = later.partition { it.card.isNew && !it.card.suspended }
        val (ahead, future) = laterReviews.partition { it.learnAhead }
        val eligibleNew = ArrayDeque(new.take(newLimit).map { it.card })
        val reviews = ArrayDeque(orderedDue)
        var lastWasNew = if (order == QueueOrder.MIXED) cards.lastGradeWasNew() else null
        val ready = buildList {
            while (reviews.isNotEmpty() && eligibleNew.isNotEmpty()) {
                val next = if (reviews.first().studyState != CardStudyState.REVIEW || reviewsFirst(order, lastWasNew)) {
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
        val readiness = candidates.map { eligible ->
            var ready = 0
            var due = 0
            var new = 0
            for (candidate in eligible) {
                if (!usableAudio(candidate.card)) continue
                ready++
                if (candidate.dueNow || candidate.learnAhead) due++
                if (candidate.card.isNew && !candidate.card.suspended) new++
            }
            AudioCounts(ready, due, new)
        }.flowOn(Dispatchers.IO)
        return combine(counts, readiness) { totals, audio ->
            totals.copy(prepared = audio.ready, preparedDue = audio.due, preparedNew = audio.new)
        }
    }

    private data class AudioCounts(val ready: Int, val due: Int, val new: Int)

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
