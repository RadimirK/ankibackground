package com.ankibackground.session

import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPreparer
import com.ankibackground.audio.TtsManager
import com.ankibackground.audio.TtsState
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.Side
import java.io.File
import java.util.Locale

internal interface SessionAudio {
    fun currentSignature(settings: AppSettings): String?

    fun filesForSide(card: CardEntity, side: Side, playExamples: Boolean): List<File>

    fun finishFile(manual: Boolean, ttsRate: Float): File?
}

internal class StoredSessionAudio(
    private val store: AudioAssetStore,
    private val tts: TtsManager
) : SessionAudio {
    override fun currentSignature(settings: AppSettings): String? =
        tts.studyAudioSignature(tts.state.value, settings)

    override fun filesForSide(card: CardEntity, side: Side, playExamples: Boolean): List<File> =
        when (side) {
            Side.QUESTION -> {
                val word = store.absolute(card.wordAudioPath)
                if (card.sourceLanguage == "ja") {
                    val sentence = store.absolute(card.exampleAudioPath)
                    when {
                        word == null -> listOfNotNull(sentence)
                        playExamples && sentence != word -> listOfNotNull(word, sentence)
                        else -> listOf(word)
                    }
                } else {
                    listOfNotNull(word ?: store.absolute(card.wordTtsPath))
                }
            }
            Side.ANSWER -> buildList {
                val explanation = store.absolute(card.explanationAudioPath)
                if (explanation != null) {
                    add(explanation)
                } else {
                    JsonCodec.list(card.answerAudioPathsJson).mapNotNullTo(this, store::absolute)
                }
                if (playExamples && card.sourceLanguage != "ja") {
                    val example = store.absolute(card.exampleAudioPath)
                        ?: store.absolute(card.exampleTtsPath)
                    if (example != null) add(example)
                }
            }
        }

    override fun finishFile(manual: Boolean, ttsRate: Float): File? {
        val ready = tts.state.value as? TtsState.Ready ?: return null
        val phrase = if (manual) AudioPreparer.ENDED_PHRASE else AudioPreparer.FINISH_PHRASE
        return tts.cachedFile(store, phrase, Locale.US, ready.englishVoice.name, ttsRate)
            .takeIf { it.isFile && it.length() > 0L }
    }
}
