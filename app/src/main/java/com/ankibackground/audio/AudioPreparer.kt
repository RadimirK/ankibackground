package com.ankibackground.audio

import androidx.room.withTransaction
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class PrepProgress(
    val running: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val message: String? = null,
    val errors: List<String> = emptyList(),
    val signature: String? = null,
    val finished: Boolean = false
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
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { prepareInternal() }
    }

    private suspend fun prepareInternal() = withContext(Dispatchers.IO) {
        val currentSettings = settings.current()
        val ready = tts.ensureReady().getOrElse { error ->
            _state.value = PrepProgress(
                running = false,
                message = error.message,
                finished = true
            )
            return@withContext
        }
        val signature = tts.audioSignature(currentSettings.ttsRate)
        val cards = db.cardDao().all()
        _state.value = PrepProgress(
            running = true,
            total = cards.size,
            signature = signature,
            message = "Preparing offline audio…"
        )

        val errors = mutableListOf<String>()
        var done = 0
        var failed = 0

        // Pre-generate both end-of-session phrases so they work offline at the end of a session.
        for (phrase in listOf(FINISH_PHRASE, ENDED_PHRASE)) {
            runCatching {
                val file = tts.cachedFile(
                    store,
                    phrase,
                    Locale.US,
                    ready.englishVoice.name,
                    currentSettings.ttsRate
                )
                tts.synthesize(
                    phrase,
                    Locale.US,
                    ready.englishVoice.name,
                    currentSettings.ttsRate,
                    file
                ).getOrThrow()
            }.onFailure {
                errors += "End-of-session phrase: ${it.message}"
            }
        }

        for ((index, card) in cards.withIndex()) {
            if (isPrepared(card, signature)) {
                done++
            } else {
                val result = prepareCard(card, ready, currentSettings, signature)
                if (result.isSuccess) {
                    done++
                } else {
                    failed++
                    errors += "${card.word}: ${result.exceptionOrNull()?.message}"
                }
            }
            _state.value = PrepProgress(
                running = true,
                total = cards.size,
                done = done,
                failed = failed,
                message = "Preparing offline audio… ${index + 1}/${cards.size}",
                errors = errors.takeLast(5),
                signature = signature
            )
        }

        val currentCards = db.cardDao().all()
        val preparedNow = currentCards.count { isPrepared(it, signature) }
        _state.value = PrepProgress(
            running = false,
            total = currentCards.size,
            done = preparedNow,
            failed = failed,
            message = when {
                preparedNow == currentCards.size ->
                    "Offline audio is ready for all ${currentCards.size} cards."
                failed == 0 -> "Cards changed during preparation. Continue preparing offline audio."
                else -> "$failed card(s) could not be prepared. Check the error details and try again."
            },
            errors = errors.takeLast(10),
            signature = signature,
            finished = true
        )
    }

    private suspend fun prepareCard(
        card: CardEntity,
        ready: TtsState.Ready,
        settings: com.ankibackground.data.AppSettings,
        signature: String
    ): Result<Unit> = runCatching {
        val definitions = JsonCodec.list(card.definitionsJson)
            .ifEmpty { listOf(card.translation.ifBlank { card.word }) }
        val answerPaths = mutableListOf<String>()
        for (definition in definitions) {
            val file = tts.cachedFile(
                store,
                definition,
                Locale.US,
                ready.englishVoice.name,
                settings.ttsRate
            )
            tts.synthesize(
                definition,
                Locale.US,
                ready.englishVoice.name,
                settings.ttsRate,
                file
            ).getOrThrow()
            answerPaths += store.relative(file)
        }

        var wordTtsPath: String? = null
        if (!store.exists(card.wordAudioPath)) {
            if (card.word.isBlank()) error("Word is empty and no German word recording exists")
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback word audio")
            val file = tts.cachedFile(
                store,
                card.word,
                Locale.GERMAN,
                german.name,
                settings.ttsRate
            )
            tts.synthesize(
                card.word,
                Locale.GERMAN,
                german.name,
                settings.ttsRate,
                file
            ).getOrThrow()
            wordTtsPath = store.relative(file)
        }

        var exampleTtsPath: String? = null
        if (!store.exists(card.exampleAudioPath) && card.example.isNotBlank()) {
            val german = ready.germanVoice
                ?: error("No offline German voice for fallback example audio")
            val file = tts.cachedFile(
                store,
                card.example,
                Locale.GERMAN,
                german.name,
                settings.ttsRate
            )
            tts.synthesize(
                card.example,
                Locale.GERMAN,
                german.name,
                settings.ttsRate,
                file
            ).getOrThrow()
            exampleTtsPath = store.relative(file)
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

    fun isPrepared(card: CardEntity, signature: String): Boolean {
        if (card.audioSignature != signature) return false
        val answers = JsonCodec.list(card.answerAudioPathsJson)
        if (answers.isEmpty() || answers.any { !store.exists(it) }) return false
        val wordOk = store.exists(card.wordAudioPath) || store.exists(card.wordTtsPath)
        val exampleOk = card.example.isBlank() ||
            store.exists(card.exampleAudioPath) || store.exists(card.exampleTtsPath)
        return wordOk && exampleOk
    }

    companion object {
        const val FINISH_PHRASE = "Session complete."
        const val ENDED_PHRASE = "Session ended."
    }
}

internal fun CardEntity.hasSameAudioInputs(other: CardEntity): Boolean =
    word == other.word && front == other.front && formsJson == other.formsJson &&
        definitionsJson == other.definitionsJson && example == other.example &&
        translation == other.translation && wordAudioPath == other.wordAudioPath &&
        exampleAudioPath == other.exampleAudioPath
