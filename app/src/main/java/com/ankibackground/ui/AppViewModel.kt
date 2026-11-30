package com.ankibackground.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ankibackground.App
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.TtsState
import com.ankibackground.data.AppSettings
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.session.SessionService
import com.ankibackground.session.SessionSnapshot
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class LibraryUi(
    val deck: DeckEntity? = null,
    val total: Int = 0,
    val due: Int = 0,
    val newCards: Int = 0,
    val introducedToday: Int = 0,
    val prepared: Int = 0,
    val dailyNewLimit: Int = 20,
    val newAvailable: Int = 0,
    val audioReady: Boolean = false,
    val sessionActive: Boolean = false,
    val sessionPaused: Boolean = false,
    val importState: ImportStateEntity? = null,
    val prep: PrepProgress = PrepProgress(),
    val tts: TtsState = TtsState.Initializing
) {
    val hasDeck: Boolean get() = deck != null && total > 0
    val remaining: Int get() = due + newAvailable
}

private data class Counts(
    val total: Int,
    val due: Int,
    val newCards: Int,
    val introducedToday: Int,
    val prepared: Int
)

private data class LibraryBase(
    val deck: DeckEntity?,
    val counts: Counts,
    val settings: AppSettings
)

private data class LibraryExtra(
    val session: SessionStateEntity?,
    val importState: ImportStateEntity?,
    val prep: PrepProgress,
    val tts: TtsState
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val graph = (application as App).graph
    private val context: Context = application.applicationContext

    private val nowFlow = MutableStateFlow(System.currentTimeMillis())
    private val todayFlow = nowFlow.map { StudyDay.key(it) }.distinctUntilChanged()
    private val dueFlow = nowFlow.flatMapLatest { graph.cardDao().observeDueCount(it) }
    private val introducedFlow = todayFlow.flatMapLatest { graph.cardDao().observeIntroducedOn(it) }
    private val preparedFlow = combine(graph.tts.state, graph.settings.settings) { tts, settings ->
        if (tts is TtsState.Ready) graph.tts.audioSignature(settings.ttsRate) else null
    }.distinctUntilChanged().flatMapLatest { signature ->
        if (signature == null) flowOf(0) else graph.cardDao().observePreparedCount(signature)
    }
    private val countsFlow = combine(
        graph.cardDao().observeCount(),
        dueFlow,
        graph.cardDao().observeNewCount(),
        introducedFlow,
        preparedFlow
    ) { total, due, newCards, introduced, prepared ->
        Counts(total, due, newCards, introduced, prepared)
    }
    private val baseFlow = combine(
        graph.importDao().observeDeck(),
        countsFlow,
        graph.settings.settings
    ) { deck, counts, settings -> LibraryBase(deck, counts, settings) }
    private val extraFlow = combine(
        graph.sessionDao().observe(),
        graph.importDao().observe(),
        graph.preparer.state,
        graph.tts.state
    ) { session, importState, prep, tts -> LibraryExtra(session, importState, prep, tts) }

    val library: StateFlow<LibraryUi> = combine(baseFlow, extraFlow) { base, extra ->
        val allowedNew = QueuePolicy.remainingNew(base.settings.dailyNewLimit, base.counts.introducedToday)
        LibraryUi(
            deck = base.deck,
            total = base.counts.total,
            due = base.counts.due,
            newCards = base.counts.newCards,
            introducedToday = base.counts.introducedToday,
            prepared = base.counts.prepared,
            dailyNewLimit = base.settings.dailyNewLimit,
            newAvailable = minOf(base.counts.newCards, allowedNew),
            audioReady = base.counts.total > 0 && base.counts.prepared >= base.counts.total,
            sessionActive = extra.session?.active == true,
            sessionPaused = extra.session?.paused == true,
            importState = extra.importState,
            prep = extra.prep,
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
    val prepProgress = graph.preparer.state
    val ttsState: StateFlow<TtsState> = graph.tts.state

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
        val name = queryDisplayName(uri)
        graph.importer.start(uri, name)
    }

    fun prepareAudio() {
        graph.preparer.start()
    }

    fun startSession() {
        SessionService.start(context)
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

    fun setDailyNewLimit(value: Int) = viewModelScope.launch {
        graph.settings.setDailyNewLimit(value)
    }

    fun setPlayExamples(value: Boolean) = viewModelScope.launch {
        graph.settings.setPlayExamples(value)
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

    fun setVolumePercent(value: Int) = viewModelScope.launch {
        graph.settings.setVolumePercent(value)
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = (max * (value.coerceIn(0, 100) / 100f)).toInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0) }
    }

    fun refreshTts() = viewModelScope.launch {
        graph.tts.ensureReady()
        graph.tts.refreshVoiceSelection()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    } else null
                }
        }.getOrNull()
    }
}
