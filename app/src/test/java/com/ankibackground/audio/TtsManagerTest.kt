package com.ankibackground.audio

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.ankibackground.data.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ControlledTtsShadow::class])
class TtsManagerTest {
    @Test
    fun checkReconnectsAfterEngineFailureAndFindsNewlyInstalledVoices() = withTts { manager ->
        val initialCheck = async { manager.ensureReady() }
        val failedEngine = latestEngine()
        failedEngine.onInitListener.onInit(TextToSpeech.ERROR)

        assertTrue(initialCheck.await().isFailure)
        assertTrue(manager.state.value is TtsState.Error)
        assertTrue(failedEngine.isShutdown)

        ShadowTextToSpeech.addVoice(voice("english-online", network = true))
        ShadowTextToSpeech.addVoice(voice("english-download", installed = false))
        val missingCheck = async { manager.checkVoices() }
        val missingEngine = latestEngine()
        assertNotSame(failedEngine, missingEngine)
        missingEngine.onInitListener.onInit(TextToSpeech.SUCCESS)
        missingCheck.await()

        assertTrue(manager.state.value is TtsState.MissingLanguage)
        assertTrue(missingEngine.isShutdown)

        ShadowTextToSpeech.addVoice(voice("english-download"))
        val successfulCheck = async { manager.checkVoices() }
        val readyEngine = latestEngine()
        assertNotSame(missingEngine, readyEngine)
        readyEngine.onInitListener.onInit(TextToSpeech.SUCCESS)
        successfulCheck.await()

        val ready = manager.ensureReady().getOrThrow()
        assertEquals("english-download", ready.englishVoice.name)
        assertEquals(listOf("english-download"), ready.englishVoices.map { it.name })
        assertFalse(readyEngine.isShutdown)

        val recheck = async { manager.checkVoices() }
        val replacement = latestEngine()
        assertNotSame(readyEngine, replacement)
        assertTrue(readyEngine.isShutdown)
        replacement.onInitListener.onInit(TextToSpeech.SUCCESS)
        recheck.await()
        assertEquals(ready, manager.state.value)
    }

    @Test
    fun synthesisUsesRequestedOfflineVoiceAndPublishesOnlyCompletedAudio() = withTts { manager ->
        ShadowTextToSpeech.addVoice(voice("english-default", quality = Voice.QUALITY_HIGH))
        ShadowTextToSpeech.addVoice(voice("english-requested"))
        val initialCheck = async { manager.ensureReady() }
        val engine = latestEngine()
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        assertEquals("english-default", initialCheck.await().getOrThrow().englishVoice.name)

        val context = RuntimeEnvironment.getApplication()
        val output = File(context.cacheDir, "synthesized.wav")
        val partial = File(context.cacheDir, "synthesized.wav.part")
        val failing = async { manager.synthesize("test", Locale.US, "english-requested", 1f, output) }
        ControlledTtsShadow.clips.receive().fail(TextToSpeech.ERROR_NOT_INSTALLED_YET)
        val failure = failing.await()
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()?.message.orEmpty().contains("download"))
        assertFalse(output.exists())
        assertFalse(partial.exists())

        val succeeding = async { manager.synthesize("test", Locale.US, "english-requested", 1f, output) }
        ControlledTtsShadow.clips.receive().complete()
        succeeding.await().getOrThrow()
        assertEquals("english-requested", engine.currentVoice.name)
        assertTrue(output.isValidWav())
        assertFalse(partial.exists())
    }

    private fun withTts(test: suspend TestScope.(TtsManager) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manager = TtsManager(RuntimeEnvironment.getApplication(), StandardTestDispatcher(testScheduler)) {
            AppSettings()
        }
        try {
            test(manager)
        } finally {
            manager.shutdown()
            Dispatchers.resetMain()
        }
    }

    private fun TestScope.latestEngine(): ShadowTextToSpeech {
        runCurrent()
        return Shadow.extract(checkNotNull(ShadowTextToSpeech.getLastTextToSpeechInstance()))
    }

    private fun voice(
        name: String,
        network: Boolean = false,
        installed: Boolean = true,
        quality: Int = Voice.QUALITY_NORMAL
    ): Voice =
        Voice(
            name,
            Locale.UK,
            quality,
            Voice.LATENCY_NORMAL,
            network,
            if (installed) emptySet() else setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        )
}
