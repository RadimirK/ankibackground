package com.ankibackground.audio

import android.app.Application
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.room.Room
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ControlledTtsShadow::class])
class AudioPreparerTest {
    @Test
    fun recordedReadinessAndMissingQuestionsDoNotRequireTts() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settings = SettingsRepository(context)
            val store = AudioAssetStore(context)
            val tts = TtsManager(context) { settings.current() }
            val sentence = File(store.mediaDir, "japanese-sentence.mp3").apply { writeText("sentence") }
            val explanation = File(store.mediaDir, "english-explanation.mp3").apply { writeText("explanation") }
            val recorded = card(1, "", "explanation").copy(
                deckId = 1,
                sourceLanguage = "ja",
                word = "失礼します",
                wordAudioPath = null,
                exampleAudioPath = store.relative(sentence),
                explanationAudioPath = store.relative(explanation),
                audioSignature = RECORDED_AUDIO_SIGNATURE
            )
            db.importDao().putDeck(DeckEntity(2, "DE1K", 1, null, importedAt = 1))
            db.importDao().putDeck(DeckEntity(1, "MvJ Kaishi", 2, null, importedAt = 2))
            db.cardDao().insert(card(3, "", "German deck definition").copy(deckId = 2))
            db.cardDao().insert(recorded)
            db.cardDao().insert(
                card(2, "", "another explanation").copy(
                    deckId = 1,
                    sourceLanguage = "ja",
                    word = "私",
                    explanationAudioPath = store.relative(explanation)
                )
            )

            val preparer = AudioPreparer(db, store, tts, settings, scope)
            preparer.start()
            val finished = withTimeout(10_000) { preparer.state.first { it.status == PrepStatus.FINISHED } }

            assertEquals(2, finished.total)
            assertEquals(1, finished.done)
            assertEquals(1, finished.failed)
            assertEquals(listOf("私: No Japanese question recording"), finished.errors)
            assertEquals(TtsState.Initializing, tts.state.value)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun pauseFinishesTheCurrentClipAndContinueReusesCompletedAudio() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            withTimeout(10_000) {
                val settings = SettingsRepository(context)
                val store = AudioAssetStore(context)
                val tts = TtsManager(context) { settings.current() }
                val english = Voice("test-en", Locale.US, 300, 300, false, emptySet())
                ShadowTextToSpeech.addVoice(english)
                val starting = async(start = CoroutineStart.UNDISPATCHED) { tts.ensureReady() }
                val engine = checkNotNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
                shadowOf(engine).onInitListener.onInit(TextToSpeech.SUCCESS)
                val ready = starting.await().getOrThrow()
                val signature = tts.audioSignature(ready, settings.current().ttsRate)

                val recording = File(store.mediaDir, "word.mp3").apply { writeText("word audio") }
                val wordAudio = store.relative(recording)
                val cards = db.cardDao()
                cards.insert(card(1, wordAudio, "future").copy(fsrsState = 2, due = Long.MAX_VALUE))
                cards.insert(card(2, wordAudio, "new"))
                val interruptedId = cards.insert(
                    card(3, wordAudio, "second due", "second due alternate").copy(fsrsState = 2, due = 2L)
                )
                val firstId = cards.insert(card(4, wordAudio, "first due").copy(fsrsState = 2, due = 1L))

                val preparer = AudioPreparer(db, store, tts, settings, scope)
                preparer.start()
                completeNext(AudioPreparer.FINISH_PHRASE)
                completeNext(AudioPreparer.ENDED_PHRASE)
                completeNext("first due")
                val inFlight = nextClip("second due")
                preparer.pause()
                assertEquals(PrepStatus.PAUSING, preparer.state.value.status)
                assertNull(cards.byId(interruptedId)?.audioSignature)

                inFlight.complete()
                val paused = preparer.state.first { it.status == PrepStatus.PAUSED }
                assertEquals(1, paused.done)
                assertEquals(4, paused.total)
                val previouslyPrepared = checkNotNull(cards.byId(firstId))
                assertEquals(signature, previouslyPrepared.audioSignature)
                assertNull(cards.byId(interruptedId)?.audioSignature)
                assertTrue(ControlledTtsShadow.clips.tryReceive().isFailure)

                preparer.start()
                preparer.start()
                completeNext("second due alternate")
                completeNext("new")
                completeNext("future")
                val finished = preparer.state.first { it.status == PrepStatus.FINISHED }
                assertEquals(4, finished.done)
                assertEquals(0, finished.failed)
                assertEquals(previouslyPrepared, cards.byId(firstId))
                assertTrue(cards.all().all { preparer.isPrepared(it, signature) })
            }
        } finally {
            scope.cancel()
            db.close()
            Dispatchers.resetMain()
        }
    }

    private suspend fun nextClip(expected: String): ControlledTtsShadow.Clip =
        ControlledTtsShadow.clips.receive().also { assertEquals(expected, it.text) }

    private suspend fun completeNext(expected: String) = nextClip(expected).complete()

    private fun card(sortIndex: Int, wordAudio: String, vararg definitions: String) = CardEntity(
        sourceKey = "test:$sortIndex",
        noteId = sortIndex.toLong(),
        ankiCardId = sortIndex.toLong(),
        guid = "test-$sortIndex",
        sortIndex = sortIndex,
        word = "Wort $sortIndex",
        front = "Wort $sortIndex",
        formsJson = "[]",
        definitionsJson = JsonCodec.encodeList(definitions.toList()),
        example = "",
        translation = "",
        wordAudioPath = wordAudio
    )
}

@Implements(TextToSpeech::class)
class ControlledTtsShadow : ShadowTextToSpeech() {
    @Implementation
    protected override fun synthesizeToFile(
        text: CharSequence,
        params: Bundle,
        output: File,
        utteranceId: String
    ): Int {
        clips.trySend(Clip(text.toString()) {
            output.writeText(text.toString())
            utteranceProgressListener.onDone(utteranceId)
        }).getOrThrow()
        return TextToSpeech.SUCCESS
    }

    data class Clip(val text: String, val complete: () -> Unit)

    companion object {
        val clips = Channel<Clip>(Channel.UNLIMITED)
    }
}
