package com.ankibackground.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.ankibackground.data.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class VoiceInfo(
    val name: String,
    val locale: Locale,
    val local: Boolean,
    val quality: Int,
    val label: String
)

sealed interface TtsState {
    data object Initializing : TtsState
    data class Ready(
        val englishVoice: VoiceInfo,
        val germanVoice: VoiceInfo?,
        val englishVoices: List<VoiceInfo>
    ) : TtsState
    data class MissingLanguage(val language: String, val message: String) : TtsState
    data class Error(val message: String) : TtsState
}

/**
 * Thin wrapper around Android TextToSpeech. Only locally installed voices are used so that a
 * prepared deck keeps working in airplane mode.
 */
class TtsManager(
    context: Context,
    private val settingsProvider: suspend () -> AppSettings
) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var initDeferred: CompletableDeferred<Int>? = null
    private val _state = MutableStateFlow<TtsState>(TtsState.Initializing)
    val state: StateFlow<TtsState> = _state.asStateFlow()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Result<Unit>>>()
    private val initMutex = Mutex()
    private val synthMutex = Mutex()
    @Volatile
    private var initialized = false

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            if (utteranceId != null) pending.remove(utteranceId)?.complete(Result.success(Unit))
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            if (utteranceId != null) {
                pending.remove(utteranceId)
                    ?.complete(Result.failure(IllegalStateException("TTS synthesis failed")))
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (utteranceId != null) {
                pending.remove(utteranceId)?.complete(
                    Result.failure(IllegalStateException("TTS synthesis failed (code $errorCode)"))
                )
            }
        }
    }

    suspend fun ensureReady(): Result<TtsState.Ready> = initMutex.withLock {
        if (!initialized) initializeLocked()
        val s = _state.value
        when (s) {
            is TtsState.Ready -> Result.success(s)
            is TtsState.MissingLanguage -> Result.failure(IllegalStateException(s.message))
            is TtsState.Error -> Result.failure(IllegalStateException(s.message))
            TtsState.Initializing -> Result.failure(IllegalStateException("Text-to-speech is starting"))
        }
    }

    private suspend fun initializeLocked() {
        if (initialized) return
        val deferred = CompletableDeferred<Int>()
        initDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (!deferred.isCompleted) deferred.complete(status)
                }.also { engine ->
                    engine.setOnUtteranceProgressListener(listener)
                }
            } catch (t: Throwable) {
                if (!deferred.isCompleted) deferred.complete(TextToSpeech.ERROR)
            }
        }
        val status = withTimeoutOrNull(INIT_TIMEOUT_MS) { deferred.await() }
            ?: TextToSpeech.ERROR
        initialized = true
        if (status != TextToSpeech.SUCCESS) {
            _state.value = TtsState.Error(
                "Text-to-speech engine could not start. Install or enable a TTS engine in Android settings."
            )
            return
        }
        refreshState()
    }

    private suspend fun refreshState() {
        val engine = tts ?: run {
            _state.value = TtsState.Error("Text-to-speech engine is unavailable")
            return
        }
        val voices = withContext(Dispatchers.Main) {
            runCatching { engine.voices.orEmpty().toList() }.getOrDefault(emptyList())
        }
        val english = voices.filter { it.locale.language.equals("en", ignoreCase = true) }
        val localEnglish = english.filter { !it.isNetworkConnectionRequired }
        if (localEnglish.isEmpty()) {
            _state.value = TtsState.MissingLanguage(
                "English",
                "No offline English voice is installed. Open Android Settings → Text-to-speech output, " +
                    "choose an engine, and install/download English voice data."
            )
            return
        }
        val preferredName = settingsProvider().ttsVoice
        val selected = localEnglish.firstOrNull { it.name == preferredName }
            ?: localEnglish.maxByOrNull { it.quality }
            ?: localEnglish.first()
        val german = voices
            .filter { it.locale.language.equals("de", ignoreCase = true) && !it.isNetworkConnectionRequired }
            .maxByOrNull { it.quality }
        _state.value = TtsState.Ready(
            englishVoice = selected.toInfo(),
            germanVoice = german?.toInfo(),
            englishVoices = localEnglish.sortedWith(
                compareByDescending<Voice> { it.quality }.thenBy { it.name }
            ).map { it.toInfo() }
        )
    }

    fun englishVoices(): List<VoiceInfo> = (state.value as? TtsState.Ready)?.englishVoices.orEmpty()

    suspend fun refreshVoiceSelection() {
        if (initialized) refreshState()
    }

    fun audioSignature(rate: Float): String {
        val ready = state.value as? TtsState.Ready
        return "v1|en=${ready?.englishVoice?.name ?: "none"}|de=${ready?.germanVoice?.name ?: "none"}|rate=$rate"
    }

    suspend fun synthesize(
        text: String,
        language: Locale,
        voiceName: String?,
        rate: Float,
        output: File
    ): Result<Unit> {
        if (text.isBlank()) return Result.success(Unit)
        val ready = ensureReady().getOrElse { return Result.failure(it) }
        val voice = if (language.language == "en") {
            ready.englishVoice
        } else {
            ready.germanVoice ?: return Result.failure(
                IllegalStateException(
                    "No offline German voice is installed. Install German voice data in Android " +
                        "Settings → Text-to-speech output."
                )
            )
        }
        if (output.isFile && output.length() > 0L) return Result.success(Unit)
        output.parentFile?.mkdirs()
        output.delete()
        return synthMutex.withLock {
            withContext(Dispatchers.Main) {
                val engine = tts ?: return@withContext Result.failure(
                    IllegalStateException("Text-to-speech engine is unavailable")
                )
                val chosen = engine.voices.orEmpty().firstOrNull { it.name == voice.name }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Voice ${voice.name} is no longer available")
                    )
                val id = "utt-" + UUID.randomUUID()
                val deferred = CompletableDeferred<Result<Unit>>()
                pending[id] = deferred
                val langResult = engine.setLanguage(language)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    pending.remove(id)
                    return@withContext Result.failure(
                        IllegalStateException("Language data for ${language.displayName} is missing")
                    )
                }
                engine.voice = chosen
                engine.setSpeechRate(rate)
                val result = engine.synthesizeToFile(text, Bundle(), output, id)
                if (result != TextToSpeech.SUCCESS) {
                    pending.remove(id)
                    return@withContext Result.failure(
                        IllegalStateException("Text-to-speech rejected the synthesis request")
                    )
                }
                val outcome = withTimeoutOrNull(SYNTH_TIMEOUT_MS) { deferred.await() }
                if (outcome == null) {
                    pending.remove(id)
                    engine.stop()
                    Result.failure(
                        IllegalStateException("Text-to-speech did not finish in time")
                    )
                } else {
                    outcome
                }
            }
        }
    }

    fun cacheKey(text: String, language: Locale, voiceName: String?, rate: Float): String {
        val raw = "$text|${language.toLanguageTag()}|${voiceName ?: ""}|$rate|1.0"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun cachedFile(
        store: AudioAssetStore,
        text: String,
        language: Locale,
        voiceName: String?,
        rate: Float
    ): File = store.ttsFile(cacheKey(text, language, voiceName, rate))

    fun shutdown() {
        tts?.shutdown()
        tts = null
        initialized = false
    }

    companion object {
        private const val INIT_TIMEOUT_MS = 15_000L
        private const val SYNTH_TIMEOUT_MS = 60_000L
    }

    private fun Voice.toInfo() = VoiceInfo(
        name = name,
        locale = locale,
        local = !isNetworkConnectionRequired,
        quality = quality,
        label = "${locale.displayName} · ${name.substringAfterLast('#')}"
    )
}
