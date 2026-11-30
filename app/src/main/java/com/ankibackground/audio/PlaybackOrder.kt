package com.ankibackground.audio

import com.ankibackground.data.Side
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class AudioPart { WORD, DEFINITIONS, EXAMPLE }

@Serializable
internal data class PlaybackOrder(val question: List<AudioPart>, val answer: List<AudioPart>) {
    init {
        require(question.isNotEmpty() && answer.isNotEmpty())
        val parts = question + answer
        require(parts.size == AudioPart.entries.size && parts.toSet() == AudioPart.entries.toSet())
    }

    fun parts(side: Side): List<AudioPart> = if (side == Side.QUESTION) question else answer

    fun move(fromSide: Side, fromIndex: Int, toSide: Side, toIndex: Int): PlaybackOrder {
        val question = question.toMutableList()
        val answer = answer.toMutableList()
        val origin = if (fromSide == Side.QUESTION) question else answer
        val target = if (toSide == Side.QUESTION) question else answer
        target.add(toIndex, origin.removeAt(fromIndex))
        return PlaybackOrder(question, answer)
    }

    fun encode(): String = Json.encodeToString(this)

    companion object {
        private val kaishi = PlaybackOrder(
            listOf(AudioPart.WORD, AudioPart.EXAMPLE),
            listOf(AudioPart.DEFINITIONS)
        )
        private val de1k = PlaybackOrder(
            listOf(AudioPart.WORD),
            listOf(AudioPart.DEFINITIONS, AudioPart.EXAMPLE)
        )

        fun defaultFor(sourceLanguage: String): PlaybackOrder = if (sourceLanguage == "ja") kaishi else de1k

        fun decode(raw: String?): PlaybackOrder? = raw?.let {
            runCatching { Json.decodeFromString<PlaybackOrder>(it) }.getOrNull()
        }
    }
}
