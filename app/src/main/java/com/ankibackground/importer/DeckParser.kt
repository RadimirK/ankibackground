package com.ankibackground.importer

import java.util.Locale

/**
 * Pure parsing helpers for Anki fields. Kept free of Android APIs so they can be unit tested.
 */
object DeckParser {
    const val FIELD_SEPARATOR = '\u001f'

    private val soundRegex = Regex("\\[sound:([^\\]]+)]")
    private val tagRegex = Regex("<[^>]*>")
    private val posPrefixRegex = Regex("^([A-Za-z][A-Za-z ]{1,24}):\\s*")
    private val whitespaceRegex = Regex("\\s+")

    data class Fields(
        val sortIndex: Int,
        val word: String,
        val front: String,
        val forms: List<String>,
        val definitions: List<String>,
        val example: String,
        val translation: String,
        val wordAudio: String?,
        val exampleAudio: String?
    )

    fun parse(flds: String, fallbackSortIndex: Int = 0): Fields {
        val parts = flds.split(FIELD_SEPARATOR)
        fun field(index: Int): String = parts.getOrNull(index).orEmpty()

        val sortIndex = field(0).trim().toIntOrNull() ?: fallbackSortIndex
        val word = cleanText(field(1))
        val front = cleanText(field(2)).ifBlank { word }
        val forms = (3..6).map { cleanText(field(it)) }.filter { it.isNotBlank() }
        val definitions = (7..9)
            .map { cleanDefinition(field(it)) }
            .filter { it.isNotBlank() }
        val example = cleanText(field(10))
        val translation = cleanText(field(11))
        return Fields(
            sortIndex = sortIndex,
            word = word,
            front = front,
            forms = forms,
            definitions = definitions,
            example = example,
            translation = translation,
            wordAudio = extractSound(field(12)),
            exampleAudio = extractSound(field(13))
        )
    }

    fun extractSound(raw: String): String? {
        val match = soundRegex.find(raw) ?: return null
        return match.groupValues[1].trim().ifBlank { null }
    }

    fun cleanDefinition(raw: String): String {
        val cleaned = cleanText(raw)
        if (cleaned.isBlank()) return ""
        val match = posPrefixRegex.find(cleaned) ?: return cleaned
        val withoutPos = cleaned.substring(match.range.last + 1).trim()
        return withoutPos.ifBlank { cleaned }
    }

    fun cleanText(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = soundRegex.replace(text, " ")
        text = text.replace(Regex("(?i)<br\\s*/?>"), " ")
        text = text.replace(Regex("(?i)</(div|p|li|ul|ol|h[1-6])>"), " ")
        text = tagRegex.replace(text, " ")
        text = decodeEntities(text)
        text = text.replace('\u00a0', ' ')
        return whitespaceRegex.replace(text, " ").trim()
    }

    fun decodeEntities(raw: String): String {
        var text = raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .replace("&hellip;", "…")
        text = Regex("&#(\\d+);").replace(text) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null) String(Character.toChars(code)) else match.value
        }
        text = Regex("&#[xX]([0-9a-fA-F]+);").replace(text) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null) String(Character.toChars(code)) else match.value
        }
        return text
    }

    fun normalizedWordForDisplay(word: String): String = word.trim().lowercase(Locale.ROOT)
}
