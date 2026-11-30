package com.ankibackground.session

import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPart
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.audio.TtsManager
import com.ankibackground.audio.writeTestWav
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.Side
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun japaneseQuestionPlaysWordThenOptionalSentenceAndAnswerUsesTheRecording() {
        val word = media("japanese-word.mp3")
        val sentence = media("japanese-sentence.mp3")
        val explanation = media("explanation.mp3")
        val synthesized = media("synthesized.wav")
        val japanese = card.copy(
            sourceLanguage = "ja",
            wordAudioPath = store.relative(word),
            exampleAudioPath = store.relative(sentence),
            explanationAudioPath = store.relative(explanation),
            answerAudioPathsJson = JsonCodec.encodeList(listOf(store.relative(synthesized)))
        )

        assertEquals(CACHED_AUDIO_SIGNATURE, audio.currentSignature(AppSettings()))
        assertEquals(listOf(word, sentence), audio.filesForSide(japanese, Side.QUESTION, true))
        assertEquals(listOf(word), audio.filesForSide(japanese, Side.QUESTION, false))
        assertEquals(listOf(explanation), audio.filesForSide(japanese, Side.ANSWER, true))
        assertEquals(listOf(explanation), audio.filesForSide(japanese, Side.ANSWER, false))

        val withoutWord = japanese.copy(wordAudioPath = null)
        assertEquals(listOf(sentence), audio.filesForSide(withoutWord, Side.QUESTION, true))
        assertEquals(listOf(sentence), audio.filesForSide(withoutWord, Side.QUESTION, false))
        assertEquals(
            listOf(synthesized),
            audio.filesForSide(japanese.copy(explanationAudioPath = null), Side.ANSWER, true)
        )
    }

    @Test
    fun customOrderMovesAllAudioPartsAndKeepsDefinitionsTogether() {
        val word = media("word.wav")
        val example = media("sentence.wav")
        val firstAnswer = media("first.wav")
        val secondAnswer = media("second.wav")
        val withAudio = card.copy(
            wordTtsPath = store.relative(word),
            exampleTtsPath = store.relative(example),
            answerAudioPathsJson = JsonCodec.encodeList(listOf(store.relative(firstAnswer), store.relative(secondAnswer)))
        )
        val order = PlaybackOrder(
            question = listOf(AudioPart.EXAMPLE),
            answer = listOf(AudioPart.DEFINITIONS, AudioPart.WORD)
        )

        assertEquals(listOf(example), audio.filesForSide(withAudio, Side.QUESTION, false, order))
        assertEquals(listOf(firstAnswer, secondAnswer, word), audio.filesForSide(withAudio, Side.ANSWER, false, order))

        val definitionsFirst = order.move(Side.ANSWER, 0, Side.QUESTION, 0)
        assertEquals(
            listOf(firstAnswer, secondAnswer, example),
            audio.filesForSide(withAudio, Side.QUESTION, false, definitionsFirst)
        )
        assertEquals(listOf(word), audio.filesForSide(withAudio, Side.ANSWER, false, definitionsFirst))
    }

    @Test
    fun sentenceOnlyKaishiCardUsesTheSentenceInPlaceOfAMissingQuestionWord() {
        val sentence = media("japanese-sentence.mp3")
        val explanation = media("explanation.mp3")
        val sentenceOnly = card.copy(
            sourceLanguage = "ja",
            exampleAudioPath = store.relative(sentence),
            explanationAudioPath = store.relative(explanation)
        )
        val sentenceOnAnswer = PlaybackOrder.defaultFor("de")

        assertEquals(listOf(sentence), audio.filesForSide(sentenceOnly, Side.QUESTION, false, sentenceOnAnswer))
        assertEquals(listOf(explanation), audio.filesForSide(sentenceOnly, Side.ANSWER, false, sentenceOnAnswer))

        val reverseOrder = PlaybackOrder(
            question = listOf(AudioPart.DEFINITIONS),
            answer = listOf(AudioPart.EXAMPLE, AudioPart.WORD)
        )
        assertEquals(listOf(explanation), audio.filesForSide(sentenceOnly, Side.QUESTION, false, reverseOrder))
        assertEquals(listOf(sentence), audio.filesForSide(sentenceOnly, Side.ANSWER, false, reverseOrder))
    }

    @Test
    fun finishPhraseRequiresAReadyTtsEngine() {
        assertNull(audio.finishFile(manual = false, ttsRate = 1.0f))
        assertNull(audio.finishFile(manual = true, ttsRate = 1.0f))
    }

    @Test
    fun silentCustomSideFallsBackToTheDefaultAudioForThatSide() {
        val sentence = media("japanese-sentence.mp3")
        val explanation = media("explanation.mp3")
        val sentenceOnly = card.copy(
            sourceLanguage = "ja",
            exampleAudioPath = store.relative(sentence),
            explanationAudioPath = store.relative(explanation)
        )
        val order = PlaybackOrder(
            question = listOf(AudioPart.EXAMPLE, AudioPart.DEFINITIONS),
            answer = listOf(AudioPart.WORD)
        )

        assertEquals(listOf(sentence, explanation), audio.filesForSide(sentenceOnly, Side.QUESTION, false, order))
        assertEquals(listOf(explanation), audio.filesForSide(sentenceOnly, Side.ANSWER, false, order))

        val exampleOnAnswer = PlaybackOrder(
            question = listOf(AudioPart.WORD, AudioPart.DEFINITIONS),
            answer = listOf(AudioPart.EXAMPLE)
        )
        assertEquals(listOf(explanation), audio.filesForSide(sentenceOnly, Side.QUESTION, false, exampleOnAnswer))
        assertEquals(listOf(sentence), audio.filesForSide(sentenceOnly, Side.ANSWER, false, exampleOnAnswer))
    }

    @Test
    fun previousSynthesisWorksWithoutTtsOnlyWhenTheReferencedWavIsValid() = runBlocking {
        val word = media("word.mp3")
        val answer = media("previous-voice-answer.wav")
        val cached = card.copy(
            wordAudioPath = store.relative(word),
            answerAudioPathsJson = JsonCodec.encodeList(listOf(store.relative(answer))),
            audioSignature = "previous-voice"
        )
        val signature = audio.currentSignature(AppSettings())
        assertTrue(audio.isReady(cached, signature))
        assertEquals(listOf(answer), audio.filesForSide(cached, Side.ANSWER, false))

        answer.writeText("interrupted WAV")
        assertFalse(audio.isReady(cached, signature))
        assertEquals(emptyList<File>(), audio.filesForSide(cached, Side.ANSWER, false))
    }

    private fun media(name: String): File = File(store.mediaDir, name).apply {
        if (extension == "wav") writeTestWav() else writeBytes(byteArrayOf(1))
    }
}
