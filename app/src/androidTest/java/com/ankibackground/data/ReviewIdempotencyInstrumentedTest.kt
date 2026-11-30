package com.ankibackground.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the second delivery of the same presentation cannot add a review row. Together with the
 * in-memory CommandGate tests this covers the duplicate-command acceptance criterion.
 */
@RunWith(AndroidJUnit4::class)
class ReviewIdempotencyInstrumentedTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun secondInsertWithTheSamePresentationIdIsIgnored() = runBlocking {
        val review = ReviewEntity(
            presentationId = "presentation-1",
            cardId = 1L,
            cardSourceKey = "guid:0",
            presentedAt = 1_000L,
            ratedAt = 1_100L,
            rating = 3,
            wasNew = true,
            studyDay = "2026-01-01",
            stateBefore = 0,
            stateAfter = 1,
            stabilityBefore = null,
            stabilityAfter = 3.26,
            difficultyBefore = null,
            difficultyAfter = 4.88,
            dueBefore = 0L,
            dueAfter = 1_800_000_000_000L
        )

        val first = db.reviewDao().insert(review)
        val second = db.reviewDao().insert(review)

        assertEquals(1L, first)
        assertEquals(-1L, second)
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
    }
}
