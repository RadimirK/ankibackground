package com.ankibackground.srs

import androidx.room.Room
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueuePolicyTest {
    private lateinit var db: AppDatabase

    private val now = 100L
    private val today = "2023-11-14"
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
        fsrsState = if (due == null) 0 else 2,
        due = due ?: 0L,
        introducedOn = introducedOn,
        audioSignature = audioSignature
    )

    private suspend fun next(dailyNewLimit: Int = 1, excludeId: Long? = null): CardEntity? =
        QueuePolicy.next(db.cardDao(), now, today, dailyNewLimit, signature, excludeId)

    @Test
    fun dueReviewsComeBeforeNewCardsAndFollowDueThenDeckOrder() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1))
        cards.insert(card(2, due = now))
        cards.insert(card(3, due = now - 1))
        cards.insert(card(11, sortIndex = 2, due = now - 1))
        cards.insert(card(10, sortIndex = 2, due = now - 1))

        assertEquals(10L, next()?.id)
        assertEquals(11L, next(excludeId = 10)?.id)
    }

    @Test
    fun newCardsFollowDeckOrderUntilTheDailyLimitIsReached() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, sortIndex = 3))
        cards.insert(card(3, sortIndex = 1))
        cards.insert(card(2, sortIndex = 1))
        cards.insert(card(4, due = now + 1, introducedOn = today))
        cards.insert(card(5, due = now + 1, introducedOn = "2023-11-13"))

        assertEquals(2L, next(dailyNewLimit = 2)?.id)
        assertEquals(3L, next(dailyNewLimit = 2, excludeId = 2)?.id)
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
        assertNull(next(dailyNewLimit = 0, excludeId = 9))
    }

    @Test
    fun readyCountsAndQueueMatchTheCurrentSignatureBeforeApplyingTheDailyLimit() = runBlocking {
        val cards = db.cardDao()
        cards.insert(card(1, due = now - 1, audioSignature = "old"))
        cards.insert(card(2, due = now))
        cards.insert(card(3, due = now + 1, introducedOn = today, audioSignature = "old"))
        cards.insert(card(4, audioSignature = null))
        cards.insert(card(5))

        assertEquals(2L, next()?.id)
        assertEquals(5L, next(dailyNewLimit = 2, excludeId = 2)?.id)
        assertNull(next(dailyNewLimit = 1, excludeId = 2))
        assertNull(QueuePolicy.next(cards, now, today, dailyNewLimit = 2, audioSignature = null))
        assertEquals(true, QueuePolicy.hasEligibleCards(cards, now, today, dailyNewLimit = 1, excludeId = 2))

        val counts = cards.observeStudyCounts(now, today, signature).first()
        assertEquals(5, counts.total)
        assertEquals(2, counts.due)
        assertEquals(2, counts.newCards)
        assertEquals(1, counts.introducedToday)
        assertEquals(2, counts.prepared)
        assertEquals(1, counts.preparedDue)
        assertEquals(1, counts.preparedNew)

        val withoutSignature = cards.observeStudyCounts(now, today, null).first()
        assertEquals(0, withoutSignature.prepared)
        assertEquals(0, withoutSignature.preparedNew)
    }

    @Test
    fun studyDayUsesLocalDate() {
        val t = 1_700_000_000_000L
        assertEquals("2023-11-14", StudyDay.key(t, java.time.ZoneId.of("UTC")))
    }
}
