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
import com.ankibackground.audio.isCardAudioReady
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.LibraryClockBoundary
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.data.QueueOrder
import com.ankibackground.data.SessionStateEntity
import com.ankibackground.data.StudyCounts
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import com.ankibackground.session.SessionControl
import com.ankibackground.session.SessionService
import com.ankibackground.session.SessionSnapshot
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.FsrsWeights
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BackupStatus(val busy: Boolean = false, val message: String? = null)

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
    val tts: TtsState = TtsState.Initializing,
    val sessionResultAvailable: Boolean = false,
    val nextRepeatAt: Long? = null,
    val opening: Boolean = false,
    val checkingAudio: Boolean = false
) {
    val hasDeck: Boolean get() = deck != null && total > 0
    val remaining: Int get() = due + newAvailable
    val readyToStudy: Int get() = preparedDue + preparedNewAvailable
}

private data class LibraryCounts(
    val deckId: Long,
    val learnAheadMinutes: Int,
    val counts: StudyCounts,
    val audioSignature: String?,
    val nextRepeatAt: Long?
)

private data class LibraryRefreshKey(
    val zone: ZoneId,
    val studyDay: LocalDate,
    val boundary: LibraryClockBoundary,
    val audioDirectoryTimes: List<Long>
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

    val decks = graph.importDao().observeDecks()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    private val activeDeck = decks.map { it.firstOrNull() }.distinctUntilChanged()
    private val signatureFlow = combine(graph.tts.state, graph.settings.settings) { tts, settings ->
        graph.tts.studyAudioSignature(tts, settings)
    }.distinctUntilChanged()
    private val countsFlow = activeDeck.map { deck ->
        deck?.let { it.id to it.learnAheadMinutes }
    }.distinctUntilChanged().flatMapLatest { selection ->
        if (selection == null) return@flatMapLatest flowOf(null)
        val (deckId, ahead) = selection
        val cards = graph.cardDao()
        val clock = flow {
            while (currentCoroutineContext().isActive) {
                val now = System.currentTimeMillis()
                val zone = ZoneId.systemDefault()
                val boundary = cards.libraryClockBoundary(deckId, now, now + ahead.coerceIn(0, 1440) * 60_000L)
                val key = LibraryRefreshKey(zone, StudyDay.date(now, zone), boundary, graph.store.directoryModificationTimes())
                emit(now to key)
                delay(30_000)
            }
        }.flowOn(Dispatchers.IO)
        // Room already signals content changes. Only restart the file scan on a clock tick
        // when scheduling eligibility or the contents of the audio directories have changed.
        clock.distinctUntilChangedBy { it.second }.flatMapLatest { (now, _) ->
            combine(
                QueuePolicy.observeValidatedStudyCounts(cards, now, signatureFlow, deckId, ahead) {
                    graph.store.isCardAudioReady(it, CACHED_AUDIO_SIGNATURE)
                },
                cards.observeNextRepeat(deckId, now)
            ) { (signature, counts), nextRepeatAt -> LibraryCounts(deckId, ahead, counts, signature, nextRepeatAt) }
        }
    }.onStart { emit(null) }
    private val extraFlow = combine(
        graph.sessionDao().observe(),
        graph.importDao().observe(),
        graph.importer.state.map { it.running }.distinctUntilChanged(),
        graph.tts.state
    ) { session, importState, importing, tts -> LibraryExtra(session, importState, importing, tts) }

    val library: StateFlow<LibraryUi> = combine(activeDeck, countsFlow, extraFlow, graph.settings.settings) {
        deck, result, extra, settings ->
        val current = result?.takeIf { it.deckId == deck?.id && it.learnAheadMinutes == deck.learnAheadMinutes }
        val counts = current?.counts
        val dailyNewLimit = deck?.dailyNewLimit ?: settings.dailyNewLimit
        val allowedNew = QueuePolicy.remainingNew(dailyNewLimit, counts?.introducedToday ?: 0)
        val signature = graph.tts.studyAudioSignature(extra.tts, settings)
        val currentAudioCounts = current?.takeIf { it.audioSignature == signature }?.counts
        val prepared = currentAudioCounts?.prepared ?: 0
        LibraryUi(
            deck = deck,
            total = counts?.total ?: deck?.cardCount ?: 0,
            due = counts?.due ?: 0,
            prepared = prepared,
            newAvailable = minOf(counts?.newCards ?: 0, allowedNew),
            preparedDue = currentAudioCounts?.preparedDue ?: 0,
            preparedNewAvailable = minOf(currentAudioCounts?.preparedNew ?: 0, allowedNew),
            audioReady = currentAudioCounts != null && prepared > 0 && prepared == currentAudioCounts.total,
            sessionActive = extra.session?.active == true,
            sessionPaused = extra.session?.paused == true,
            importState = extra.importState,
            importing = extra.importing,
            tts = extra.tts,
            sessionResultAvailable = extra.session?.let {
                !it.active && it.finishedAt != null && it.undoPresentationId != null
            } == true && !extra.importing,
            nextRepeatAt = current?.nextRepeatAt,
            checkingAudio = deck != null && currentAudioCounts == null
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUi(opening = true))

    val session: StateFlow<SessionSnapshot> = graph.engine.state
    val settings: StateFlow<AppSettings> = graph.settings.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AppSettings()
    )
    val importProgress = graph.importer.state
    val prepProgress = graph.preparer.state
    private val _audioStorage = MutableStateFlow(AudioStorageUi())
    internal val audioStorage = _audioStorage.asStateFlow()
    val ttsState: StateFlow<TtsState> = graph.tts.state
    private val _voiceCheckStatus = MutableStateFlow(VoiceCheckStatus.Idle)
    val voiceCheckStatus = _voiceCheckStatus.asStateFlow()

    init {
        viewModelScope.launch {
            graph.tts.ensureReady()
        }
    }

    private val _backupStatus = MutableStateFlow(BackupStatus())
    val backupStatus = _backupStatus.asStateFlow()

    fun writeBackup(uri: Uri, includeTts: Boolean) = runBackupOperation("Backup saved.") {
        val output = requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "Cannot open the selected file." }
        output.use { graph.backup.export(it, includeTts) }
    }

    fun restoreBackup(uri: Uri) = runBackupOperation("Decks, reviews and settings restored.") {
        val input = requireNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open the selected file." }
        input.use { graph.backup.restore(it) }
        graph.engine.resetAfterBackupRestore()
        graph.preparer.resetProgress()
        graph.tts.refreshVoiceSelection()
    }

    private fun runBackupOperation(success: String, operation: suspend () -> Unit) {
        if (_backupStatus.value.busy) return
        if (library.value.sessionActive || prepProgress.value.status.working || importProgress.value.running) {
            _backupStatus.value = BackupStatus(message = "Finish your session and pause audio preparation before continuing.")
            return
        }
        _backupStatus.value = BackupStatus(busy = true)
        viewModelScope.launch {
            try {
                operation()
                _backupStatus.value = BackupStatus(message = success)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _backupStatus.value = BackupStatus()
                throw e
            } catch (e: Exception) {
                _backupStatus.value = BackupStatus(message = e.message ?: "Backup operation failed.")
            }
        }
    }

    fun importDeck(uri: Uri) {
        if (_backupStatus.value.busy) return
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
        if (!_backupStatus.value.busy && !importProgress.value.running) graph.preparer.start()
    }

    fun retryFailedAudio() {
        if (!_backupStatus.value.busy && !importProgress.value.running) graph.preparer.start(retryFailedOnly = true)
    }

    internal fun refreshAudioStorage() = viewModelScope.launch {
        if (_audioStorage.value.cleaning) return@launch
        _audioStorage.value = _audioStorage.value.copy(bytes = graph.preparer.storageBytes())
    }

    internal fun cleanAudioStorage() {
        if (_audioStorage.value.cleaning || _backupStatus.value.busy || library.value.sessionActive ||
            importProgress.value.running || prepProgress.value.status.working
        ) return
        _audioStorage.value = _audioStorage.value.copy(cleaning = true, removedBytes = null, error = null)
        viewModelScope.launch {
            try {
                val removedBytes = graph.preparer.cleanUnreferencedAudio()
                _audioStorage.value = AudioStorageUi(bytes = graph.preparer.storageBytes(), removedBytes = removedBytes)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _audioStorage.value = _audioStorage.value.copy(
                    cleaning = false, error = error.message ?: "Audio cleanup failed."
                )
            }
        }
    }

    fun pauseAudioPreparation() {
        graph.preparer.pause()
    }

    fun startSession() {
        if (!_backupStatus.value.busy && !importProgress.value.running) SessionService.start(context)
    }

    internal fun control(snapshot: SessionSnapshot, action: SessionControl) =
        graph.engine.onControl(action, snapshot.controlId)

    fun grade(snapshot: SessionSnapshot, rating: Rating) =
        graph.engine.gradeFromControl(snapshot.controlId, rating)

    fun replay() = graph.engine.replay()
    fun undoGrade(snapshot: SessionSnapshot) {
        if (!_backupStatus.value.busy && !importProgress.value.running) SessionService.undo(context, snapshot)
    }
    fun restoreResult() = graph.engine.restoreResult()
    fun dismissResult() = graph.engine.dismissResult()

    fun setStudySettings(deckId: Long, dailyNewLimit: Int?, desiredRetentionPercent: Int) = viewModelScope.launch {
        graph.importDao().setStudySettings(
            deckId = deckId,
            dailyNewLimit = dailyNewLimit?.coerceIn(0, MAX_DAILY_NEW_LIMIT),
            desiredRetentionPercent = desiredRetentionPercent.coerceIn(
                FsrsScheduler.MIN_DESIRED_RETENTION_PERCENT, FsrsScheduler.MAX_DESIRED_RETENTION_PERCENT
            )
        )
    }

    fun setQueueOptions(deckId: Long, learning: String, relearning: String, ahead: Int, order: QueueOrder) = viewModelScope.launch {
        graph.importDao().setQueueOptions(deckId, learning, relearning, ahead, order.storageKey)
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

    fun setFourRatingsEnabled(value: Boolean) = viewModelScope.launch {
        graph.settings.setFourRatingsEnabled(value)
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
