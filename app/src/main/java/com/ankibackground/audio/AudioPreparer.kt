package com.ankibackground.audio

import androidx.room.withTransaction
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.PreparationRunEntity
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.SettingsRepository
import com.ankibackground.srs.QueuePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class PrepStatus {
    IDLE, RUNNING, PAUSING, PAUSED, FINISHED;

    val working: Boolean get() = this == RUNNING || this == PAUSING
}

data class PrepProgress(
    val status: PrepStatus = PrepStatus.IDLE,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val message: String? = null,
    val errors: List<String> = emptyList(),
    val retryFailedOnly: Boolean = false
)

class AudioPreparer(
    private val db: AppDatabase,
    private val store: AudioAssetStore,
    private val tts: TtsManager,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(PrepProgress())
    val state: StateFlow<PrepProgress> = _state.asStateFlow()

    init {
        scope.launch {
            combine(db.importDao().observeDeck(), tts.state, settings.settings) { deck, voices, preferences ->
                deck to tts.studyAudioSignature(voices, preferences)
            }.distinctUntilChanged().collectLatest { (deck, _) ->
                if (!_state.value.status.working) restoreProgress(deck?.id ?: 0L)
            }
        }
    }

    fun start(retryFailedOnly: Boolean = false) {
        val previous = _state.getAndUpdate { progress ->
            if (progress.status.working) progress else progress.copy(
                status = PrepStatus.RUNNING,
                message = null,
                retryFailedOnly = retryFailedOnly ||
                    (progress.status == PrepStatus.PAUSED && progress.retryFailedOnly)
            )
        }
        if (previous.status.working) return

        scope.launch(Dispatchers.IO) {
            try {
                store.withExclusiveAccess { runPreparation() }
            } catch (error: CancellationException) {
                _state.update { it.copy(status = PrepStatus.PAUSED) }
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(status = PrepStatus.FINISHED, message = error.message ?: PREPARATION_FAILED)
                }
            }
        }
    }

    fun pause() {
        _state.update { progress ->
            if (progress.status == PrepStatus.RUNNING) progress.copy(status = PrepStatus.PAUSING)
            else progress
        }
    }

    fun resetProgress() {
        scope.launch { restoreProgress(db.importDao().getActiveDeck()?.id ?: 0L) }
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { store.storageBytes() }

    suspend fun cleanUnreferencedAudio(): Long = withContext(Dispatchers.IO) {
        store.withExclusiveAccess {
            db.withTransaction {
                check(db.sessionDao().get()?.active != true) {
                    "Finish the current session to clean up unused audio."
                }
                val referencedPaths = buildSet {
                    db.cardDao().all().forEach { addAll(it.audioPaths()) }
                    db.preparationRunDao().all().forEach { addAll(JsonCodec.list(it.protectedPathsJson)) }
                    addAll(store.savedFinishPaths())
                }
                store.deleteUnreferenced(referencedPaths)
            }
        }
    }

    private suspend fun restoreProgress(deckId: Long) {
        val previous = _state.value
        if (previous.status.working) return
        val progress = withContext(Dispatchers.IO) {
            val run = db.preparationRunDao().get(deckId)
            val status = when (run?.status) {
                PrepStatus.RUNNING.name -> PrepStatus.PAUSED
                PrepStatus.PAUSED.name -> PrepStatus.PAUSED
                PrepStatus.FINISHED.name -> PrepStatus.FINISHED
                else -> PrepStatus.IDLE
            }
            val cards = db.cardDao()
            // Library already verifies audio readiness. Restore detailed progress only for
            // paused work or persisted failures, where the preparation controls show it.
            val summary = if (status == PrepStatus.PAUSED || cards.hasAudioPreparationFailures(deckId)) {
                val signature = tts.studyAudioSignature(tts.state.value, settings.current()) ?: CACHED_AUDIO_SIGNATURE
                summarize(cards.allForDeck(deckId), signature)
            } else {
                PrepProgress()
            }
            summary.copy(
                status = status,
                message = if (run?.status == PrepStatus.RUNNING.name) INTERRUPTION_MESSAGE else run?.message,
                retryFailedOnly = run?.retryFailedOnly == true
            )
        }
        _state.compareAndSet(previous, progress)
    }

    private suspend fun runPreparation() {
        val deck = db.importDao().getActiveDeck()
        val deckId = deck?.id ?: 0L
        val previous = db.preparationRunDao().get(deckId)
        val journal = RunJournal(
            PreparationRunEntity(
                deckId,
                PrepStatus.RUNNING.name,
                _state.value.retryFailedOnly,
                previous?.protectedPathsJson ?: "[]",
                null
            )
        )
        journal.publish()
        try {
            val result = prepareInternal(deck, journal)
            journal.finish(result.message)
            _state.value = result
        } catch (_: PauseRequested) {
            journal.pause()
            _state.update { it.copy(status = PrepStatus.PAUSED) }
        } catch (error: CancellationException) {
            // RUNNING on disk is restored as paused after process death or coroutine cancellation.
            throw error
        } catch (error: Exception) {
            val message = error.message ?: PREPARATION_FAILED
            journal.finish(message)
            _state.update { it.copy(status = PrepStatus.FINISHED, message = message) }
        }
    }

    private suspend fun prepareInternal(deck: DeckEntity?, journal: RunJournal): PrepProgress {
        val appSettings = settings.current()
        val rate = appSettings.ttsRate
        val cards = db.withTransaction {
            QueuePolicy.preparationOrder(
                db.cardDao(), System.currentTimeMillis(), deck?.dailyNewLimit ?: appSettings.dailyNewLimit, deck
            )
        }
        var signature = tts.studyAudioSignature(tts.state.value, appSettings) ?: CACHED_AUDIO_SIGNATURE
        val retryFailedOnly = journal.run.retryFailedOnly
        val targets = cards.filter { !retryFailedOnly || it.audioPreparationError != null }
        val errors = cards.mapNotNull { card ->
            card.audioPreparationError?.let { card.id to card.errorLine(it) }
        }.toMap().toMutableMap()
        val preparedAtStart = cards.count { isPrepared(it, signature) }
        _state.update {
            it.copy(total = cards.size, done = preparedAtStart, failed = errors.size, errors = errors.values.toList())
        }

        checkForPause()
        val needsTts = targets.any { card ->
            !isPrepared(card, signature) && !canUseOnlyRecordings(card) &&
                (card.sourceLanguage != "ja" || store.hasRecordedQuestion(card))
        }
        val readyResult = if (needsTts) tts.ensureReady() else null
        val ready = readyResult?.getOrNull()
        if (ready != null) {
            signature = tts.audioSignature(ready, rate)
        }

        var phraseError: String? = null
        if (ready != null) {
            for (phrase in listOf(FINISH_PHRASE, ENDED_PHRASE)) {
                try {
                    val path = synthesize(phrase, Locale.US, ready.englishVoice.name, rate, journal)
                    store.rememberFinishAudio(phrase, path)
                    journal.completeClipGroup()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    phraseError = "End-of-session audio: ${error.message ?: PREPARATION_FAILED}"
                }
            }
        }

        var completed = if (ready != null) cards.count { isPrepared(it, signature) } else preparedAtStart
        _state.update { it.copy(done = completed) }
        for (card in targets) {
            checkForPause()
            val alreadyPrepared = isPrepared(card, signature)
            try {
                if (alreadyPrepared) {
                    if (card.audioPreparationError != null &&
                        (signature != CACHED_AUDIO_SIGNATURE || card.audioSignature == RECORDED_AUDIO_SIGNATURE)
                    ) recordError(card, null)
                    else continue
                } else {
                    when {
                        card.sourceLanguage == "ja" && !store.hasRecordedQuestion(card) ->
                            error("No Japanese question recording")
                        canUseOnlyRecordings(card) -> commitAudio(
                            card, null, null, emptyList(), RECORDED_AUDIO_SIGNATURE
                        )
                        ready != null -> prepareCard(card, ready, rate, signature, journal)
                        else -> error(readyResult?.exceptionOrNull()?.message ?: "Text-to-speech is unavailable")
                    }
                    completed++
                }
                errors.remove(card.id)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val message = error.message ?: PREPARATION_FAILED
                recordError(card, message)
                errors[card.id] = card.errorLine(message)
            }
            journal.completeClipGroup()
            _state.update {
                it.copy(done = completed, failed = errors.size, errors = errors.values.toList())
            }
        }

        val result = summarize(db.cardDao().allForDeck(journal.run.deckId), signature)
        return result.copy(
            status = PrepStatus.FINISHED,
            message = phraseError ?: when {
                result.failed > 0 -> "Some cards could not be prepared."
                result.done < result.total -> "Some cards still need offline audio."
                else -> null
            },
            retryFailedOnly = retryFailedOnly
        )
    }

    private suspend fun summarize(cards: List<CardEntity>, signature: String?): PrepProgress {
        val context = currentCoroutineContext()
        val errors = mutableListOf<String>()
        var done = 0
        for (card in cards) {
            context.ensureActive()
            card.audioPreparationError?.let { errors.add(card.errorLine(it)) }
            if (isPrepared(card, signature)) done++
        }
        return PrepProgress(
            total = cards.size,
            done = done,
            failed = errors.size,
            errors = errors
        )
    }

    private fun canUseOnlyRecordings(card: CardEntity): Boolean =
        store.hasRecordedQuestion(card) && store.exists(card.explanationAudioPath) &&
            (card.sourceLanguage == "ja" || card.example.isBlank() || store.exists(card.exampleAudioPath))

    private suspend fun recordError(card: CardEntity, message: String?) {
        db.withTransaction {
            val dao = db.cardDao()
            if (dao.byId(card.id)?.hasSameAudioInputs(card) == true) {
                dao.updateAudioPreparationError(card.id, message)
            }
        }
    }

    private suspend fun prepareCard(
        card: CardEntity,
        ready: TtsState.Ready,
        rate: Float,
        signature: String,
        journal: RunJournal
    ) {
        val answerPaths = if (store.exists(card.explanationAudioPath)) {
            emptyList()
        } else {
            val definitions = JsonCodec.list(card.definitionsJson).ifEmpty {
                val fallback = card.translation.ifBlank {
                    if (card.sourceLanguage == "ja") error("No English explanation text or recording")
                    card.word
                }
                listOf(fallback)
            }
            definitions.map { definition ->
                synthesize(definition, Locale.US, ready.englishVoice.name, rate, journal)
            }
        }

        var wordTtsPath: String? = null
        if (card.sourceLanguage != "ja" && !store.exists(card.wordAudioPath)) {
            if (card.word.isBlank()) error("Word is empty and no German word recording exists")
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback word audio")
            wordTtsPath = synthesize(card.word, Locale.GERMAN, german.name, rate, journal)
        }

        var exampleTtsPath: String? = null
        if (card.sourceLanguage != "ja" && !store.exists(card.exampleAudioPath) && card.example.isNotBlank()) {
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback example audio")
            exampleTtsPath = synthesize(card.example, Locale.GERMAN, german.name, rate, journal)
        }

        commitAudio(card, wordTtsPath, exampleTtsPath, answerPaths, signature)
    }

    private suspend fun commitAudio(
        card: CardEntity, wordTtsPath: String?, exampleTtsPath: String?,
        answerPaths: List<String>, signature: String
    ) {
        db.withTransaction {
            val dao = db.cardDao()
            val current = dao.byId(card.id)
            check(current != null && current.hasSameAudioInputs(card)) {
                "Card changed during audio preparation"
            }
            dao.updateAudio(
                id = card.id,
                wordTtsPath = wordTtsPath,
                exampleTtsPath = exampleTtsPath,
                answerPathsJson = JsonCodec.encodeList(answerPaths),
                signature = signature,
                preparedAt = System.currentTimeMillis()
            )
        }
    }

    private suspend fun synthesize(
        text: String, language: Locale, voice: String, rate: Float, journal: RunJournal
    ): String {
        checkForPause()
        val file = tts.cachedFile(store, text, language, voice, rate)
        val path = store.relative(file)
        journal.protect(path)
        tts.synthesize(text, language, voice, rate, file).getOrThrow()
        check(file.isValidWav()) { "Text-to-speech returned no audio" }
        return path
    }

    private fun checkForPause() {
        if (_state.value.status == PrepStatus.PAUSING) throw PauseRequested()
    }

    private class PauseRequested : CancellationException()

    private inner class RunJournal(var run: PreparationRunEntity) {
        private val retained = JsonCodec.list(run.protectedPathsJson)
        private val currentGroup = linkedSetOf<String>()

        suspend fun publish() = db.preparationRunDao().put(run)

        suspend fun protect(path: String) {
            if (currentGroup.add(path) && path !in retained) updatePaths()
        }

        suspend fun completeClipGroup() {
            if (currentGroup.isNotEmpty()) {
                currentGroup.clear()
                updatePaths()
            }
        }

        private suspend fun updatePaths() {
            run = run.copy(protectedPathsJson = JsonCodec.encodeList((retained + currentGroup).distinct()))
            publish()
        }

        suspend fun pause() {
            run = run.copy(status = PrepStatus.PAUSED.name)
            publish()
        }

        suspend fun finish(message: String?) {
            run = run.copy(status = PrepStatus.FINISHED.name, protectedPathsJson = "[]", message = message)
            publish()
        }
    }

    fun isPrepared(card: CardEntity, signature: String?): Boolean = store.isCardAudioReady(card, signature)

    companion object {
        const val FINISH_PHRASE = "Session complete."
        const val ENDED_PHRASE = "Session ended."
        private const val PREPARATION_FAILED = "Offline audio preparation failed."
        private const val INTERRUPTION_MESSAGE = "Audio preparation was interrupted. Continue to resume."
    }
}

private fun CardEntity.errorLine(message: String): String = "$word: $message"

internal fun CardEntity.hasSameAudioInputs(other: CardEntity): Boolean =
    word == other.word && front == other.front && formsJson == other.formsJson &&
        definitionsJson == other.definitionsJson && example == other.example &&
        translation == other.translation && wordAudioPath == other.wordAudioPath &&
        exampleAudioPath == other.exampleAudioPath && explanationAudioPath == other.explanationAudioPath &&
        sourceLanguage == other.sourceLanguage
