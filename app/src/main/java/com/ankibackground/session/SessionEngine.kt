package com.ankibackground.session

import android.content.Context
import androidx.room.withTransaction
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.AudioPreparer
import com.ankibackground.audio.TtsManager
import com.ankibackground.audio.TtsState
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.ReviewEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.SettingsRepository
import com.ankibackground.data.Side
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
import java.io.File
import java.util.Locale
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
    val error: String? = null
)

/**
 * The single owner of study-session logic. Commands arrive from the UI, the foreground service
 * (notification) and the accessibility service. All state transitions are serialized by a mutex.
 */
class SessionEngine(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val store: AudioAssetStore,
    private val tts: TtsManager,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(SessionSnapshot())
    val state: StateFlow<SessionSnapshot> = _state.asStateFlow()

    private val mutex = Mutex()
    private var player: AudioPlayer? = null
    private var currentCard: CardEntity? = null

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
            currentCard = card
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

    fun acceptsHardwareKeys(): Boolean {
        val snapshot = _state.value
        return cachedSettings.sideButtonsEnabled &&
            snapshot.active &&
            (snapshot.phase == Phase.QUESTION ||
                snapshot.phase == Phase.ANSWER ||
                snapshot.phase == Phase.PAUSED)
    }

    /**
     * Returns true when the event was consumed. Outside an active session it returns false so the
     * system keeps normal volume-key behaviour.
     */
    fun onHardwareKey(volumeUp: Boolean): Boolean {
        if (!acceptsHardwareKeys()) return false
        scope.launch {
            mutex.withLock {
                val snapshot = _state.value
                if (!snapshot.active) return@withLock
                when (snapshot.phase) {
                    Phase.PAUSED -> if (volumeUp) resumeLocked()
                    Phase.QUESTION -> if (volumeUp) revealLocked(snapshot.presentationId)
                    Phase.ANSWER -> gradeLocked(
                        snapshot.presentationId,
                        if (volumeUp) Rating.GOOD else Rating.AGAIN
                    )
                    else -> Unit
                }
            }
        }
        return true
    }

    private fun command(block: suspend () -> Unit) {
        scope.launch { mutex.withLock { block() } }
    }

    private suspend fun startNewSessionLocked() {
        val now = System.currentTimeMillis()
        val today = StudyDay.key(now)
        val currentSettings = settings.current()
        val due = db.cardDao().dueCards(now)
        val introduced = db.cardDao().introducedOn(today)
        val newCards = db.cardDao().newCards()
        val queue = QueuePolicy.build(due, newCards, introduced, currentSettings.dailyNewLimit)
        val first = queue.firstOrNull()
        if (first == null) {
            val row = SessionStateEntity(
                active = false,
                finishedAt = now,
                sessionStartedAt = now
            )
            db.sessionDao().put(row)
            currentCard = null
            _state.value = SessionSnapshot(
                phase = Phase.FINISHED,
                active = false,
                sessionStartedAt = now,
                message = "No cards are due right now. Come back when the next review is scheduled."
            )
            playFinishPhrase(AudioPreparer.FINISH_PHRASE)
            onSessionFinished?.invoke()
            return
        }

        val presentationId = UUID.randomUUID().toString()
        val row = SessionStateEntity(
            active = true,
            cardId = first.id,
            side = Side.QUESTION.name,
            presentationId = presentationId,
            presentationStartedAt = now,
            paused = false,
            sessionStartedAt = now,
            deckId = first.deckId
        )
        db.withTransaction {
            db.sessionDao().put(row)
        }
        currentCard = first
        _state.value = snapshotFor(
            card = first,
            phase = Phase.QUESTION,
            side = Side.QUESTION,
            paused = false,
            presentationId = presentationId,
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
        currentCard = card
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
        val newCardLimit = settings.current().dailyNewLimit
        val row = db.sessionDao().get() ?: return
        if (row.presentationId != snapshot.presentationId || row.side != Side.ANSWER.name) return

        val scheduled = FsrsScheduler.schedule(card, rating, now)
        val wasNew = card.isNew
        val updatedCard = card.copy(
            fsrsState = scheduled.state,
            fsrsStep = scheduled.step,
            stability = scheduled.stability,
            difficulty = scheduled.difficulty,
            due = scheduled.due,
            lastReview = scheduled.lastReview,
            reps = scheduled.reps,
            lapses = scheduled.lapses,
            updatedAt = now
        )
        val review = ReviewEntity(
            presentationId = row.presentationId ?: return,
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

        var nextCard: CardEntity? = null
        var nextPresentationId: String? = null
        var nextRow: SessionStateEntity? = null
        var committed = false

        db.withTransaction {
            val inserted = db.reviewDao().insert(review)
            if (inserted == -1L) return@withTransaction
            committed = true
            db.cardDao().update(updatedCard)
            // A new card counts against the daily limit only once it has actually been graded.
            // Abandoning an ungraded presentation must not hide the card until tomorrow.
            if (wasNew) db.cardDao().markIntroduced(card.id, today)

            val reviewed = row.reviewedCount + 1
            val good = row.goodCount + if (rating == Rating.GOOD) 1 else 0
            val again = row.againCount + if (rating == Rating.AGAIN) 1 else 0
            val next = pickNextLocked(now, today, newCardLimit, excludeId = card.id)
            if (next == null) {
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
            currentCard = nextCard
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
                message = "Session complete."
            )
            playFinishPhrase(AudioPreparer.FINISH_PHRASE)
            onSessionFinished?.invoke()
        }
    }

    private suspend fun pickNextLocked(
        now: Long,
        today: String,
        dailyNewLimit: Int,
        excludeId: Long
    ): CardEntity? {
        val due = db.cardDao().dueCards(now).firstOrNull { it.id != excludeId }
        if (due != null) return due
        val introduced = db.cardDao().introducedOn(today)
        val allowed = (dailyNewLimit - introduced).coerceAtLeast(0)
        if (allowed <= 0) return null
        return db.cardDao().newCards().firstOrNull { it.id != excludeId }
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
        playFinishPhrase(
            if (manual) AudioPreparer.ENDED_PHRASE else AudioPreparer.FINISH_PHRASE
        )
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

    private fun playSide(side: Side) {
        val card = currentCard ?: return
        val audioPlayer = player
        if (audioPlayer == null) {
            _state.value = _state.value.copy(
                message = "Audio is not ready yet. Wait a moment or reopen the session."
            )
            return
        }
        val files: List<File> = if (side == Side.QUESTION) {
            listOfNotNull(
                store.absolute(card.wordAudioPath) ?: store.absolute(card.wordTtsPath)
            )
        } else {
            val answers = JsonCodec.list(card.answerAudioPathsJson)
                .mapNotNull { store.absolute(it) }
                .toMutableList()
            if (cachedSettings.playExamples) {
                (store.absolute(card.exampleAudioPath) ?: store.absolute(card.exampleTtsPath))
                    ?.let { answers += it }
            }
            answers
        }
        if (files.isEmpty()) {
            _state.value = _state.value.copy(
                message = if (side == Side.QUESTION) {
                    "No German question audio is available for this card."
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

    private fun playFinishPhrase(phrase: String) {
        val ready = tts.state.value as? TtsState.Ready ?: return
        val audioPlayer = player ?: return
        val file = tts.cachedFile(
            store,
            phrase,
            Locale.US,
            ready.englishVoice.name,
            cachedSettings.ttsRate
        )
        if (file.isFile && file.length() > 0L) {
            audioPlayer.play(listOf(file), onEnded = { }, onError = { })
        }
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
        message = message
    )
}
