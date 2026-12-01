package com.ankibackground.srs

import androidx.room.Room
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.ReviewEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueuePolicyTest {
    private lateinit var db: AppDatabase

    private val minute = 60_000L
    private val now = StudyDay.startsAt(LocalDate.of(2023, 11, 14)) + 6 * 60 * minute
    private val today = StudyDay.key(now)
    private val tomorrow = StudyDay.startsAt(StudyDay.date(now).plusDays(1))
    private val signature = "current-audio"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun card(
        id: Long,
        sortIndex: Int = id.toInt(),
        due: Long? = null,
        state: Int = if (due == null) 0 else 2,
        lastReview: Long? = null,
        introducedOn: String? = null,
        audioSignature: String? = signature
    ) = CardEntity(
        id = id,
        deckId = 1,
        sourceKey = "guid:$id",
        noteId = id,
        ankiCardId = id,
        guid = "guid-$id",
        sortIndex = sortIndex,
        word = "w$id",
        front = "w$id",
        formsJson = "[]",
        definitionsJson = "[]",
        example = "",
        translation = "",
        fsrsState = state,
        due = due ?: 0L,
        lastReview = lastReview,
        introducedOn = introducedOn,
        audioSignature = audioSignature
    )

    private suspend fun next(dailyNewLimit: Int = 1, justReviewedId: Long? = null): CardEntity? =
        QueuePolicy.next(db.cardDao(), now, dailyNewLimit, signature, justReviewedId)

    @Test
    fun clockBoundaryChangesOnlyWhenDueTimeOrLearningWindowIsCrossed() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, due = now + 21 * minute, state = 1))
        cards.insert(card(2, due = now + minute).copy(suspended = true))
        cards.insert(card(3, due = now + minute).copy(deckId = 2))
        suspend fun boundary(at: Long) = cards.libraryClockBoundary(1, at, at + 20 * minute)
        assertEquals(boundary(now), boundary(now + minute - 1))
        assertEquals(now + 21 * minute, boundary(now + minute).lastLearningDue)
        assertNull(boundary(now + 20 * minute).lastDue)
        assertEquals(now + 21 * minute, boundary(now + 21 * minute).lastDue)
    }

    @Test
    fun mixedOrderAlternatesAcrossGradedPresentations() = runBlocking {
        db.importDao().putDeck(com.ankibackground.data.DeckEntity(1, "Study", 2, null, now, newCardOrder = "MIXED"))
        db.cardDao().insert(card(1, due = now - minute))
        db.cardDao().insert(card(2))
        val review = ReviewEntity("first", 1, "guid:1", now, now, 3, false, today,
            2, 2, 2.0, 3.0, 4.0, 4.0, now, tomorrow)
        assertEquals(1L, next()?.id)
        db.reviewDao().insert(review)
        assertEquals(2L, next()?.id)
        db.reviewDao().insert(review.copy(presentationId = "second", cardId = 2, wasNew = true, ratedAt = now + 1))
        assertEquals(1L, next()?.id)
    }

    @Test
    fun preparationFollowsMixedQueueWithLearningPriorityAndDailyNewLimit() = runBlocking {
        val cards = db.cardDao()
        val deck = DeckEntity(1, "Study", 9, null, now, newCardOrder = "MIXED")
        db.importDao().putDeck(deck)
        cards.insert(card(1, due = now - minute))
        cards.insert(card(2, due = now - minute / 2))
        cards.insert(card(3))
        cards.insert(card(4))
        cards.insert(card(5))
        cards.insert(card(6, due = now - 1, state = 1, lastReview = now - 1))
        cards.insert(card(7, due = now + minute, state = 1, lastReview = now))
        cards.insert(card(8, due = tomorrow))
        cards.insert(card(9).copy(suspended = true))

        val order = QueuePolicy.preparationOrder(cards, now, dailyNewLimit = 2, deck = deck)
        assertEquals(listOf(6L, 3L, 1L, 4L, 2L, 7L, 5L, 8L, 9L), order.map { it.id })
    }

    @Test
    fun offlineQueueSkipsUnusableAudioDespiteSavedSignatures() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, due = now - 1, audioSignature = "previous"))
        cards.insert(card(2, due = now, audioSignature = "previous"))
        cards.insert(card(3))

        val next = QueuePolicy.next(cards, now, 0, CACHED_AUDIO_SIGNATURE) { it.id != 1L }
        val counts = QueuePolicy.observeStudyCounts(cards, now, CACHED_AUDIO_SIGNATURE) { it.id != 1L }.first()

        assertEquals(2L, next?.id)
        assertEquals(1, counts.preparedDue)
        assertEquals(2, counts.prepared)
    }

    @Test
    fun validatedCountsReuseFileChecksAcrossVoiceChangesAndRefreshWhenCardAudioChanges() = runBlocking {
        val cards = db.cardDao()
        val oldVoice = "previous"
        val oldLearning = card(3, due = now + minute, state = 1, audioSignature = oldVoice)
        cards.insert(card(1, due = now, audioSignature = RECORDED_AUDIO_SIGNATURE))
        cards.insert(card(2))
        cards.insert(oldLearning)
        cards.insert(card(4, due = now).copy(explanationAudioPath = "missing"))
        cards.insert(card(5, audioSignature = null))
        cards.insert(card(6, audioSignature = oldVoice).copy(suspended = true))
        cards.insert(card(7).copy(deckId = 2))

        val signatures = MutableStateFlow<String?>(CACHED_AUDIO_SIGNATURE)
        val checks = AtomicInteger()
        val updates = QueuePolicy.observeValidatedStudyCounts(cards, now, signatures, deckId = 1) {
            checks.incrementAndGet()
            it.explanationAudioPath != "missing"
        }.produceIn(this)
        try {
            withTimeout(5_000) {
                suspend fun assertCounts(voice: String?, prepared: Int, due: Int, new: Int) {
                    signatures.value = voice
                    val (emittedVoice, counts) = updates.receive()
                    assertEquals(voice, emittedVoice)
                    assertEquals(6, counts.total)
                    assertEquals(prepared, counts.prepared)
                    assertEquals(due, counts.preparedDue)
                    assertEquals(new, counts.preparedNew)
                }

                assertCounts(CACHED_AUDIO_SIGNATURE, prepared = 4, due = 2, new = 1)
                val initialChecks = checks.get()
                assertEquals(5, initialChecks)
                assertCounts(signature, prepared = 2, due = 1, new = 1)
                assertCounts(oldVoice, prepared = 3, due = 2, new = 0)
                assertCounts("unprepared", prepared = 1, due = 1, new = 0)
                assertCounts(null, prepared = 1, due = 1, new = 0)
                assertCounts(RECORDED_AUDIO_SIGNATURE, prepared = 1, due = 1, new = 0)
                assertCounts(CACHED_AUDIO_SIGNATURE, prepared = 4, due = 2, new = 1)
                assertEquals(initialChecks, checks.get())

                cards.update(oldLearning.copy(explanationAudioPath = "missing"))
                while (updates.receive().second.preparedDue != 1) { /* wait for candidate invalidation */ }
                assertTrue(checks.get() > initialChecks)
            }
        } finally {
            updates.cancel()
        }
        Unit
    }

    @Test
    fun reviewCountChangesDoNotRescanAudioFiles() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1))
        val checks = AtomicInteger()
        val updates = QueuePolicy.observeStudyCounts(cards, now, signature, deckId = 1) {
            checks.incrementAndGet()
            true
        }.produceIn(this)
        try {
            withTimeout(5_000) {
                assertEquals(1, updates.receive().preparedNew)
                val initialChecks = checks.get()
                db.reviewDao().insert(ReviewEntity("grade", 1, "guid:1", now, now, 3, true, today,
                    0, 1, null, 2.0, null, 4.0, now, tomorrow))
                while (updates.receive().introducedToday != 1) { /* wait for Room invalidation */ }
                assertEquals(initialChecks, checks.get())

                cards.insert(card(2))
                while (updates.receive().preparedNew != 2) { /* wait for both queries */ }
                assertTrue(checks.get() > initialChecks)
            }
        } finally {
            updates.cancel()
        }
        Unit
    }

    @Test
    fun deckOrderLearnAheadAndSuspensionApplyToRealQueue() = runBlocking {
        val cards = db.cardDao()
        val decks = db.importDao()
        decks.putDeck(com.ankibackground.data.DeckEntity(1, "Study", 5, null, now))
        cards.insert(card(1, due = now - 1).copy(suspended = true))
        cards.insert(card(2).copy(suspended = true))
        cards.insert(card(3, due = now - 1))
        cards.insert(card(4))
        cards.insert(card(5, due = now + minute, state = 1, lastReview = now))
        assertEquals(3L, next()?.id)
        decks.setQueueOptions(1, "1 10", "10", 0, "NEW_FIRST")
        assertEquals(4L, next()?.id)
        cards.update(card(3, due = tomorrow))
        assertNull(next(dailyNewLimit = 0))
        decks.setQueueOptions(1, "1 10", "10", 20, "MIXED")
        assertEquals(5L, next(dailyNewLimit = 0)?.id)
    }

    @Test
    fun dueReviewsComeBeforeNewCardsAndFollowDueThenDeckOrder() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1))
        cards.insert(card(2, due = now))
        cards.insert(card(3, due = now - 1))
        cards.insert(card(11, sortIndex = 2, due = now - 1))
        cards.insert(card(10, sortIndex = 2, due = now - 1))

        assertEquals(10L, next()?.id)
        cards.update(card(10, sortIndex = 2, due = now - 1, audioSignature = null))
        assertEquals(11L, next()?.id)
    }

    @Test
    fun newCardsFollowDeckOrderUntilTheDailyLimitIsReached() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, sortIndex = 3))
        cards.insert(card(3, sortIndex = 1))
        cards.insert(card(2, sortIndex = 1))
        cards.insert(card(4, due = tomorrow, introducedOn = today))
        cards.insert(card(5, due = tomorrow, introducedOn = "2023-11-13"))

        assertEquals(2L, next(dailyNewLimit = 2)?.id)
        cards.update(card(2, sortIndex = 1, audioSignature = null))
        assertEquals(3L, next(dailyNewLimit = 2)?.id)
        assertNull(next(dailyNewLimit = 1))
        assertEquals(3, QueuePolicy.remainingNew(dailyNewLimit = 8, introducedToday = 5))
        assertEquals(0, QueuePolicy.remainingNew(dailyNewLimit = 1, introducedToday = 2))
    }

    @Test
    fun zeroLimitStillAllowsDueReviews() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1))
        cards.insert(card(9, due = now))

        assertEquals(9L, next(dailyNewLimit = 0)?.id)
        cards.update(card(9, due = tomorrow))
        assertNull(next(dailyNewLimit = 0))
    }

    @Test
    fun readyCountsAndQueueMatchTheCurrentSignatureBeforeApplyingTheDailyLimit() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, due = now - 1, audioSignature = "old"))
        cards.insert(card(2, due = now))
        cards.insert(card(3, due = tomorrow, introducedOn = today, audioSignature = "old"))
        cards.insert(card(4, audioSignature = null))
        cards.insert(card(5))

        assertEquals(2L, next()?.id)
        assertNull(QueuePolicy.next(cards, now, dailyNewLimit = 2, audioSignature = null))
        assertTrue(QueuePolicy.hasEligibleCards(cards, now, dailyNewLimit = 1))

        val counts = QueuePolicy.observeStudyCounts(cards, now, signature).first()
        assertEquals(5, counts.total)
        assertEquals(2, counts.due)
        assertEquals(2, counts.newCards)
        assertEquals(1, counts.introducedToday)
        assertEquals(2, counts.prepared)
        assertEquals(1, counts.preparedDue)
        assertEquals(1, counts.preparedNew)

        val withoutSignature = QueuePolicy.observeStudyCounts(cards, now, null).first()
        assertEquals(0, withoutSignature.prepared)
        assertEquals(0, withoutSignature.preparedNew)

        cards.update(card(2, due = tomorrow))
        assertEquals(5L, next(dailyNewLimit = 2)?.id)
        assertNull(next(dailyNewLimit = 1))
    }

    @Test
    fun dueLearningPrecedesReviewsAndLearningAheadFollowsNewCards() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, due = now - minute))
        cards.insert(card(2, due = now, state = 3))
        cards.insert(card(3, due = now + minute, state = 1))
        cards.insert(card(4, due = now + 20 * minute, state = 3))
        cards.insert(card(5))
        cards.insert(card(6, due = now + 20 * minute + 1, state = 1))

        assertEquals(2L, next()?.id)
        cards.update(card(2, due = tomorrow))
        assertEquals(1L, next()?.id)
        cards.update(card(1, due = tomorrow))
        assertEquals(5L, next()?.id)
        assertEquals(3L, next(dailyNewLimit = 0)?.id)
        assertEquals(4L, next(dailyNewLimit = 0, justReviewedId = 3)?.id)
        cards.update(card(4, due = tomorrow, state = 3))
        assertEquals(3L, next(dailyNewLimit = 0, justReviewedId = 3)?.id)
        assertEquals(1, QueuePolicy.observeStudyCounts(cards, now, signature).first().preparedDue)
        cards.update(card(3, due = tomorrow, state = 1))
        assertNull(next(dailyNewLimit = 0))
    }

    @Test
    fun dayBoundaryKeepsTomorrowLearningOutAndReleasesLegacyReviewAndLearningAtRollover() = runBlocking {
        val cards = db.cardDao()
        val beforeBoundary = tomorrow - minute
        cards.insert(card(1, due = tomorrow + 5 * minute, state = 1, lastReview = beforeBoundary))
        cards.insert(card(2, due = tomorrow + 6 * 60 * minute, state = 2, lastReview = beforeBoundary))

        assertNull(QueuePolicy.next(cards, beforeBoundary, 0, signature))
        assertEquals(0, QueuePolicy.observeStudyCounts(cards, beforeBoundary, signature).first().preparedDue)
        assertEquals(1L, QueuePolicy.next(cards, tomorrow, 0, signature)?.id)
        assertEquals(2, QueuePolicy.observeStudyCounts(cards, tomorrow, signature).first().preparedDue)
    }

    @Test
    fun oldMidnightLabelsUseFirstGradeTimeForTheNewCardLimit() = runBlocking {
        val cards = db.cardDao()
        val afterMidnight = tomorrow - 2 * 60 * minute
        cards.insert(card(1, due = tomorrow + 24 * 60 * minute, introducedOn = StudyDay.key(tomorrow)))
        cards.insert(card(2))
        db.reviewDao().insert(ReviewEntity(
            presentationId = "legacy-first-grade",
            cardId = 1,
            cardSourceKey = "guid:1",
            presentedAt = afterMidnight,
            ratedAt = afterMidnight,
            rating = 3,
            wasNew = true,
            studyDay = StudyDay.key(tomorrow),
            stateBefore = 0,
            stateAfter = 2,
            stabilityBefore = null,
            stabilityAfter = 1.0,
            difficultyBefore = null,
            difficultyAfter = 5.0,
            dueBefore = 0L,
            dueAfter = tomorrow + 24 * 60 * minute
        ))

        assertNull(QueuePolicy.next(cards, afterMidnight, 1, signature))
        assertEquals(1, QueuePolicy.observeStudyCounts(cards, afterMidnight, signature).first().introducedToday)
        assertEquals(2L, QueuePolicy.next(cards, tomorrow, 1, signature)?.id)
        assertEquals(0, QueuePolicy.observeStudyCounts(cards, tomorrow, signature).first().introducedToday)
    }

    @Test
    fun studyDayUsesFourInTheMorningLocalTimeAcrossDaylightSaving() {
        val zone = ZoneId.of("America/New_York")
        val boundary = Instant.parse("2026-03-08T08:00:00Z").toEpochMilli()
        assertEquals("2026-03-07", StudyDay.key(boundary - 1, zone))
        assertEquals("2026-03-08", StudyDay.key(boundary, zone))
        assertEquals(boundary, StudyDay.startsAt(StudyDay.date(boundary, zone), zone))
        val previousBoundary = StudyDay.startsAt(StudyDay.date(boundary - 1, zone), zone)
        assertEquals(23 * 60 * minute, boundary - previousBoundary)
    }
}
