package com.ankibackground.session

import androidx.room.withTransaction
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.ReviewEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.SettingsRepository
import com.ankibackground.data.Side
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

enum class Phase { IDLE, LOADING, QUESTION, ANSWER, PAUSED, FINISHED, ERROR }

data class SessionSnapshot(
    val phase: Phase = Phase.IDLE,
    val active: Boolean = false,
    val side: Side = Side.QUESTION,
    val paused: Boolean = false,
    val presentationId: String? = null,
    val cardId: Long? = null,
    val word: String = "",
    val forms: List<String> = emptyList(),
    val definitions: List<String> = emptyList(),
    val example: String = "",
    val translation: String = "",
    val reviewed: Int = 0,
    val good: Int = 0,
    val again: Int = 0,
    val sessionStartedAt: Long = 0L,
    val message: String? = null,
    val error: String? = null,
    val sourceLanguage: String = "de",
    val hard: Int = 0,
    val easy: Int = 0,
    val canUndo: Boolean = false,
    val ratingIntervals: Map<Rating, RatingInterval> = emptyMap(),
    val nextRepeatAt: Long? = null,
    val controlId: String? = null
) {
    val showsWord: Boolean get() = side == Side.ANSWER || sourceLanguage != "ja"
}

/**
 * The single owner of study-session logic. The mutex serializes commands from the UI,
 * foreground service and accessibility service.
 */
class SessionEngine internal constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val audio: SessionAudio,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val _state = MutableStateFlow(SessionSnapshot())
    val state: StateFlow<SessionSnapshot> = _state.asStateFlow()

    private val mutex = Mutex()
    private var player: AudioPlayer? = null
    private var acquireAudioFocus: () -> Boolean = { true }
    private var releaseAudioFocus: () -> Unit = {}
    private var currentCard: CardEntity? = null
    private var playbackOrder: PlaybackOrder? = null

    @Volatile
    private var cachedSettings = AppSettings()

    init {
        scope.launch {
            settings.settings.collectLatest { cachedSettings = it }
        }
    }

    fun attachPlayer(
        audioPlayer: AudioPlayer,
        acquireFocus: () -> Boolean = { true },
        releaseFocus: () -> Unit = {}
    ) {
        player = audioPlayer
        acquireAudioFocus = acquireFocus
        releaseAudioFocus = releaseFocus
    }

    fun detachPlayer() {
        player?.stop()
        releaseAudioFocus()
        player = null
        acquireAudioFocus = { true }
        releaseAudioFocus = {}
    }

    fun startSession() = command {
        val snapshot = _state.value
        if (snapshot.active) {
            if (snapshot.phase == Phase.PAUSED) resumeLocked()
            return@command
        }
        val row = db.sessionDao().get()
        if (row?.active == true && row.cardId != null) {
            val card = db.cardDao().byId(row.cardId)
            if (card == null) {
                markFinishedLocked(row, "The current card is no longer in the deck.")
                return@command
            }
            useCard(card)
            val pausedRow = row.copy(paused = true)
            db.sessionDao().put(pausedRow)
            _state.value = snapshotFor(
                pausedRow, card, "Session restored. Tap Resume to continue from the saved side."
            )
        } else {
            startNewSessionLocked()
        }
    }

    fun restoreResult() = command {
        val row = db.sessionDao().get()
        if (row != null && !row.active && row.finishedAt != null && row.undoPresentationId != null &&
            _state.value.phase != Phase.FINISHED
        ) {
            _state.value = snapshotFor(row, message = "Reviewed ${row.reviewedCount} presentations.")
        }
    }

    fun resumeSession() = command { resumeLocked() }

    fun replay() = command {
        val snapshot = _state.value
        if (snapshot.active && snapshot.phase != Phase.PAUSED) {
            playSide(snapshot.side)
        }
    }

    fun reveal(presentationId: String?) = command { revealLocked(presentationId) }

    fun grade(presentationId: String?, rating: Rating) =
        command { gradeLocked(presentationId, rating) }

    internal fun gradeFromControl(controlId: String?, rating: Rating) = command {
        val snapshot = _state.value
        if (CommandGate.acceptsControl(controlId, snapshot)) {
            gradeLocked(snapshot.presentationId, rating)
        }
    }

    fun pause(reason: String? = null) = command { pauseLocked(reason) }

    fun finishSession() = command { finishLocked() }

    fun dismissResult() = command {
        if (_state.value.phase == Phase.FINISHED) {
            db.sessionDao().get()?.takeUnless { it.active }?.let {
                db.sessionDao().put(it.copy(undoPresentationId = null, finishedAt = null))
            }
            currentCard = null
            _state.value = SessionSnapshot()
        }
    }

    internal fun resetAfterBackupRestore() = command {
        if (!_state.value.active) {
            currentCard = null
            playbackOrder = null
            _state.value = SessionSnapshot()
        }
    }

    internal fun onControl(action: SessionControl, controlId: String?) = command {
        val snapshot = _state.value
        if (!CommandGate.acceptsControl(controlId, snapshot)) return@command
        when (action) {
            SessionControl.REVEAL -> revealLocked(snapshot.presentationId)
            SessionControl.GOOD, SessionControl.AGAIN -> gradeLocked(snapshot.presentationId, checkNotNull(action.rating))
            SessionControl.PAUSE -> pauseLocked(null)
            SessionControl.RESUME -> resumeLocked()
            SessionControl.FINISH -> finishLocked()
            SessionControl.UNDO -> undoLocked()
        }
    }

    fun onAudioInterrupted() = command {
        if (_state.value.phase == Phase.FINISHED) player?.stop()
        pauseLocked("Audio focus was lost. Tap Resume to continue this side.")
    }

    fun onHeadphonesUnplugged() = command {
        pauseLocked("Headphones disconnected. Tap Resume to continue this side.")
    }

    fun acceptsHardwareKeys(): Boolean = hardwareKeyTarget() != null

    internal fun hardwareKeyTarget(): SessionSnapshot? {
        val snapshot = _state.value
        return snapshot.takeIf {
            cachedSettings.sideButtonsEnabled && it.active &&
                (it.phase == Phase.QUESTION || it.phase == Phase.ANSWER || it.phase == Phase.PAUSED)
        }
    }

    internal fun onHardwareKey(gesture: VolumeKeyGesture, expected: SessionSnapshot) = command {
        val settings = cachedSettings
        val snapshot = hardwareKeyTarget() ?: return@command
        // A gesture belongs to the exact card and phase on which the key went down.
        if (!CommandGate.acceptsControl(expected.controlId, snapshot)) return@command

        when (settings.volumeKeys[gesture].forPhase(snapshot.phase, settings.fourRatingsEnabled)) {
            VolumeKeyAction.REVEAL -> revealLocked(snapshot.presentationId)
            VolumeKeyAction.GOOD -> gradeLocked(snapshot.presentationId, Rating.GOOD)
            VolumeKeyAction.AGAIN -> gradeLocked(snapshot.presentationId, Rating.AGAIN)
            VolumeKeyAction.HARD -> gradeLocked(snapshot.presentationId, Rating.HARD)
            VolumeKeyAction.EASY -> gradeLocked(snapshot.presentationId, Rating.EASY)
            VolumeKeyAction.REPLAY -> playSide(snapshot.side)
            VolumeKeyAction.PAUSE -> pauseLocked(null)
            VolumeKeyAction.RESUME -> resumeLocked()
            VolumeKeyAction.ADVANCE, VolumeKeyAction.NONE -> Unit
        }
    }

    private fun command(block: suspend () -> Unit) {
        scope.launch { mutex.withLock { block() } }
    }

    private suspend fun startNewSessionLocked() {
        val now = nowMillis()
        val currentSettings = settings.current()
        var waitingForAudio = false
        val (card, row) = db.withTransaction {
            val cards = db.cardDao()
            val deck = db.importDao().getActiveDeck()
            val newCardLimit = deck?.dailyNewLimit ?: currentSettings.dailyNewLimit
            val signature = audio.currentSignature(currentSettings)
            val first = QueuePolicy.next(cards, now, newCardLimit, signature) {
                audio.isReady(it, signature)
            }
            val session = if (first == null) {
                waitingForAudio = QueuePolicy.hasEligibleCards(cards, now, newCardLimit)
                SessionStateEntity(finishedAt = now, sessionStartedAt = now, deckId = deck?.id ?: 0L)
            } else {
                SessionStateEntity(
                    active = true,
                    cardId = first.id,
                    presentationId = newId(),
                    presentationStartedAt = now,
                    sessionStartedAt = now,
                    deckId = first.deckId
                )
            }
            db.sessionDao().put(session)
            first to session
        }
        if (card == null) {
            currentCard = null
            _state.value = snapshotFor(
                row,
                message = if (waitingForAudio) {
                    "Study cards are waiting for offline audio. Check audio preparation in the library."
                } else {
                    "No cards are due right now."
                }
            )
            playFinishPhrase(manual = false)
        } else {
            useCard(card)
            _state.value = snapshotFor(row, card)
            playSide(Side.QUESTION)
        }
    }

    private suspend fun resumeLocked() {
        val snapshot = _state.value
        if (!snapshot.active || snapshot.phase != Phase.PAUSED) return
        val row = db.sessionDao().get() ?: return
        val card = row.cardId?.let { db.cardDao().byId(it) }
        if (card == null) {
            markFinishedLocked(row, "The current card is no longer available.")
            return
        }
        if (player == null || !acquireAudioFocus()) {
            _state.value = snapshot.copy(message = FOCUS_UNAVAILABLE)
            return
        }
        useCard(card)
        val resumed = row.copy(paused = false)
        db.sessionDao().put(resumed)
        _state.value = snapshotFor(resumed, card)
        playSide(snapshot.side)
    }

    private suspend fun revealLocked(presentationId: String?) {
        val snapshot = _state.value
        if (!CommandGate.acceptsReveal(presentationId, snapshot)) return
        val row = db.sessionDao().get()?.takeIf { it.presentationId == presentationId } ?: return
        player?.stop()
        val answered = row.copy(side = Side.ANSWER.name, paused = false)
        db.sessionDao().put(answered)
        _state.value = snapshotFor(answered, currentCard)
        playSide(Side.ANSWER)
    }

    private data class GradeResult(
        val row: SessionStateEntity,
        val nextCard: CardEntity?,
        val waitingForAudio: Boolean
    )

    private suspend fun gradeLocked(presentationId: String?, rating: Rating) {
        val snapshot = _state.value
        if (!CommandGate.acceptsGrade(presentationId, snapshot)) return
        val currentSettings = settings.current()
        if (rating !in sessionRatings(currentSettings.fourRatingsEnabled)) return
        val now = nowMillis()
        val today = StudyDay.key(now)
        val result = db.withTransaction {
            val row = db.sessionDao().get() ?: return@withTransaction null
            if (!row.active || row.presentationId != presentationId || row.side != Side.ANSWER.name || row.paused) {
                return@withTransaction null
            }
            val reviewedPresentation = row.presentationId ?: return@withTransaction null
            val cardId = row.cardId ?: return@withTransaction null
            val cards = db.cardDao()
            val card = cards.byId(cardId) ?: return@withTransaction null
            val decks = db.importDao()
            val activeDeck = decks.getActiveDeck()
            val cardDeck = if (activeDeck?.id == card.deckId) activeDeck else decks.deckById(card.deckId)
            val newCardLimit = activeDeck?.dailyNewLimit ?: currentSettings.dailyNewLimit
            val scheduled = scheduleGrade(card, rating, now, cardDeck)
            val review = ReviewEntity(
                presentationId = reviewedPresentation,
                cardId = card.id,
                cardSourceKey = card.sourceKey,
                presentedAt = row.presentationStartedAt,
                ratedAt = now,
                rating = rating.value,
                wasNew = card.isNew,
                studyDay = today,
                stateBefore = card.fsrsState,
                stateAfter = scheduled.state,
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
                state = scheduled.state,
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

            val signature = audio.currentSignature(currentSettings)
            val next = QueuePolicy.next(cards, now, newCardLimit, signature, justReviewedId = card.id) {
                audio.isReady(it, signature)
            }
            val nextRow = row.copy(
                active = next != null,
                cardId = next?.id,
                side = Side.QUESTION.name,
                presentationId = next?.let { newId() },
                presentationStartedAt = if (next != null) now else 0L,
                paused = false,
                finishedAt = now.takeIf { next == null },
                undoPresentationId = reviewedPresentation,
                reviewedCount = row.reviewedCount + 1,
                goodCount = row.goodCount + if (rating == Rating.GOOD) 1 else 0,
                againCount = row.againCount + if (rating == Rating.AGAIN) 1 else 0,
                hardCount = row.hardCount + if (rating == Rating.HARD) 1 else 0,
                easyCount = row.easyCount + if (rating == Rating.EASY) 1 else 0
            )
            db.sessionDao().put(nextRow)
            GradeResult(nextRow, next, next == null && QueuePolicy.hasEligibleCards(cards, now, newCardLimit))
        } ?: return

        player?.stop()
        val next = result.nextCard
        if (next != null) {
            useCard(next)
            _state.value = snapshotFor(result.row, next)
            playSide(Side.QUESTION)
        } else {
            currentCard = null
            _state.value = snapshotFor(
                result.row,
                message = if (result.waitingForAudio) {
                    "More study cards will be available when their offline audio is ready."
                } else {
                    "Session complete."
                }
            )
            playFinishPhrase(manual = false)
        }
    }

    private suspend fun undoLocked() {
        val snapshot = _state.value
        if (!snapshot.canUndo || player == null) return
        val (row, card) = db.withTransaction {
            val session = db.sessionDao().get() ?: return@withTransaction null
            val presentation = session.undoPresentationId ?: return@withTransaction null
            val review = db.reviewDao().byPresentation(presentation) ?: return@withTransaction null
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
            db.reviewDao().delete(presentation)
            val restored = session.copy(
                active = true,
                cardId = card.id,
                side = Side.ANSWER.name,
                presentationId = newId(),
                presentationStartedAt = review.presentedAt,
                paused = snapshot.paused,
                finishedAt = null,
                undoPresentationId = null,
                reviewedCount = session.reviewedCount - 1,
                goodCount = session.goodCount - if (review.rating == Rating.GOOD.value) 1 else 0,
                againCount = session.againCount - if (review.rating == Rating.AGAIN.value) 1 else 0,
                hardCount = session.hardCount - if (review.rating == Rating.HARD.value) 1 else 0,
                easyCount = session.easyCount - if (review.rating == Rating.EASY.value) 1 else 0
            )
            db.sessionDao().put(restored)
            restored to checkNotNull(cards.byId(card.id))
        } ?: return

        player?.stop()
        useCard(card)
        _state.value = snapshotFor(row, card, "Last grade undone.")
        if (!row.paused) playSide(Side.ANSWER)
    }

    private suspend fun pauseLocked(reason: String?) {
        val snapshot = _state.value
        if (!snapshot.active || (snapshot.phase != Phase.QUESTION && snapshot.phase != Phase.ANSWER)) return
        player?.stop()
        releaseAudioFocus()
        val row = db.sessionDao().get() ?: return
        val pausedRow = row.copy(paused = true)
        db.sessionDao().put(pausedRow)
        _state.value = snapshotFor(
            pausedRow, currentCard, reason ?: "Paused. Tap Resume to replay this side from the beginning."
        )
    }

    private suspend fun finishLocked() {
        if (!_state.value.active) return
        player?.stop()
        val row = db.sessionDao().get() ?: return
        markFinishedLocked(row, "Session ended.")
        playFinishPhrase(manual = true)
    }

    private suspend fun markFinishedLocked(row: SessionStateEntity, message: String) {
        val finished = row.copy(
            active = false,
            cardId = null,
            side = Side.QUESTION.name,
            presentationId = null,
            presentationStartedAt = 0L,
            paused = false,
            finishedAt = nowMillis()
        )
        db.sessionDao().put(finished)
        currentCard = null
        _state.value = snapshotFor(finished, message = message)
    }

    private suspend fun useCard(card: CardEntity) {
        if (currentCard?.deckId != card.deckId) {
            playbackOrder = PlaybackOrder.decode(db.importDao().deckById(card.deckId)?.playbackOrder)
        }
        currentCard = card
    }

    private suspend fun playSide(side: Side) {
        val card = currentCard ?: return
        val audioPlayer = player
        if (audioPlayer == null || !acquireAudioFocus()) {
            pauseLocked(FOCUS_UNAVAILABLE)
            return
        }
        val files = audio.filesForSide(card, side, cachedSettings.playExamples, playbackOrder)
        if (files.isEmpty()) {
            _state.value = _state.value.copy(
                message = if (side == Side.QUESTION) {
                    "No question audio is available for this card."
                } else {
                    "No answer audio is available for this card. Prepare audio in the library."
                }
            )
            return
        }
        val controlId = _state.value.controlId
        audioPlayer.play(
            files = files,
            onEnded = {},
            onError = { message ->
                command {
                    if (CommandGate.acceptsControl(controlId, _state.value)) {
                        _state.value = _state.value.copy(message = "Audio error: $message")
                    }
                }
            }
        )
    }

    private fun playFinishPhrase(manual: Boolean) {
        val audioPlayer = player
        val file = audio.finishFile(manual, cachedSettings.ttsRate)
        if (audioPlayer == null || file == null || !acquireAudioFocus()) {
            releaseAudioFocus()
            return
        }
        audioPlayer.play(listOf(file), onEnded = releaseAudioFocus, onError = { releaseAudioFocus() })
    }

    private suspend fun snapshotFor(
        row: SessionStateEntity,
        card: CardEntity? = null,
        message: String? = null
    ): SessionSnapshot {
        val side = if (row.side == Side.ANSWER.name) Side.ANSWER else Side.QUESTION
        val now = nowMillis()
        val intervals = if (row.active && side == Side.ANSWER && !row.paused && card != null) {
            val deck = db.importDao().deckById(card.deckId)
            // Calculate all four intervals so changing the enabled buttons can be applied immediately.
            sessionRatings(true).associateWith { rating -> scheduleGrade(card, rating, now, deck).intervalFrom(now) }
        } else {
            emptyMap()
        }
        return SessionSnapshot(
            phase = when {
                !row.active -> Phase.FINISHED
                row.paused -> Phase.PAUSED
                side == Side.ANSWER -> Phase.ANSWER
                else -> Phase.QUESTION
            },
            active = row.active,
            side = side,
            paused = row.paused,
            presentationId = row.presentationId,
            cardId = card?.id,
            word = card?.word.orEmpty(),
            forms = JsonCodec.list(card?.formsJson),
            definitions = JsonCodec.list(card?.definitionsJson),
            example = card?.example.orEmpty(),
            translation = card?.translation.orEmpty(),
            reviewed = row.reviewedCount,
            good = row.goodCount,
            again = row.againCount,
            sessionStartedAt = row.sessionStartedAt,
            message = message,
            sourceLanguage = card?.sourceLanguage ?: "de",
            hard = row.hardCount,
            easy = row.easyCount,
            canUndo = row.undoPresentationId != null,
            ratingIntervals = intervals,
            nextRepeatAt = if (row.active) null else db.cardDao().nextRepeat(row.deckId, now),
            controlId = newId()
        )
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private companion object {
        const val FOCUS_UNAVAILABLE = "Audio is busy. Tap Resume to try again."
    }
}
