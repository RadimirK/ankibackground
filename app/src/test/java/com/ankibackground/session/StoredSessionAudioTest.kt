package com.ankibackground.session

import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.TtsManager
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoredSessionAudioTest {
    private lateinit var store: AudioAssetStore
    private lateinit var audio: StoredSessionAudio
    private val card = CardEntity(
        sourceKey = "test:0",
        noteId = 1L,
        ankiCardId = 1L,
        guid = "test",
        sortIndex = 0,
        word = "Wort",
        front = "Wort",
        formsJson = "[]",
        definitionsJson = "[]",
        example = "",
        translation = ""
    )

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        store = AudioAssetStore(context)
        audio = StoredSessionAudio(store, TtsManager(context) { AppSettings() })
    }

    @Test
    fun questionPrefersImportedAudioAndFallsBackToTts() {
        val imported = media("word.mp3")
        val synthesized = media("word.wav")
        val cardWithAudio = card.copy(
            wordAudioPath = store.relative(imported),
            wordTtsPath = store.relative(synthesized)
        )

        assertEquals(listOf(imported), audio.filesForSide(cardWithAudio, Side.QUESTION, true))
        val cardWithMissingMedia = cardWithAudio.copy(wordAudioPath = "media/missing.mp3")
        assertEquals(listOf(synthesized), audio.filesForSide(cardWithMissingMedia, Side.QUESTION, true))
    }

    @Test
    fun answerKeepsPathOrderAndAppendsAnExampleOnlyWhenEnabled() {
        val firstAnswer = media("first.wav")
        val secondAnswer = media("second.wav")
        val imported = media("example.mp3")
        val synthesized = media("example.wav")
        val cardWithAudio = card.copy(
            answerAudioPathsJson = JsonCodec.encodeList(
                listOf(store.relative(firstAnswer), "media/missing.wav", store.relative(secondAnswer))
            ),
            exampleAudioPath = store.relative(imported),
            exampleTtsPath = store.relative(synthesized)
        )
        val answers = listOf(firstAnswer, secondAnswer)

        assertEquals(answers, audio.filesForSide(cardWithAudio, Side.ANSWER, false))
        assertEquals(answers + imported, audio.filesForSide(cardWithAudio, Side.ANSWER, true))
        val cardWithMissingMedia = cardWithAudio.copy(exampleAudioPath = "media/missing.mp3")
        assertEquals(answers + synthesized, audio.filesForSide(cardWithMissingMedia, Side.ANSWER, true))
    }

    @Test
    fun finishPhraseRequiresAReadyTtsEngine() {
        assertNull(audio.finishFile(manual = false, ttsRate = 1.0f))
        assertNull(audio.finishFile(manual = true, ttsRate = 1.0f))
    }

    private fun media(name: String): File = File(store.mediaDir, name).apply {
        writeBytes(byteArrayOf(1))
    }
}
