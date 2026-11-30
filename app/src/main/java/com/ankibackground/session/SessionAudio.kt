package com.ankibackground.session

import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPart
import com.ankibackground.audio.AudioPreparer
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.audio.TtsManager
import com.ankibackground.audio.TtsState
import com.ankibackground.audio.isCardAudioReady
import com.ankibackground.audio.isValidWav
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.Side
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal interface SessionAudio {
    fun currentSignature(settings: AppSettings): String?

    suspend fun isReady(card: CardEntity, signature: String?): Boolean = true

    fun filesForSide(
        card: CardEntity,
        side: Side,
        playExamples: Boolean,
        order: PlaybackOrder? = null
    ): List<File>

    fun finishFile(manual: Boolean, ttsRate: Float): File?
}

internal class StoredSessionAudio(
    private val store: AudioAssetStore,
    private val tts: TtsManager
) : SessionAudio {
    override fun currentSignature(settings: AppSettings): String? =
        tts.studyAudioSignature(tts.state.value, settings)

    override suspend fun isReady(card: CardEntity, signature: String?): Boolean =
        withContext(Dispatchers.IO) { store.isCardAudioReady(card, signature) }

    override fun filesForSide(
        card: CardEntity,
        side: Side,
        playExamples: Boolean,
        order: PlaybackOrder?
    ): List<File> {
        val files = resolveFiles(card, side, playExamples, order)
        return if (files.isEmpty() && order != null) resolveFiles(card, side, playExamples, null)
        else files
    }

    private fun resolveFiles(
        card: CardEntity,
        side: Side,
        playExamples: Boolean,
        order: PlaybackOrder?
    ): List<File> {
        val playback = order ?: PlaybackOrder.defaultFor(card.sourceLanguage)
        val includeExample = order != null || playExamples
        val japanese = card.sourceLanguage == "ja"
        val word = recording(card.wordAudioPath, card.wordTtsPath.takeUnless { japanese })
        val example = recording(card.exampleAudioPath, card.exampleTtsPath.takeUnless { japanese })
        val definitions by lazy {
            store.absolute(card.explanationAudioPath)?.let(::listOf)
                ?: JsonCodec.list(card.answerAudioPathsJson).mapNotNull(store::generated)
        }

        // The sentence stands in for a missing Kaishi question word if it would otherwise be absent.
        val sentenceAsQuestionWord = japanese && word == null && AudioPart.WORD in playback.question &&
            (!includeExample || AudioPart.EXAMPLE !in playback.question) &&
            (AudioPart.DEFINITIONS !in playback.question || definitions.isEmpty())

        return buildList {
            var prompt: File? = null
            fun addPrompt(file: File?) {
                if (file != null && file != prompt) {
                    add(file)
                    prompt = file
                }
            }

            for (part in playback.parts(side)) {
                when (part) {
                    AudioPart.WORD -> addPrompt(
                        word ?: example.takeIf { side == Side.QUESTION && sentenceAsQuestionWord }
                    )
                    AudioPart.EXAMPLE -> addPrompt(example.takeIf { includeExample && !sentenceAsQuestionWord })
                    AudioPart.DEFINITIONS -> addAll(definitions)
                }
            }
        }
    }

    private fun recording(importedPath: String?, fallbackPath: String?): File? =
        store.absolute(importedPath) ?: store.generated(fallbackPath)

    override fun finishFile(manual: Boolean, ttsRate: Float): File? {
        val phrase = if (manual) AudioPreparer.ENDED_PHRASE else AudioPreparer.FINISH_PHRASE
        val ready = tts.state.value as? TtsState.Ready ?: return store.savedFinishAudio(phrase)
        return tts.cachedFile(store, phrase, Locale.US, ready.englishVoice.name, ttsRate)
            .takeIf(File::isValidWav)
    }
}
