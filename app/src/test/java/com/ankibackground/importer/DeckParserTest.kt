package com.ankibackground.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeckParserTest {
    private val sample = listOf(
        "1",
        "haben",
        "haben",
        "hat",
        "hatte",
        "hätte",
        "",
        "Verb: to have",
        "",
        "",
        "Ich habe kein Geld mehr für Pommes.",
        "I have no more money for fries.",
        "[sound:DE1K_haben_word.mp3]",
        "[sound:DE1K_haben_sentence.mp3]",
        ""
    ).joinToString("\u001f")

    @Test
    fun parsesDeckFieldsInOrder() {
        val fields = DeckParser.parse(sample)
        assertEquals(1, fields.sortIndex)
        assertEquals("haben", fields.word)
        assertEquals(listOf("hat", "hatte", "hätte"), fields.forms)
        assertEquals(listOf("to have"), fields.definitions)
        assertEquals("Ich habe kein Geld mehr für Pommes.", fields.example)
        assertEquals("I have no more money for fries.", fields.translation)
        assertEquals("DE1K_haben_word.mp3", fields.wordAudio)
        assertEquals("DE1K_haben_sentence.mp3", fields.exampleAudio)
    }

    @Test
    fun keepsMultipleDefinitionsInSourceOrderAndRemovesPartOfSpeech() {
        val raw = listOf(
            "3", "werden", "werden", "wird", "wurde", "geworden", "",
            "Verb: to become",
            "Verb: to be going to, will",
            "",
            "Diese Grammatikregeln werden mir langsam zu kompliziert.",
            "These grammar rules are slowly becoming too complicated for me.",
            "[sound:a.mp3]", "[sound:b.mp3]", ""
        ).joinToString("\u001f")
        val fields = DeckParser.parse(raw)
        assertEquals(
            listOf("to become", "to be going to, will"),
            fields.definitions
        )
    }

    @Test
    fun stripsMarkupAndDecodesEntities() {
        val raw = listOf(
            "4", "<b>Haus</b>", "Haus", "", "", "", "",
            "<div>Noun: house &amp; home</div>",
            "<ul><li>Adjective: domestic</li></ul>",
            "",
            "Das <i>Haus</i> ist groß.<br>Wir gehen nach Hause.",
            "The house is big. We go home.",
            "[sound:x.mp3]", "", ""
        ).joinToString("\u001f")
        val fields = DeckParser.parse(raw)
        assertEquals("Haus", fields.word)
        assertEquals(listOf("house & home", "domestic"), fields.definitions)
        assertEquals("Das Haus ist groß. Wir gehen nach Hause.", fields.example)
    }

    @Test
    fun soundExtractionAndMissingAudio() {
        assertEquals("file name.mp3", DeckParser.extractSound("[sound:file name.mp3]"))
        assertNull(DeckParser.extractSound(""))
        assertNull(DeckParser.extractSound("<div>no sound</div>"))
    }

    @Test
    fun fallbackSortIndexAndEmptyFields() {
        val raw = listOf("", "  ", "", "", "", "", "", "", "", "", "", "", "", "", "")
            .joinToString("\u001f")
        val fields = DeckParser.parse(raw, fallbackSortIndex = 42)
        assertEquals(42, fields.sortIndex)
        assertEquals("", fields.word)
        assertEquals(emptyList<String>(), fields.definitions)
    }

    @Test
    fun parsesReorderedKaishiFieldsByOrdinal() {
        val layout = checkNotNull(DeckParser.layout(mapOf(
            "Word" to 3,
            "Word Audio" to 1,
            "Sentence" to 5,
            "Sentence Audio" to 0,
            "Explanation" to 2,
            "Explanation Audio" to 6,
            "Image" to 4
        )))
        val raw = listOf(
            "[sound:sentence.mp3]",
            "[sound:私.mp3]",
            "Note: a speaker refers to themselves.",
            "私",
            "<img src=\"image.webp\">",
            "<b>私</b>はアンです。<br>どうぞよろしく。",
            "[sound:explanation.mp3]"
        ).joinToString(DeckParser.FIELD_SEPARATOR.toString())

        val fields = layout.parse(raw, fallbackSortIndex = 42)

        assertEquals(42, fields.sortIndex)
        assertEquals("ja", fields.sourceLanguage)
        assertEquals("私", fields.word)
        assertEquals("私", fields.front)
        assertEquals("私はアンです。 どうぞよろしく。", fields.example)
        assertEquals(listOf("Note: a speaker refers to themselves."), fields.definitions)
        assertEquals(emptyList<String>(), fields.forms)
        assertEquals("", fields.translation)
        assertEquals("私.mp3", fields.wordAudio)
        assertEquals("sentence.mp3", fields.exampleAudio)
        assertEquals("explanation.mp3", fields.explanationAudio)
    }

    @Test
    fun rejectsUnsupportedNoteLayouts() {
        assertNull(DeckParser.layout(mapOf("Front" to 0, "Back" to 1)))
        assertNull(DeckParser.legacyLayout("Basic front\u001fBasic back"))
    }
}
