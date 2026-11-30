package com.ankibackground.audio

import com.ankibackground.data.CACHED_AUDIO_SIGNATURE
import com.ankibackground.data.CardEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE

internal fun AudioAssetStore.hasRecordedQuestion(card: CardEntity): Boolean =
    exists(card.wordAudioPath) || (card.sourceLanguage == "ja" && exists(card.exampleAudioPath))

internal fun AudioAssetStore.isCardAudioReady(card: CardEntity, signature: String?): Boolean {
    val hasRecordedAnswer = exists(card.explanationAudioPath)
    if (card.audioSignature == RECORDED_AUDIO_SIGNATURE) {
        return hasRecordedAnswer && hasRecordedQuestion(card)
    }
    if (signature == null || card.audioSignature == null) return false
    if (signature != CACHED_AUDIO_SIGNATURE && card.audioSignature != signature) return false
    if (!hasRecordedAnswer) {
        val answers = JsonCodec.list(card.answerAudioPathsJson)
        if (answers.isEmpty() || answers.any { generated(it) == null }) return false
    }
    if (card.sourceLanguage == "ja") return hasRecordedQuestion(card)
    val wordOk = exists(card.wordAudioPath) || generated(card.wordTtsPath) != null
    val exampleOk = card.example.isBlank() ||
        exists(card.exampleAudioPath) || generated(card.exampleTtsPath) != null
    return wordOk && exampleOk
}

internal fun CardEntity.audioPaths(): List<String> =
    listOfNotNull(wordAudioPath, exampleAudioPath, explanationAudioPath, wordTtsPath, exampleTtsPath) +
        JsonCodec.list(answerAudioPathsJson)
