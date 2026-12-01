package com.ankibackground.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
class TtsManager internal constructor(
    context: Context,
    private val engineDispatcher: CoroutineDispatcher,
    private val settingsProvider: suspend () -> AppSettings
) {
    constructor(context: Context, settingsProvider: suspend () -> AppSettings) :
        this(context, Dispatchers.IO, settingsProvider)

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private val _state = MutableStateFlow<TtsState>(TtsState.Initializing)
    val state: StateFlow<TtsState> = _state.asStateFlow()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Result<Unit>>>()
    private val engineMutex = Mutex()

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
                val message = if (errorCode == TextToSpeech.ERROR_NOT_INSTALLED_YET) {
                    "The selected voice still needs to download data. Install it in Android " +
                        "Settings → Text-to-speech output, then check voices again."
                } else {
                    "TTS synthesis failed (code $errorCode)"
                }
                pending.remove(utteranceId)?.complete(
                    Result.failure(IllegalStateException(message))
                )
            }
        }
    }

    suspend fun ensureReady(): Result<TtsState.Ready> = engineMutex.withLock { ensureReadyLocked() }

    suspend fun checkVoices() = engineMutex.withLock { reconnectLocked() }

    private suspend fun ensureReadyLocked(): Result<TtsState.Ready> {
        if (_state.value == TtsState.Initializing) reconnectLocked()
        return when (val current = _state.value) {
            is TtsState.Ready -> Result.success(current)
            is TtsState.MissingLanguage -> Result.failure(IllegalStateException(current.message))
            is TtsState.Error -> Result.failure(IllegalStateException(current.message))
            TtsState.Initializing -> Result.failure(IllegalStateException("Text-to-speech is starting"))
        }
    }

    /** A new connection picks up Android's current engine and its newly installed voice data. */
    private suspend fun reconnectLocked() = withContext(engineDispatcher) {
        var created: TextToSpeech? = null
        try {
            tts?.shutdown()
            tts = null
            val deferred = CompletableDeferred<Int>()
            val engine = try {
                // Keep construction ordered with Android's main-thread service connection callback.
                withContext(Dispatchers.Main.immediate) {
                    TextToSpeech(appContext) { status -> deferred.complete(status) }.also { created = it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                _state.value = TtsState.Error(ENGINE_START_ERROR)
                return@withContext
            }
            val status = withTimeoutOrNull(INIT_TIMEOUT_MS) { deferred.await() }
            val checked = when (status) {
                TextToSpeech.SUCCESS -> readVoiceState(engine)
                null -> TtsState.Error("The text-to-speech engine did not respond. Check voices again.")
                else -> TtsState.Error(ENGINE_START_ERROR)
            }
            if (checked is TtsState.Ready) {
                engine.setOnUtteranceProgressListener(listener)
                tts = engine
            }
            _state.value = checked
        } catch (cancelled: CancellationException) {
            _state.value = TtsState.Initializing
            throw cancelled
        } finally {
            if (tts !== created) created?.shutdown()
        }
    }

    private suspend fun readVoiceState(engine: TextToSpeech): TtsState {
        val voices = runCatching { engine.voices }.getOrNull()
            ?: return TtsState.Error(
                "Could not read voices from the text-to-speech engine. Check voices again."
            )
        // Keep the engine's order for equal-quality voices so upgrades can reuse prepared audio.
        val installed = voices.filter { it.isInstalledOffline() }.sortedByDescending { it.quality }
        val english = installed.filter { it.locale.language == "en" }.map { it.toInfo() }
        if (english.isEmpty()) {
            return TtsState.MissingLanguage(
                "English",
                "No offline English voice is installed. Open Android Settings → Text-to-speech output, " +
                    "install English voice data, then check voices again."
            )
        }

        return TtsState.Ready(
            englishVoice = selectedEnglishVoice(english, settingsProvider().ttsVoice),
            germanVoice = installed.firstOrNull { it.locale.language == "de" }?.toInfo(),
            englishVoices = english
        )
    }

    private fun selectedEnglishVoice(voices: List<VoiceInfo>, preferredName: String): VoiceInfo =
        voices.firstOrNull { it.name == preferredName } ?: voices.first()

    fun englishVoices(): List<VoiceInfo> = (state.value as? TtsState.Ready)?.englishVoices.orEmpty()

    suspend fun refreshVoiceSelection() = engineMutex.withLock {
        val ready = _state.value as? TtsState.Ready ?: return@withLock
        val english = selectedEnglishVoice(ready.englishVoices, settingsProvider().ttsVoice)
        _state.value = ready.copy(englishVoice = english)
    }

    internal fun studyAudioSignature(state: TtsState, settings: AppSettings): String? {
        val ready = state as? TtsState.Ready ?: return CACHED_AUDIO_SIGNATURE
        val expected = selectedEnglishVoice(ready.englishVoices, settings.ttsVoice)
        // The preference changes before the engine finishes selecting the new voice.
        if (expected.name != ready.englishVoice.name) return null
        return audioSignature(ready, settings.ttsRate)
    }

    fun audioSignature(rate: Float): String = audioSignature(state.value as? TtsState.Ready, rate)

    fun audioSignature(ready: TtsState.Ready?, rate: Float): String =
        "v1|en=${ready?.englishVoice?.name ?: "none"}|de=${ready?.germanVoice?.name ?: "none"}|rate=$rate"

    suspend fun synthesize(
        text: String,
        language: Locale,
        voiceName: String?,
        rate: Float,
        output: File
    ): Result<Unit> {
        if (text.isBlank()) return Result.success(Unit)
        return engineMutex.withLock {
            if (output.isValidWav()) return@withLock Result.success(Unit)
            val ready = ensureReadyLocked().getOrElse { return@withLock Result.failure(it) }
            val defaultVoice = when (language.language) {
                "en" -> ready.englishVoice
                "de" -> ready.germanVoice
                else -> null
            }
            val selectedName = voiceName ?: defaultVoice?.name ?: return@withLock Result.failure(
                IllegalStateException(
                    "No offline voice for ${language.displayLanguage} is installed. Install voice data " +
                        "in Android Settings → Text-to-speech output."
                )
            )
            output.parentFile?.mkdirs()

            withContext(engineDispatcher) {
                val engine = tts ?: return@withContext Result.failure(
                    IllegalStateException("Text-to-speech engine is unavailable")
                )
                val chosen = engine.voices.orEmpty().firstOrNull {
                    it.name == selectedName && it.locale.language == language.language &&
                        it.isInstalledOffline()
                } ?: return@withContext Result.failure(
                    IllegalStateException("Offline voice $selectedName is no longer available. Check voices again.")
                )
                if (engine.setVoice(chosen) != TextToSpeech.SUCCESS) {
                    return@withContext Result.failure(
                        IllegalStateException("Could not load offline voice $selectedName. Check voices again.")
                    )
                }
                engine.setSpeechRate(rate)

                val partial = File(output.parentFile, "${output.name}.part")
                partial.delete()
                val id = "utt-" + UUID.randomUUID()
                val deferred = CompletableDeferred<Result<Unit>>()
                pending[id] = deferred
                try {
                    val result = engine.synthesizeToFile(text, Bundle(), partial, id)
                    if (result != TextToSpeech.SUCCESS) {
                        return@withContext Result.failure(
                            IllegalStateException("Text-to-speech rejected the synthesis request")
                        )
                    }
                    val outcome = withTimeoutOrNull(SYNTH_TIMEOUT_MS) { deferred.await() }
                    if (outcome == null) {
                        engine.stop()
                        return@withContext Result.failure(
                            IllegalStateException("Text-to-speech did not finish in time")
                        )
                    }
                    if (outcome.isFailure) return@withContext outcome
                    if (!partial.isValidWav() || !partial.renameTo(output)) {
                        return@withContext Result.failure(
                            IllegalStateException("Could not save synthesized audio")
                        )
                    }
                    outcome
                } catch (cancelled: CancellationException) {
                    engine.stop()
                    throw cancelled
                } finally {
                    pending.remove(id)
                    partial.delete()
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

    suspend fun shutdown() = engineMutex.withLock {
        withContext(engineDispatcher) {
            tts?.shutdown()
            tts = null
            _state.value = TtsState.Initializing
        }
    }

    companion object {
        private const val INIT_TIMEOUT_MS = 15_000L
        private const val SYNTH_TIMEOUT_MS = 60_000L
        private const val ENGINE_START_ERROR =
            "Text-to-speech engine could not start. Install or enable an engine in Android settings, " +
                "then check voices again."
    }

    private fun Voice.isInstalledOffline(): Boolean =
        !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()

    private fun Voice.toInfo() = VoiceInfo(
        name = name,
        locale = locale,
        local = !isNetworkConnectionRequired,
        quality = quality,
        label = "${locale.displayName} · ${name.substringAfterLast('#')}"
    )
}
