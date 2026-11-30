package com.ankibackground.audio

import androidx.room.withTransaction
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val errors: List<String> = emptyList()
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

    fun start() {
        val previous = _state.getAndUpdate { progress ->
            if (progress.status.working) progress else progress.copy(
                status = PrepStatus.RUNNING,
                failed = 0,
                message = null,
                errors = emptyList()
            )
        }
        if (previous.status.working) return

        scope.launch {
            try {
                _state.value = withContext(Dispatchers.IO) { prepareInternal() }
            } catch (_: PauseRequested) {
                _state.update { it.copy(status = PrepStatus.PAUSED) }
            } catch (error: CancellationException) {
                _state.update { it.copy(status = PrepStatus.PAUSED) }
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "Offline audio preparation failed."
                _state.update { it.copy(status = PrepStatus.FINISHED, errors = it.errors + message) }
            }
        }
    }

    fun pause() {
        _state.update { progress ->
            if (progress.status == PrepStatus.RUNNING) {
                progress.copy(status = PrepStatus.PAUSING)
            } else progress
        }
    }

    fun resetProgress() {
        _state.update { if (it.status.working) it else PrepProgress() }
    }

    private suspend fun prepareInternal(): PrepProgress {
        checkForPause()
        val cards = db.cardDao().allForActiveDeck()
        val unprepared = cards.filterNot { isPrepared(it, signature = null) }
        val (missingQuestion, candidates) = unprepared.partition {
            it.sourceLanguage == "ja" && !hasRecordedQuestion(it)
        }
        val errors = missingQuestion.map { "${it.word}: No Japanese question recording" }.toMutableList()
        _state.update {
            it.copy(
                total = cards.size,
                done = cards.size - unprepared.size,
                failed = missingQuestion.size,
                errors = errors.takeLast(5)
            )
        }
        if (candidates.isEmpty()) return finishPreparation(signature = null, errors = errors)

        val rate = settings.current().ttsRate
        val ready = tts.ensureReady().getOrThrow()
        val signature = tts.audioSignature(ready, rate)
        val remaining = candidates.filterNot { isPrepared(it, signature) }
        _state.update { it.copy(done = cards.size - missingQuestion.size - remaining.size) }

        // Pre-generate both end-of-session phrases so they work offline at the end of a session.
        for (phrase in listOf(FINISH_PHRASE, ENDED_PHRASE)) {
            try {
                synthesize(phrase, Locale.US, ready.englishVoice.name, rate)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                errors += "End-of-session phrase: ${error.message}"
                _state.update { it.copy(errors = errors.takeLast(5)) }
            }
        }

        for (card in remaining.inPreparationOrder(System.currentTimeMillis())) {
            checkForPause()
            try {
                prepareCard(card, ready, rate, signature)
                _state.update { it.copy(done = it.done + 1) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                errors += "${card.word}: ${error.message}"
                _state.update { it.copy(failed = it.failed + 1, errors = errors.takeLast(5)) }
            }
        }

        return finishPreparation(signature, errors)
    }

    private suspend fun finishPreparation(signature: String?, errors: List<String>): PrepProgress {
        val currentCards = db.cardDao().allForActiveDeck()
        val preparedNow = currentCards.count { isPrepared(it, signature) }
        val failed = _state.value.failed
        return PrepProgress(
            status = PrepStatus.FINISHED,
            total = currentCards.size,
            done = preparedNow,
            failed = failed,
            message = when {
                preparedNow == currentCards.size -> null
                failed == 0 -> "Cards changed during preparation. Continue preparing offline audio."
                else -> "$failed card(s) could not be prepared. Check the error details and try again."
            },
            errors = errors.takeLast(10)
        )
    }

    private suspend fun prepareCard(
        card: CardEntity,
        ready: TtsState.Ready,
        rate: Float,
        signature: String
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
                synthesize(definition, Locale.US, ready.englishVoice.name, rate)
            }
        }

        var wordTtsPath: String? = null
        if (card.sourceLanguage != "ja" && !store.exists(card.wordAudioPath)) {
            if (card.word.isBlank()) error("Word is empty and no German word recording exists")
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback word audio")
            wordTtsPath = synthesize(card.word, Locale.GERMAN, german.name, rate)
        }

        var exampleTtsPath: String? = null
        if (card.sourceLanguage != "ja" && !store.exists(card.exampleAudioPath) && card.example.isNotBlank()) {
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback example audio")
            exampleTtsPath = synthesize(card.example, Locale.GERMAN, german.name, rate)
        }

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

    private suspend fun synthesize(text: String, language: Locale, voice: String, rate: Float): String {
        // Let the active utterance finish so its cache file can be reused on the next pass.
        checkForPause()
        val file = tts.cachedFile(store, text, language, voice, rate)
        tts.synthesize(text, language, voice, rate, file).getOrThrow()
        check(file.isFile && file.length() > 0) { "Text-to-speech returned no audio" }
        return store.relative(file)
    }

    private fun checkForPause() {
        if (_state.value.status == PrepStatus.PAUSING) throw PauseRequested()
    }

    private class PauseRequested : CancellationException()

    fun isPrepared(card: CardEntity, signature: String?): Boolean {
        val hasRecordedAnswer = store.exists(card.explanationAudioPath)
        if (card.audioSignature == RECORDED_AUDIO_SIGNATURE) {
            return hasRecordedAnswer && hasRecordedQuestion(card)
        }
        if (signature == null) return false
        if (card.audioSignature != signature) return false
        if (!hasRecordedAnswer) {
            val answers = JsonCodec.list(card.answerAudioPathsJson)
            if (answers.isEmpty() || answers.any { !store.exists(it) }) return false
        }
        if (card.sourceLanguage == "ja") return hasRecordedQuestion(card)
        val wordOk = store.exists(card.wordAudioPath) || store.exists(card.wordTtsPath)
        val exampleOk = card.example.isBlank() ||
            store.exists(card.exampleAudioPath) || store.exists(card.exampleTtsPath)
        return wordOk && exampleOk
    }

    private fun hasRecordedQuestion(card: CardEntity): Boolean =
        store.exists(card.wordAudioPath) || (card.sourceLanguage == "ja" && store.exists(card.exampleAudioPath))

    companion object {
        const val FINISH_PHRASE = "Session complete."
        const val ENDED_PHRASE = "Session ended."
    }
}

private fun List<CardEntity>.inPreparationOrder(now: Long): List<CardEntity> {
    val (due, later) = partition { !it.isNew && it.due <= now }
    val (new, future) = later.partition(CardEntity::isNew)
    return due.sortedBy(CardEntity::due) + new + future
}

internal fun CardEntity.hasSameAudioInputs(other: CardEntity): Boolean =
    word == other.word && front == other.front && formsJson == other.formsJson &&
        definitionsJson == other.definitionsJson && example == other.example &&
        translation == other.translation && wordAudioPath == other.wordAudioPath &&
        exampleAudioPath == other.exampleAudioPath && explanationAudioPath == other.explanationAudioPath &&
        sourceLanguage == other.sourceLanguage
