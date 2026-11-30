package com.ankibackground.session

import androidx.room.withTransaction
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DEFAULT_DESIRED_RETENTION_PERCENT
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.ReviewEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.SettingsRepository
import com.ankibackground.data.Side
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import com.ankibackground.srs.FsrsScheduler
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
    val sourceLanguage: String = "de"
) {
    val showsWord: Boolean get() = side == Side.ANSWER || sourceLanguage != "ja"
}

/**
 * The single owner of study-session logic. Commands arrive from the UI, the foreground service
 * (notification) and the accessibility service. All state transitions are serialized by a mutex.
 */
class SessionEngine internal constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val audio: SessionAudio,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(SessionSnapshot())
    val state: StateFlow<SessionSnapshot> = _state.asStateFlow()

    private val mutex = Mutex()
    private var player: AudioPlayer? = null
    private var currentCard: CardEntity? = null
    private var playbackOrder: PlaybackOrder? = null

    @Volatile
    private var cachedSettings = AppSettings()

    var onSessionFinished: (() -> Unit)? = null

    init {
        scope.launch {
            settings.settings.collectLatest { cachedSettings = it }
        }
    }

    fun attachPlayer(audioPlayer: AudioPlayer) {
        player = audioPlayer
    }

    fun detachPlayer() {
        player?.stop()
        player = null
    }

    fun startSession() = command {
        val snapshot = _state.value
        if (snapshot.active && snapshot.phase == Phase.PAUSED) {
            resumeLocked()
            return@command
        }
        if (snapshot.active && snapshot.phase != Phase.IDLE && snapshot.phase != Phase.FINISHED) {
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
            val side = if (row.side == Side.ANSWER.name) Side.ANSWER else Side.QUESTION
            val pausedRow = row.copy(paused = true)
            db.sessionDao().put(pausedRow)
            _state.value = snapshotFor(
                card = card,
                phase = Phase.PAUSED,
                side = side,
                paused = true,
                presentationId = row.presentationId,
                row = pausedRow,
                message = "Session restored. Tap Resume to continue from the saved side."
            )
            return@command
        }
        startNewSessionLocked()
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

    fun pause(reason: String? = null) = command { pauseLocked(reason) }

    fun finishSession() = command { finishLocked(manual = true) }

    fun dismissResult() = command {
        if (_state.value.phase == Phase.FINISHED) {
            currentCard = null
            _state.value = SessionSnapshot()
        }
    }

    fun onAudioInterrupted() = command {
        pauseLocked("Audio focus was lost. Tap Resume to continue this side.")
    }

    fun onHeadphonesUnplugged() = command {
        pauseLocked("Headphones disconnected. Tap Resume to continue this side.")
    }

    fun acceptsHardwareKeys(): Boolean = hardwareKeyTarget() != null

    internal fun hardwareKeyTarget(): SessionSnapshot? = hardwareKeyTarget(cachedSettings)

    private fun hardwareKeyTarget(settings: AppSettings): SessionSnapshot? {
        val snapshot = _state.value
        return snapshot.takeIf {
            settings.sideButtonsEnabled && it.active &&
                (it.phase == Phase.QUESTION || it.phase == Phase.ANSWER || it.phase == Phase.PAUSED)
        }
    }

    internal fun onHardwareKey(gesture: VolumeKeyGesture, expected: SessionSnapshot) = command {
        val settings = cachedSettings
        val snapshot = hardwareKeyTarget(settings) ?: return@command
        // A gesture belongs to the card and side that were open when the key went down.
        if (snapshot.presentationId != expected.presentationId ||
            snapshot.phase != expected.phase || snapshot.side != expected.side
        ) return@command

        when (settings.volumeKeys[gesture].forPhase(snapshot.phase)) {
            VolumeKeyAction.REVEAL -> revealLocked(snapshot.presentationId)
            VolumeKeyAction.GOOD -> gradeLocked(snapshot.presentationId, Rating.GOOD)
            VolumeKeyAction.AGAIN -> gradeLocked(snapshot.presentationId, Rating.AGAIN)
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
        val now = System.currentTimeMillis()
        val today = StudyDay.key(now)
        val currentSettings = settings.current()
        var waitingForAudio = false
        val (first, row) = db.withTransaction {
            val cards = db.cardDao()
            val newCardLimit = db.importDao().getActiveDeck()?.dailyNewLimit ?: currentSettings.dailyNewLimit
            val signature = audio.currentSignature(currentSettings)
            val card = QueuePolicy.next(cards, now, today, newCardLimit, signature)
            val session = if (card == null) {
                waitingForAudio = QueuePolicy.hasEligibleCards(cards, now, today, newCardLimit)
                SessionStateEntity(finishedAt = now, sessionStartedAt = now)
            } else {
                SessionStateEntity(
                    active = true,
                    cardId = card.id,
                    presentationId = UUID.randomUUID().toString(),
                    presentationStartedAt = now,
                    sessionStartedAt = now,
                    deckId = card.deckId
                )
            }
            db.sessionDao().put(session)
            card to session
        }
        if (first == null) {
            currentCard = null
            _state.value = SessionSnapshot(
                phase = Phase.FINISHED,
                active = false,
                sessionStartedAt = now,
                message = if (waitingForAudio) {
                    "Study cards are waiting for offline audio. Check audio preparation in the library."
                } else {
                    "No cards are due right now. Come back when the next review is scheduled."
                }
            )
            playFinishPhrase(manual = false)
            onSessionFinished?.invoke()
            return
        }

        useCard(first)
        _state.value = snapshotFor(
            card = first,
            phase = Phase.QUESTION,
            side = Side.QUESTION,
            paused = false,
            presentationId = row.presentationId,
            row = row
        )
        playSide(Side.QUESTION)
    }

    private suspend fun resumeLocked() {
        val snapshot = _state.value
        if (!snapshot.active || snapshot.phase != Phase.PAUSED) return
        val card = currentCard ?: snapshot.cardId?.let { db.cardDao().byId(it) }
        if (card == null) {
            _state.value = snapshot.copy(
                phase = Phase.FINISHED,
                active = false,
                message = "The current card is no longer available."
            )
            return
        }
        useCard(card)
        val row = db.sessionDao().get()?.copy(paused = false)
        if (row != null) db.sessionDao().put(row)
        val phase = if (snapshot.side == Side.ANSWER) Phase.ANSWER else Phase.QUESTION
        _state.value = snapshot.copy(
            phase = phase,
            paused = false,
            presentationId = row?.presentationId ?: snapshot.presentationId,
            message = null
        )
        playSide(snapshot.side)
    }

    private suspend fun revealLocked(presentationId: String?) {
        val snapshot = _state.value
        if (!CommandGate.acceptsReveal(presentationId, snapshot)) return
        player?.stop()
        val row = db.sessionDao().get()
        if (row != null && row.presentationId == snapshot.presentationId) {
            db.sessionDao().put(row.copy(side = Side.ANSWER.name, paused = false))
        }
        _state.value = snapshot.copy(
            phase = Phase.ANSWER,
            side = Side.ANSWER,
            paused = false,
            message = null
        )
        playSide(Side.ANSWER)
    }

    private suspend fun gradeLocked(presentationId: String?, rating: Rating) {
        val snapshot = _state.value
        if (!CommandGate.acceptsGrade(presentationId, snapshot)) return
        val card = currentCard ?: snapshot.cardId?.let { db.cardDao().byId(it) } ?: return
        val now = System.currentTimeMillis()
        val today = StudyDay.key(now)
        val currentSettings = settings.current()
        val row = db.sessionDao().get() ?: return
        if (row.presentationId != snapshot.presentationId || row.side != Side.ANSWER.name) return
        val reviewedPresentation = row.presentationId ?: return

        val wasNew = card.isNew

        var nextCard: CardEntity? = null
        var nextPresentationId: String? = null
        var nextRow: SessionStateEntity? = null
        var committed = false
        var waitingForAudio = false

        db.withTransaction {
            val decks = db.importDao()
            val activeDeck = decks.getActiveDeck()
            val cardDeck = if (activeDeck?.id == card.deckId) activeDeck else decks.deckById(card.deckId)
            val newCardLimit = activeDeck?.dailyNewLimit ?: currentSettings.dailyNewLimit
            val scheduled = FsrsScheduler.schedule(
                card = card,
                rating = rating,
                nowMillis = now,
                desiredRetentionPercent = cardDeck?.desiredRetentionPercent ?: DEFAULT_DESIRED_RETENTION_PERCENT,
                fsrsWeights = cardDeck?.fsrsWeights
            )
            val review = ReviewEntity(
                presentationId = reviewedPresentation,
                cardId = card.id,
                cardSourceKey = card.sourceKey,
                presentedAt = row.presentationStartedAt,
                ratedAt = now,
                rating = if (rating == Rating.GOOD) 3 else 1,
                wasNew = wasNew,
                studyDay = today,
                stateBefore = card.fsrsState,
                stateAfter = scheduled.state,
                stabilityBefore = card.stability,
                stabilityAfter = scheduled.stability,
                difficultyBefore = card.difficulty,
                difficultyAfter = scheduled.difficulty,
                dueBefore = card.due,
                dueAfter = scheduled.due
            )
            val inserted = db.reviewDao().insert(review)
            if (inserted == -1L) return@withTransaction
            committed = true
            val cards = db.cardDao()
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
            // A new card counts against the daily limit only once it has actually been graded.
            // Abandoning an ungraded presentation must not hide the card until tomorrow.
            if (wasNew) cards.markIntroduced(card.id, today)

            val reviewed = row.reviewedCount + 1
            val good = row.goodCount + if (rating == Rating.GOOD) 1 else 0
            val again = row.againCount + if (rating == Rating.AGAIN) 1 else 0
            val signature = audio.currentSignature(currentSettings)
            val next = QueuePolicy.next(cards, now, today, newCardLimit, signature, excludeId = card.id)
            if (next == null) {
                waitingForAudio = QueuePolicy.hasEligibleCards(
                    cards, now, today, newCardLimit, excludeId = card.id
                )
                nextRow = row.copy(
                    active = false,
                    cardId = null,
                    side = Side.QUESTION.name,
                    presentationId = null,
                    presentationStartedAt = 0L,
                    paused = false,
                    finishedAt = now,
                    reviewedCount = reviewed,
                    goodCount = good,
                    againCount = again
                )
                db.sessionDao().put(nextRow!!)
            } else {
                val newPresentation = UUID.randomUUID().toString()
                nextCard = next
                nextPresentationId = newPresentation
                nextRow = row.copy(
                    cardId = next.id,
                    side = Side.QUESTION.name,
                    presentationId = newPresentation,
                    presentationStartedAt = now,
                    paused = false,
                    reviewedCount = reviewed,
                    goodCount = good,
                    againCount = again
                )
                db.sessionDao().put(nextRow!!)
            }
        }

        if (!committed) return

        player?.stop()
        if (nextCard != null && nextRow != null) {
            useCard(nextCard!!)
            _state.value = snapshotFor(
                card = nextCard!!,
                phase = Phase.QUESTION,
                side = Side.QUESTION,
                paused = false,
                presentationId = nextPresentationId,
                row = nextRow
            )
            playSide(Side.QUESTION)
        } else if (nextRow != null) {
            currentCard = null
            _state.value = snapshotFor(
                card = null,
                phase = Phase.FINISHED,
                side = Side.QUESTION,
                paused = false,
                presentationId = null,
                row = nextRow,
                message = if (waitingForAudio) {
                    "More study cards will be available when their offline audio is ready."
                } else {
                    "Session complete."
                }
            )
            playFinishPhrase(manual = false)
            onSessionFinished?.invoke()
        }
    }

    private suspend fun pauseLocked(reason: String?) {
        val snapshot = _state.value
        if (!snapshot.active) return
        if (snapshot.phase != Phase.QUESTION && snapshot.phase != Phase.ANSWER) return
        player?.stop()
        val row = db.sessionDao().get()
        if (row != null) db.sessionDao().put(row.copy(paused = true))
        _state.value = snapshot.copy(
            phase = Phase.PAUSED,
            paused = true,
            message = reason ?: "Paused. Tap Resume to replay this side from the beginning."
        )
    }

    private suspend fun finishLocked(manual: Boolean) {
        val snapshot = _state.value
        if (!snapshot.active) return
        player?.stop()
        val row = db.sessionDao().get() ?: SessionStateEntity()
        markFinishedLocked(
            row,
            if (manual) "Session ended." else "Session complete."
        )
        playFinishPhrase(manual)
        onSessionFinished?.invoke()
    }

    private suspend fun markFinishedLocked(row: SessionStateEntity, message: String) {
        val now = System.currentTimeMillis()
        val finished = row.copy(
            active = false,
            cardId = null,
            side = Side.QUESTION.name,
            presentationId = null,
            presentationStartedAt = 0L,
            paused = false,
            finishedAt = now
        )
        db.sessionDao().put(finished)
        currentCard = null
        _state.value = snapshotFor(
            card = null,
            phase = Phase.FINISHED,
            side = Side.QUESTION,
            paused = false,
            presentationId = null,
            row = finished,
            message = message
        )
    }

    private suspend fun useCard(card: CardEntity) {
        if (currentCard?.deckId != card.deckId) {
            playbackOrder = PlaybackOrder.decode(db.importDao().deckById(card.deckId)?.playbackOrder)
        }
        currentCard = card
    }

    private fun playSide(side: Side) {
        val card = currentCard ?: return
        val audioPlayer = player
        if (audioPlayer == null) {
            _state.value = _state.value.copy(
                message = "Audio is not ready yet. Wait a moment or reopen the session."
            )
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
        audioPlayer.play(
            files = files,
            onEnded = { },
            onError = { message ->
                scope.launch {
                    mutex.withLock {
                        _state.value = _state.value.copy(message = "Audio error: $message")
                    }
                }
            }
        )
    }

    private fun playFinishPhrase(manual: Boolean) {
        val audioPlayer = player ?: return
        val file = audio.finishFile(manual, cachedSettings.ttsRate) ?: return
        audioPlayer.play(listOf(file), onEnded = { }, onError = { })
    }

    private fun snapshotFor(
        card: CardEntity?,
        phase: Phase,
        side: Side,
        paused: Boolean,
        presentationId: String?,
        row: SessionStateEntity?,
        message: String? = null
    ): SessionSnapshot = SessionSnapshot(
        phase = phase,
        active = row?.active == true,
        side = side,
        paused = paused,
        presentationId = presentationId,
        cardId = card?.id,
        word = card?.word.orEmpty(),
        forms = JsonCodec.list(card?.formsJson),
        definitions = JsonCodec.list(card?.definitionsJson),
        example = card?.example.orEmpty(),
        translation = card?.translation.orEmpty(),
        reviewed = row?.reviewedCount ?: 0,
        good = row?.goodCount ?: 0,
        again = row?.againCount ?: 0,
        sessionStartedAt = row?.sessionStartedAt ?: 0L,
        message = message,
        sourceLanguage = card?.sourceLanguage ?: "de"
    )
}
