package com.ankibackground.session

import android.app.Application
import androidx.room.Room
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.CardStudyState
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.Side
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionReviewTransactionsTest {
    private lateinit var db: AppDatabase
    private lateinit var transactions: SessionReviewTransactions
    private val now = StudyDay.startsAt(LocalDate.of(2026, 11, 30)) + 6 * 60 * 60_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        transactions = SessionReviewTransactions(db) { now }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun concurrentGradesCommitOneReviewAndAdvanceOnce() = runBlocking {
        val first = insertCard(1)
        val next = insertCard(2)
        val session = answering(first)
        val results = listOf(
            async { grade(session, Rating.GOOD) },
            async { grade(session, Rating.GOOD) }
        ).awaitAll()

        val result = results.filterNotNull().single()
        assertEquals(next, result.nextCard)
        assertEquals(result.row, db.sessionDao().get())
        assertNotEquals(session.presentationId, result.row.presentationId)
        assertEquals(session.presentationId, result.row.undoPresentationId)
        assertEquals(Side.QUESTION.name, result.row.side)
        assertEquals(1, result.row.reviewedCount)
        assertEquals(1, result.row.goodCount)
        val saved = checkNotNull(db.cardDao().byId(first.id))
        val review = checkNotNull(db.reviewDao().byPresentation(requireNotNull(session.presentationId)))
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(1, saved.reps)
        assertEquals(StudyDay.key(now), saved.introducedOn)
        assertTrue(review.wasNew)
        assertEquals(saved.studyState.storageCode, review.stateAfter)
        assertEquals(saved.due, review.dueAfter)
        assertEquals(session.presentationStartedAt, review.presentedAt)
        assertNull(db.cardDao().byId(next.id)?.introducedOn)
    }

    @Test
    fun anExistingReviewRejectsTheSamePresentationEvenIfItIsStillActive() = runBlocking {
        val card = insertCard(1)
        val session = answering(card)
        checkNotNull(grade(session, Rating.EASY))
        val review = db.reviewDao().byPresentation(requireNotNull(session.presentationId))

        // Simulate a persisted answer and its review both existing before the command arrives.
        db.cardDao().update(card)
        db.sessionDao().put(session)
        assertNull(grade(session, Rating.AGAIN))

        assertEquals(session, db.sessionDao().get())
        assertEquals(card, db.cardDao().byId(card.id))
        assertEquals(review, db.reviewDao().byPresentation(requireNotNull(session.presentationId)))
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
    }

    @Test
    fun aFailedSessionWriteRollsBackTheGradeAndIntroduction() = runBlocking {
        val card = insertCard(1)
        val session = answering(card)
        rejectSessionWrites()

        val failure = runCatching { grade(session, Rating.GOOD) }.exceptionOrNull()

        assertTrue("Expected session write failure, got $failure", failure?.message.orEmpty().contains("rejected session write"))
        assertEquals(session, db.sessionDao().get())
        assertEquals(card, db.cardDao().byId(card.id))
        assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
    }

    @Test
    fun finalGradeCanBeUndoneAfterRestartWithoutReplacingRefreshedCardFields() = runBlocking {
        val original = insertCard(1) {
            copy(
                fsrsState = CardStudyState.REVIEW.storageCode,
                stability = 6.0,
                difficulty = 5.0,
                due = now - 1,
                lastReview = now - 6 * 86_400_000,
                reps = 8,
                lapses = 2,
                introducedOn = "2026-10-01",
                updatedAt = now - 6 * 86_400_000
            )
        }
        val session = answering(original)
        val refreshed = original.copy(
            word = "Imported content",
            wordTtsPath = "tts/rebuilt-word.wav",
            answerAudioPathsJson = "[\"tts/rebuilt-answer.wav\"]",
            audioSignature = "rebuild",
            audioPreparedAt = now - 10
        )
        db.cardDao().update(refreshed)

        val graded = checkNotNull(grade(session, Rating.GOOD))
        assertFalse(graded.row.active)
        assertEquals(now, graded.row.finishedAt)
        val afterGrade = checkNotNull(db.cardDao().byId(original.id))
        assertEquals(refreshed.word, afterGrade.word)
        assertEquals(refreshed.wordTtsPath, afterGrade.wordTtsPath)
        assertEquals(refreshed.answerAudioPathsJson, afterGrade.answerAudioPathsJson)
        assertEquals(refreshed.audioSignature, afterGrade.audioSignature)
        assertEquals(refreshed.audioPreparedAt, afterGrade.audioPreparedAt)

        db.cardDao().update(afterGrade.copy(wordAudioPath = "recorded/fresh.mp3", updatedAt = now + 10))
        val restarted = SessionReviewTransactions(db) { now + 20 }
        val undone = checkNotNull(restarted.undo(paused = false))

        assertNotEquals(session.presentationId, undone.row.presentationId)
        assertEquals(session.copy(presentationId = undone.row.presentationId), undone.row)
        assertEquals(undone.row, db.sessionDao().get())
        assertEquals(refreshed.copy(wordAudioPath = "recorded/fresh.mp3", updatedAt = now + 10), undone.card)
        assertEquals(undone.card, db.cardDao().byId(original.id))
        assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertNull(restarted.undo(paused = false))
    }

    @Test
    fun aFailedSessionWriteRollsBackUndoIncludingDeckSelection() = runBlocking {
        val card = insertCard(1)
        val session = answering(card)
        val graded = checkNotNull(grade(session, Rating.EASY))
        val saved = db.cardDao().byId(card.id)
        val review = db.reviewDao().byPresentation(requireNotNull(session.presentationId))
        val otherDeck = DeckEntity(2L, "Other deck", 0, null, importedAt = 2L)
        db.importDao().putDeck(DeckEntity(card.deckId, "Study deck", 1, null, importedAt = 1L))
        db.importDao().putDeck(otherDeck)
        rejectSessionWrites()

        val failure = runCatching { transactions.undo(paused = false) }.exceptionOrNull()

        assertTrue("Expected session write failure, got $failure", failure?.message.orEmpty().contains("rejected session write"))
        assertEquals(graded.row, db.sessionDao().get())
        assertEquals(saved, db.cardDao().byId(card.id))
        assertEquals(review, db.reviewDao().byPresentation(requireNotNull(session.presentationId)))
        assertEquals(otherDeck, db.importDao().getActiveDeck())
    }

    private suspend fun insertCard(
        index: Int,
        customize: CardEntity.() -> CardEntity = { this }
    ): CardEntity {
        val card = CardEntity(
            deckId = 1L,
            sourceKey = "card-$index",
            noteId = index.toLong(),
            ankiCardId = index.toLong(),
            guid = "note-$index",
            sortIndex = index,
            word = "Wort $index",
            front = "Wort $index",
            formsJson = "[]",
            definitionsJson = "[\"word\"]",
            example = "",
            translation = "",
            audioSignature = "prepared"
        ).customize()
        return card.copy(id = db.cardDao().insert(card))
    }

    private suspend fun answering(card: CardEntity): SessionStateEntity =
        SessionStateEntity(
            active = true,
            cardId = card.id,
            side = Side.ANSWER.name,
            presentationId = "current-presentation",
            presentationStartedAt = now - 1_000,
            sessionStartedAt = now - 5_000,
            deckId = card.deckId
        ).also { db.sessionDao().put(it) }

    private suspend fun grade(session: SessionStateEntity, rating: Rating) =
        transactions.grade(requireNotNull(session.presentationId), rating, 20, { "prepared" }) { _, _ -> true }

    private fun rejectSessionWrites() {
        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER reject_session_write BEFORE INSERT ON session_state
            BEGIN
                SELECT RAISE(ABORT, 'rejected session write');
            END
            """.trimIndent()
        )
    }
}
