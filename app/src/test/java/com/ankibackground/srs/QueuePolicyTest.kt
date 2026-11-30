package com.ankibackground.srs

import com.ankibackground.data.CardEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class QueuePolicyTest {
    private fun card(id: Long, new: Boolean) = CardEntity(
        id = id,
        deckId = 1,
        sourceKey = "guid:$id",
        noteId = id,
        ankiCardId = id,
        guid = "guid-$id",
        sortIndex = id.toInt(),
        word = "w$id",
        front = "w$id",
        formsJson = "[]",
        definitionsJson = "[]",
        example = "",
        translation = "",
        fsrsState = if (new) 0 else 2,
        due = if (new) 0 else 100
    )

    @Test
    fun dueReviewsComeBeforeNewCards() {
        val due = listOf(card(10, false), card(11, false))
        val new = listOf(card(1, true), card(2, true), card(3, true))
        val queue = QueuePolicy.build(due, new, introducedToday = 0, dailyNewLimit = 1)
        assertEquals(listOf(10L, 11L, 1L), queue.map { it.id })
    }

    @Test
    fun newLimitIsReducedByCardsAlreadyIntroducedToday() {
        val queue = QueuePolicy.build(
            due = emptyList(),
            newCards = (1L..5L).map { card(it, true) },
            introducedToday = 5,
            dailyNewLimit = 8
        )
        assertEquals(listOf(1L, 2L, 3L), queue.map { it.id })
    }

    @Test
    fun zeroLimitStillAllowsDueReviews() {
        val queue = QueuePolicy.build(
            due = listOf(card(9, false)),
            newCards = listOf(card(1, true)),
            introducedToday = 0,
            dailyNewLimit = 0
        )
        assertEquals(listOf(9L), queue.map { it.id })
    }

    @Test
    fun reachedDailyLimitAddsNoNewCards() {
        val queue = QueuePolicy.build(
            due = emptyList(),
            newCards = listOf(card(1, true)),
            introducedToday = 20,
            dailyNewLimit = 20
        )
        assertEquals(emptyList<Long>(), queue.map { it.id })
    }

    @Test
    fun studyDayUsesLocalDate() {
        val t = 1_700_000_000_000L
        assertEquals("2023-11-14", StudyDay.key(t, java.time.ZoneId.of("UTC")))
    }
}
