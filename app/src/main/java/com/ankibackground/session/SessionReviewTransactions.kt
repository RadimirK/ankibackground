package com.ankibackground.session

import androidx.room.withTransaction
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.ReviewEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.Side
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Commits each review and its session transition as one Room transaction. */
internal class SessionReviewTransactions(
    private val db: AppDatabase,
    private val nowMillis: () -> Long
) {
    data class GradeResult(
        val row: SessionStateEntity,
        val nextCard: CardEntity?,
        val waitingForAudio: Boolean
    )

    data class UndoResult(val row: SessionStateEntity, val card: CardEntity)

    suspend fun grade(
        presentationId: String,
        rating: Rating,
        defaultDailyNewLimit: Int,
        currentAudioSignature: () -> String?,
        isAudioReady: suspend (CardEntity, String?) -> Boolean
    ): GradeResult? {
        val now = nowMillis()
        val today = StudyDay.key(now)
        return db.withTransaction {
            val sessions = db.sessionDao()
            val row = sessions.get() ?: return@withTransaction null
            if (!row.active || row.presentationId != presentationId || row.side != Side.ANSWER.name || row.paused) {
                return@withTransaction null
            }
            val cardId = row.cardId ?: return@withTransaction null
            val cards = db.cardDao()
            val card = cards.byId(cardId) ?: return@withTransaction null
            val decks = db.importDao()
            val activeDeck = decks.getActiveDeck()
            val cardDeck = if (activeDeck?.id == card.deckId) activeDeck else decks.deckById(card.deckId)
            val newCardLimit = activeDeck?.dailyNewLimit ?: defaultDailyNewLimit
            val scheduled = scheduleGrade(card, rating, now, cardDeck)
            val review = ReviewEntity(
                presentationId = presentationId,
                cardId = card.id,
                cardSourceKey = card.sourceKey,
                presentedAt = row.presentationStartedAt,
                ratedAt = now,
                rating = rating.value,
                wasNew = card.isNew,
                studyDay = today,
                stateBefore = card.fsrsState,
                stateAfter = scheduled.state.storageCode,
                stabilityBefore = card.stability,
                stabilityAfter = scheduled.stability,
                difficultyBefore = card.difficulty,
                difficultyAfter = scheduled.difficulty,
                dueBefore = card.due,
                dueAfter = scheduled.due,
                scheduleBeforeJson = Json.encodeToString(ReviewScheduleBefore(card))
            )
            if (db.reviewDao().insert(review) == -1L) return@withTransaction null
            cards.updateSchedule(
                id = card.id,
                state = scheduled.state.storageCode,
                step = scheduled.step,
                stability = scheduled.stability,
                difficulty = scheduled.difficulty,
                due = scheduled.due,
                lastReview = scheduled.lastReview,
                reps = scheduled.reps,
                lapses = scheduled.lapses,
                updatedAt = now
            )
            if (card.isNew) cards.markIntroduced(card.id, today)

            val signature = currentAudioSignature()
            val next = QueuePolicy.next(cards, now, newCardLimit, signature, justReviewedId = card.id) {
                isAudioReady(it, signature)
            }
            val nextRow = row.copy(
                active = next != null,
                cardId = next?.id,
                side = Side.QUESTION.name,
                presentationId = next?.let { newId() },
                presentationStartedAt = if (next != null) now else 0L,
                paused = false,
                finishedAt = now.takeIf { next == null },
                undoPresentationId = presentationId,
                reviewedCount = row.reviewedCount + 1,
                goodCount = row.goodCount + if (rating == Rating.GOOD) 1 else 0,
                againCount = row.againCount + if (rating == Rating.AGAIN) 1 else 0,
                hardCount = row.hardCount + if (rating == Rating.HARD) 1 else 0,
                easyCount = row.easyCount + if (rating == Rating.EASY) 1 else 0
            )
            sessions.put(nextRow)
            GradeResult(nextRow, next, next == null && QueuePolicy.hasEligibleCards(cards, now, newCardLimit))
        }
    }

    suspend fun undo(paused: Boolean): UndoResult? {
        return db.withTransaction {
            val sessions = db.sessionDao()
            val session = sessions.get() ?: return@withTransaction null
            val presentation = session.undoPresentationId ?: return@withTransaction null
            val reviews = db.reviewDao()
            val review = reviews.byPresentation(presentation) ?: return@withTransaction null
            val previous = review.scheduleBeforeJson?.let {
                Json.decodeFromString<ReviewScheduleBefore>(it)
            } ?: return@withTransaction null
            val cards = db.cardDao()
            val card = cards.byId(review.cardId) ?: return@withTransaction null
            if (card.sourceKey != review.cardSourceKey) return@withTransaction null
            val decks = db.importDao()
            if (decks.getActiveDeck()?.id != card.deckId) {
                decks.selectDeck(card.deckId, nowMillis())
            }

            cards.restoreSchedule(
                id = card.id,
                state = review.stateBefore,
                step = previous.step,
                stability = review.stabilityBefore,
                difficulty = review.difficultyBefore,
                due = review.dueBefore,
                lastReview = previous.lastReview,
                reps = previous.reps,
                lapses = previous.lapses,
                introducedOn = previous.introducedOn,
                updatedAt = if (card.updatedAt == review.ratedAt) previous.updatedAt else card.updatedAt
            )
            reviews.delete(presentation)
            val restored = session.copy(
                active = true,
                cardId = card.id,
                side = Side.ANSWER.name,
                presentationId = newId(),
                presentationStartedAt = review.presentedAt,
                paused = paused,
                finishedAt = null,
                undoPresentationId = null,
                reviewedCount = session.reviewedCount - 1,
                goodCount = session.goodCount - if (review.rating == Rating.GOOD.value) 1 else 0,
                againCount = session.againCount - if (review.rating == Rating.AGAIN.value) 1 else 0,
                hardCount = session.hardCount - if (review.rating == Rating.HARD.value) 1 else 0,
                easyCount = session.easyCount - if (review.rating == Rating.EASY.value) 1 else 0
            )
            sessions.put(restored)
            UndoResult(restored, checkNotNull(cards.byId(card.id)))
        }
    }

    private fun newId(): String = UUID.randomUUID().toString()
}

@Serializable
private data class ReviewScheduleBefore(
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
