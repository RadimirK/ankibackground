package com.ankibackground.data

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppDatabaseMigrationTest {
    @Test
    fun upgradeFromReleasedVersionPreservesCustomDeckSettings() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "upgrade-from-105.db"
        val schema = checkNotNull(javaClass.getResourceAsStream("/com.ankibackground.data.AppDatabase/3.json"))
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, 0, null).use { legacy ->
                createLegacySchema(legacy, schema)
                legacy.execSQL(
                    "INSERT INTO decks (id,name,cardCount,importedAt,selectedAt,dailyNewLimit,desiredRetentionPercent,fsrsWeights,playbackOrder) " +
                        "VALUES (7,'German',0,12,16,8,88,'weights','custom order')"
                )
                legacy.version = 3
            }
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_3_4).build()
            try {
                val deck = requireNotNull(db.importDao().getActiveDeck())
                assertEquals(8, deck.dailyNewLimit)
                assertEquals(88, deck.desiredRetentionPercent)
                assertEquals("weights", deck.fsrsWeights)
                assertEquals("custom order", deck.playbackOrder)
                assertEquals(20, deck.learnAheadMinutes)
                assertEquals("REVIEWS_FIRST", deck.newCardOrder)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun migrationPreservesSchedulingAndPreparedAudio() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val databaseName = "migration-test.db"
        val schema = checkNotNull(javaClass.getResourceAsStream("/com.ankibackground.data.AppDatabase/1.json"))
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }

        context.deleteDatabase(databaseName)
        try {
            context.openOrCreateDatabase(databaseName, 0, null).use { legacy ->
                createLegacySchema(legacy, schema)
                legacy.execSQL(
                    """
                    INSERT INTO cards (
                        id, deckId, sourceKey, noteId, ankiCardId, guid, sortIndex, word, front,
                        formsJson, definitionsJson, example, translation, wordAudioPath,
                        answerAudioPathsJson, audioSignature, audioPreparedAt, fsrsState,
                        stability, difficulty, due, lastReview, reps, lapses, introducedOn, updatedAt
                    ) VALUES (
                        42, 1, 'guid:0', 2, 3, 'guid', 0, 'Wort', 'Wort', '[]', '["word"]',
                        '', '', 'media/word.mp3', '["tts/word.wav"]', 'old-voice', 105, 2,
                        10.0, 5.0, 200, 101, 3, 1, '2026-01-01', 102
                    )
                    """.trimIndent()
                )
                legacy.execSQL("INSERT INTO decks VALUES (1, 'German', 1, 'german.apkg', 100)")
                legacy.execSQL(
                    "INSERT INTO reviews VALUES ('presentation', 42, 'guid:0', 100, 101, 3, 0, " +
                        "'2026-01-01', 2, 2, 9.0, 10.0, 5.0, 5.0, 101, 200)"
                )
                legacy.version = 1
            }

            val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
            try {
                val cards = db.cardDao()
                val migrated = checkNotNull(QueuePolicy.next(cards, 200, 0, "old-voice"))
                assertEquals(42L, migrated.id)
                assertEquals(2, migrated.fsrsState)
                assertEquals(10.0, migrated.stability)
                assertEquals(5.0, migrated.difficulty)
                assertEquals(200L, migrated.due)
                assertEquals(101L, migrated.lastReview)
                assertEquals(3, migrated.reps)
                assertEquals(1, migrated.lapses)
                assertEquals("2026-01-01", migrated.introducedOn)
                assertEquals("media/word.mp3", migrated.wordAudioPath)
                assertEquals("[\"tts/word.wav\"]", migrated.answerAudioPathsJson)
                assertEquals(105L, migrated.audioPreparedAt)
                assertEquals("de", migrated.sourceLanguage)
                assertNull(migrated.explanationAudioPath)
                assertEquals(42L, db.reviewDao().byPresentation("presentation")?.cardId)
                assertEquals(DeckEntity(1, "German", 1, "german.apkg", 100), db.importDao().getActiveDeck())
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migrationFromVersionTwoPreservesSelectedDeckAndUsesDefaultStudySettings() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val databaseName = "migration-v2-test.db"
        val schema = checkNotNull(javaClass.getResourceAsStream("/com.ankibackground.data.AppDatabase/2.json"))
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }

        context.deleteDatabase(databaseName)
        try {
            context.openOrCreateDatabase(databaseName, 0, null).use { legacy ->
                createLegacySchema(legacy, schema)
                legacy.execSQL("INSERT INTO decks VALUES (1, 'German', 1, 'german.apkg', 100, 300)")
                legacy.execSQL("INSERT INTO decks VALUES (2, 'Japanese', 1, 'japanese.apkg', 200, 0)")
                legacy.version = 2
            }
            val db = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()
            try {
                val decks = db.importDao()
                assertEquals(DeckEntity(1, "German", 1, "german.apkg", 100, 300), decks.getActiveDeck())
                decks.setStudySettings(2, dailyNewLimit = 0, desiredRetentionPercent = 95)
                assertEquals(0, decks.deckById(2)?.dailyNewLimit)
                assertEquals(95, decks.deckById(2)?.desiredRetentionPercent)
                assertNull(decks.deckById(1)?.dailyNewLimit)
                assertEquals(90, decks.deckById(1)?.desiredRetentionPercent)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun selectingDeckChangesStatsAndQueueWhileKeepingOtherCards() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val cards = db.cardDao()
            val decks = db.importDao()
            val day = "2026-01-01"
            val now = StudyDay.startsAt(LocalDate.parse(day)) + 100
            val first = CardEntity(
                deckId = 1,
                sourceKey = "german:0",
                noteId = 2,
                ankiCardId = 3,
                guid = "german",
                sortIndex = 0,
                word = "Wort",
                front = "Wort",
                formsJson = "[]",
                definitionsJson = "[]",
                example = "",
                translation = "",
                fsrsState = 2,
                introducedOn = day,
                due = 90,
                audioSignature = "old-voice"
            )
            val germanCardId = cards.insert(first)
            val japaneseCardId = cards.insert(
                first.copy(
                    deckId = 2,
                    sourceKey = "japanese:0",
                    guid = "japanese",
                    word = "ことば",
                    front = "ことば",
                    sourceLanguage = "ja",
                    wordAudioPath = "media/japanese.mp3",
                    explanationAudioPath = "media/explanation.mp3",
                    fsrsState = 0,
                    due = 0,
                    introducedOn = null,
                    audioSignature = RECORDED_AUDIO_SIGNATURE
                )
            )
            decks.putDeck(DeckEntity(1, "German", 1, null, 100))
            decks.putDeck(DeckEntity(2, "Japanese", 1, null, 200))

            assertEquals(japaneseCardId, QueuePolicy.next(cards, now, 1, null)?.id)
            assertNull(QueuePolicy.next(cards, now, 0, "old-voice"))
            assertEquals(StudyCounts(1, 0, 1, 0, 1, 0, 1), QueuePolicy.observeStudyCounts(cards, now, null).first())
            assertEquals(listOf(japaneseCardId), cards.allForActiveDeck().map { it.id })
            assertEquals(
                StudyCounts(1, 1, 0, 1, 1, 1, 0),
                QueuePolicy.observeStudyCounts(cards, now, "old-voice", deckId = 1).first()
            )

            decks.selectDeck(1, selectedAt = 200)
            assertEquals(listOf(1L, 2L), decks.observeDecks().first().map { it.id })
            assertNull(QueuePolicy.next(cards, now, 1, null))
            assertEquals(germanCardId, QueuePolicy.next(cards, now, 0, "old-voice")?.id)
            assertEquals(
                StudyCounts(1, 1, 0, 1, 1, 1, 0),
                QueuePolicy.observeStudyCounts(cards, now, "old-voice").first()
            )
            assertEquals(2, cards.count())
            assertEquals(1, cards.countForDeck(2))
        } finally {
            db.close()
        }
    }

    private fun createLegacySchema(database: SQLiteDatabase, schema: JSONObject) {
        val tables = schema.getJSONArray("entities")
        for (i in 0 until tables.length()) {
            val table = tables.getJSONObject(i)
            val tableName = table.getString("tableName")
            database.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
            val indices = table.getJSONArray("indices")
            for (j in 0 until indices.length()) {
                database.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName))
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) database.execSQL(setup.getString(i))
    }
}
