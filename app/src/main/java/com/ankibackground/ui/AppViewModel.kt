package com.ankibackground.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.ankibackground.App
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.audio.TtsState
import com.ankibackground.data.AppSettings
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.StudyCounts
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import com.ankibackground.session.SessionService
import com.ankibackground.session.SessionSnapshot
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.FsrsWeights
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class VoiceCheckStatus { Idle, Checking, Finished }

data class LibraryUi(
    val deck: DeckEntity? = null,
    val total: Int = 0,
    val due: Int = 0,
    val prepared: Int = 0,
    val newAvailable: Int = 0,
    val preparedDue: Int = 0,
    val preparedNewAvailable: Int = 0,
    val audioReady: Boolean = false,
    val sessionActive: Boolean = false,
    val sessionPaused: Boolean = false,
    val importState: ImportStateEntity? = null,
    val importing: Boolean = false,
    val tts: TtsState = TtsState.Initializing
) {
    val hasDeck: Boolean get() = deck != null && total > 0
    val remaining: Int get() = due + newAvailable
    val readyToStudy: Int get() = preparedDue + preparedNewAvailable
}

private data class LibraryBase(
    val deck: DeckEntity?,
    val counts: StudyCounts,
    val audioSignature: String?,
    val settings: AppSettings
)

private data class LibraryExtra(
    val session: SessionStateEntity?,
    val importState: ImportStateEntity?,
    val importing: Boolean,
    val tts: TtsState
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = (application as App).graph
    private val context: Context = application.applicationContext

    private val nowFlow = MutableStateFlow(System.currentTimeMillis())
    private val signatureFlow = combine(graph.tts.state, graph.settings.settings) { tts, settings ->
        graph.tts.studyAudioSignature(tts, settings)
    }.distinctUntilChanged()
    private val countsFlow = combine(nowFlow, signatureFlow, graph.importDao().observeDeck()) { now, signature, deck ->
        Triple(now, signature, deck)
    }.flatMapLatest { (now, signature, deck) ->
        graph.cardDao().observeStudyCounts(now, StudyDay.key(now), signature, deck?.id)
            .map { Triple(deck, it, signature) }
    }
    private val baseFlow = combine(
        countsFlow,
        graph.settings.settings
    ) { (deck, counts, signature), settings -> LibraryBase(deck, counts, signature, settings) }
    private val extraFlow = combine(
        graph.sessionDao().observe(),
        graph.importDao().observe(),
        graph.importer.state.map { it.running }.distinctUntilChanged(),
        graph.tts.state
    ) { session, importState, importing, tts -> LibraryExtra(session, importState, importing, tts) }

    val library: StateFlow<LibraryUi> = combine(baseFlow, extraFlow) { base, extra ->
        val dailyNewLimit = base.deck?.dailyNewLimit ?: base.settings.dailyNewLimit
        val allowedNew = QueuePolicy.remainingNew(dailyNewLimit, base.counts.introducedToday)
        val signature = graph.tts.studyAudioSignature(extra.tts, base.settings)
        val currentAudioCounts = base.counts.takeIf { signature == base.audioSignature }
        val prepared = currentAudioCounts?.prepared ?: 0
        LibraryUi(
            deck = base.deck,
            total = base.counts.total,
            due = base.counts.due,
            prepared = prepared,
            newAvailable = minOf(base.counts.newCards, allowedNew),
            preparedDue = currentAudioCounts?.preparedDue ?: 0,
            preparedNewAvailable = minOf(currentAudioCounts?.preparedNew ?: 0, allowedNew),
            audioReady = base.counts.total > 0 && prepared == base.counts.total,
            sessionActive = extra.session?.active == true,
            sessionPaused = extra.session?.paused == true,
            importState = extra.importState,
            importing = extra.importing,
            tts = extra.tts
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUi())

    val session: StateFlow<SessionSnapshot> = graph.engine.state
    val settings: StateFlow<AppSettings> = graph.settings.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AppSettings()
    )
    val importProgress = graph.importer.state
    val decks = graph.importDao().observeDecks()
    val prepProgress = graph.preparer.state
    val ttsState: StateFlow<TtsState> = graph.tts.state
    private val _voiceCheckStatus = MutableStateFlow(VoiceCheckStatus.Idle)
    val voiceCheckStatus = _voiceCheckStatus.asStateFlow()

    init {
        viewModelScope.launch {
            while (isActive) {
                delay(30_000)
                nowFlow.value = System.currentTimeMillis()
            }
        }
        viewModelScope.launch {
            graph.tts.ensureReady()
        }
    }

    fun importDeck(uri: Uri) {
        if (library.value.sessionActive || prepProgress.value.status.working || importProgress.value.running) return
        graph.preparer.resetProgress()
        graph.importer.start(uri)
    }

    fun selectDeck(deckId: Long) = viewModelScope.launch {
        if (library.value.sessionActive || importProgress.value.running || prepProgress.value.status.working) {
            return@launch
        }
        graph.db.withTransaction {
            if (graph.sessionDao().get()?.active != true) {
                graph.importDao().selectDeck(deckId, System.currentTimeMillis())
            }
        }
        graph.preparer.resetProgress()
    }

    fun prepareAudio() {
        if (!importProgress.value.running) graph.preparer.start()
    }

    fun pauseAudioPreparation() {
        graph.preparer.pause()
    }

    fun startSession() {
        if (!importProgress.value.running) SessionService.start(context)
    }

    fun reveal() = graph.engine.reveal(session.value.presentationId)
    fun gradeGood() = graph.engine.grade(session.value.presentationId, Rating.GOOD)
    fun gradeAgain() = graph.engine.grade(session.value.presentationId, Rating.AGAIN)
    fun resume() = graph.engine.resumeSession()
    fun pause() = graph.engine.pause()
    fun replay() = graph.engine.replay()
    fun finish() = graph.engine.finishSession()

    fun dismissResult() {
        SessionService.send(context, SessionService.ACTION_DISMISS)
    }

    fun setStudySettings(deckId: Long, dailyNewLimit: Int?, desiredRetentionPercent: Int) = viewModelScope.launch {
        graph.importDao().setStudySettings(
            deckId = deckId,
            dailyNewLimit = dailyNewLimit?.coerceIn(0, MAX_DAILY_NEW_LIMIT),
            desiredRetentionPercent = desiredRetentionPercent.coerceIn(
                FsrsScheduler.MIN_DESIRED_RETENTION_PERCENT, FsrsScheduler.MAX_DESIRED_RETENTION_PERCENT
            )
        )
    }

    fun setFsrsWeights(deckId: Long, weights: String?) = viewModelScope.launch {
        val validated = if (weights == null) null else {
            val parsed = FsrsWeights.parse(weights).getOrNull() ?: return@launch
            parsed.joinToString(", ")
        }
        graph.importDao().setFsrsWeights(deckId, validated)
    }

    fun setPlayExamples(value: Boolean) = viewModelScope.launch {
        graph.settings.setPlayExamples(value)
    }

    internal fun observeDeckSourceLanguage(deckId: Long) =
        graph.cardDao().observeSourceLanguageForDeck(deckId).distinctUntilChanged()

    internal fun setPlaybackOrder(deckId: Long, order: PlaybackOrder?) = viewModelScope.launch {
        if (importProgress.value.running) return@launch
        graph.db.withTransaction {
            if (graph.sessionDao().get()?.active != true) {
                graph.importDao().setPlaybackOrder(deckId, order?.encode())
            }
        }
    }

    fun setTtsVoice(value: String) = viewModelScope.launch {
        graph.settings.setTtsVoice(value)
        graph.tts.refreshVoiceSelection()
    }

    fun setTtsRate(value: Float) = viewModelScope.launch {
        graph.settings.setTtsRate(value)
    }

    fun setSideButtonsEnabled(value: Boolean) = viewModelScope.launch {
        graph.settings.setSideButtonsEnabled(value)
    }

    fun setVolumeKeyAction(gesture: VolumeKeyGesture, action: VolumeKeyAction) = viewModelScope.launch {
        graph.settings.setVolumeKeyAction(gesture, action)
    }

    fun setVolumePercent(value: Int) = viewModelScope.launch {
        graph.settings.setVolumePercent(value)
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = (max * (value.coerceIn(0, 100) / 100f)).toInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0) }
    }

    fun refreshTts() = viewModelScope.launch {
        if (_voiceCheckStatus.value == VoiceCheckStatus.Checking) return@launch
        _voiceCheckStatus.value = VoiceCheckStatus.Checking
        var outcome = VoiceCheckStatus.Idle
        try {
            graph.tts.checkVoices()
            outcome = VoiceCheckStatus.Finished
        } finally {
            _voiceCheckStatus.value = outcome
        }
    }

}
