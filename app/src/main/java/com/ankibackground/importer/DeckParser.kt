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
    private val de1kFieldNames = listOf(
        "Sort Index", "Word", "Front of Card",
        "Irregular Forms 1", "Irregular Forms 2", "Irregular Forms 3", "Irregular Forms 4",
        "Definitions 1", "Definitions 2", "Definitions 3",
        "Example Sentence", "Translation", "word_audio", "sentence_audio"
    )
    private val kaishiFieldNames = listOf(
        "Word", "Word Audio", "Sentence", "Sentence Audio", "Explanation", "Explanation Audio"
    )
    private val legacyDe1kLayout = Layout(de1kFieldNames.withIndex().associate { it.value to it.index }, "de")

    data class Fields(
        val sortIndex: Int,
        val word: String,
        val front: String,
        val forms: List<String>,
        val definitions: List<String>,
        val example: String,
        val translation: String,
        val wordAudio: String?,
        val exampleAudio: String?,
        val explanationAudio: String? = null,
        val sourceLanguage: String = "de"
    )

    fun parse(flds: String, fallbackSortIndex: Int = 0): Fields =
        legacyDe1kLayout.parse(flds, fallbackSortIndex)

    internal fun legacyLayout(flds: String): Layout? =
        legacyDe1kLayout.takeIf { flds.count { it == FIELD_SEPARATOR } >= de1kFieldNames.lastIndex }

    internal fun layout(fieldOrdinals: Map<String, Int>): Layout? {
        fun hasFields(names: List<String>): Boolean {
            val positions = names.mapNotNull { fieldOrdinals[it]?.takeIf { position -> position >= 0 } }
            return positions.toSet().size == names.size
        }

        return when {
            hasFields(de1kFieldNames) -> Layout(fieldOrdinals, "de")
            hasFields(kaishiFieldNames) -> Layout(fieldOrdinals, "ja")
            else -> null
        }
    }

    internal class Layout(private val fieldOrdinals: Map<String, Int>, private val sourceLanguage: String) {
        fun parse(flds: String, fallbackSortIndex: Int): Fields {
            val parts = flds.split(FIELD_SEPARATOR)
            fun field(name: String): String = fieldOrdinals[name]?.let { parts.getOrNull(it) }.orEmpty()

            if (sourceLanguage == "ja") {
                val word = cleanText(field("Word"), inlineTagReplacement = "")
                val explanation = cleanText(field("Explanation"), inlineTagReplacement = "")
                return Fields(
                    sortIndex = fallbackSortIndex,
                    word = word,
                    front = word,
                    forms = emptyList(),
                    definitions = listOf(explanation).filter { it.isNotBlank() },
                    example = cleanText(field("Sentence"), inlineTagReplacement = ""),
                    translation = "",
                    wordAudio = extractSound(field("Word Audio")),
                    exampleAudio = extractSound(field("Sentence Audio")),
                    explanationAudio = extractSound(field("Explanation Audio")),
                    sourceLanguage = sourceLanguage
                )
            }

            val word = cleanText(field("Word"))
            return Fields(
                sortIndex = field("Sort Index").trim().toIntOrNull() ?: fallbackSortIndex,
                word = word,
                front = cleanText(field("Front of Card")).ifBlank { word },
                forms = (1..4).map { cleanText(field("Irregular Forms $it")) }.filter { it.isNotBlank() },
                definitions = (1..3)
                    .map { cleanDefinition(field("Definitions $it")) }
                    .filter { it.isNotBlank() },
                example = cleanText(field("Example Sentence")),
                translation = cleanText(field("Translation")),
                wordAudio = extractSound(field("word_audio")),
                exampleAudio = extractSound(field("sentence_audio"))
            )
        }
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

    fun cleanText(raw: String): String = cleanText(raw, inlineTagReplacement = " ")

    private fun cleanText(raw: String, inlineTagReplacement: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = soundRegex.replace(text, " ")
        text = text.replace(Regex("(?i)<br\\s*/?>"), " ")
        text = text.replace(Regex("(?i)</(div|p|li|ul|ol|h[1-6])>"), " ")
        text = tagRegex.replace(text, inlineTagReplacement)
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
