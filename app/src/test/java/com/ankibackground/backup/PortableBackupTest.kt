package com.ankibackground.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.writeTestWav
import com.ankibackground.audio.isCardAudioReady
import com.ankibackground.data.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PortableBackupTest {
    @Test
    fun restoresFrozenVersion106Backup() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val target = object : ContextWrapper(app) {
            override fun getFilesDir(): File = File(app.cacheDir, "restore-version-106").apply { mkdirs() }
        }
        val store = AudioAssetStore(target)
        val settings = SettingsRepository(app)
        val before = settings.current()
        try {
            Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().useDatabase { db ->
                // Exported by the 1.0.6 release (eff8655) with generated speech included.
                val fixture = requireNotNull(javaClass.getResourceAsStream("/backup/portable-1.0.6.zip"))
                fixture.use { PortableBackup(target, db, store, settings).restore(it) }

                val german = DeckEntity(
                    id = 31,
                    name = "German Basics",
                    cardCount = 1,
                    archiveName = "german.apkg",
                    importedAt = 1704150000000,
                    selectedAt = 1704409200000,
                    dailyNewLimit = 7,
                    desiredRetentionPercent = 95,
                    learningSteps = "2 11",
                    relearningSteps = "5",
                    learnAheadMinutes = 5,
                    newCardOrder = "MIXED"
                )
                val japanese = DeckEntity(42, "Japanese Basics", 1, "japanese.apkg", 1704236400000)
                assertEquals(listOf(german, japanese), db.importDao().allDecks())
                assertEquals(german, db.importDao().getActiveDeck())

                val reviewed = db.cardDao().allForDeck(german.id).single()
                assertEquals(101L, reviewed.id)
                assertEquals("de-hello:0", reviewed.sourceKey)
                assertEquals("hallo", reviewed.word)
                assertEquals(2, reviewed.fsrsState)
                assertEquals(8.2956, reviewed.stability)
                assertEquals(1.0, reviewed.difficulty)
                assertEquals(1704513600000L, reviewed.due)
                assertEquals(1704283202000L, reviewed.lastReview)
                assertEquals(1, reviewed.reps)
                assertEquals("2024-01-03", reviewed.introducedOn)

                val suspended = db.cardDao().allForDeck(japanese.id).single()
                assertEquals(102L, suspended.id)
                assertEquals("猫", suspended.word)
                assertEquals("ja", suspended.sourceLanguage)
                assertTrue(suspended.isNew)
                assertTrue(suspended.suspended)

                val expectedReview = ReviewEntity(
                    presentationId = "golden-106-review",
                    cardId = reviewed.id,
                    cardSourceKey = reviewed.sourceKey,
                    presentedAt = 1704283200000,
                    ratedAt = 1704283202000,
                    rating = 4,
                    wasNew = true,
                    studyDay = "2024-01-03",
                    stateBefore = 0,
                    stateAfter = 2,
                    stabilityBefore = null,
                    stabilityAfter = 8.2956,
                    difficultyBefore = null,
                    difficultyAfter = 1.0,
                    dueBefore = 0,
                    dueAfter = 1704513600000,
                    scheduleBeforeJson = """{"step":null,"lastReview":null,"reps":0,"lapses":0,"introducedOn":null,"updatedAt":1704150000000}"""
                )
                assertEquals(listOf(expectedReview), db.reviewDao().backupBatch(Long.MIN_VALUE))

                val recordedHash = "63dabe08fc272f962d3d5740d154c0b588f3e7e28993023db46afce651eceb8e"
                assertEquals("media-sha256/$recordedHash.wav", reviewed.wordAudioPath)
                val recorded = requireNotNull(store.absolute(reviewed.wordAudioPath))
                assertEquals(recordedHash, recorded.sha256())
                assertEquals("""["tts/golden-answer.wav"]""", reviewed.answerAudioPathsJson)
                val generated = requireNotNull(store.generated("tts/golden-answer.wav"))
                assertEquals("b38c82f7300429d10e7c6783fe3db2d220c585b19ed50879e8314d1f3f730d01", generated.sha256())
                assertTrue(store.isCardAudioReady(reviewed, "golden-de-voice"))

                assertEquals(
                    AppSettings(
                        dailyNewLimit = 17,
                        playExamples = false,
                        ttsVoice = "de-DE-fixture",
                        ttsRate = 1.25f,
                        sideButtonsEnabled = true,
                        volumePercent = 42,
                        volumeKeys = VolumeKeyBindings(
                            upPress = VolumeKeyAction.GOOD,
                            downPress = VolumeKeyAction.HARD,
                            upHold = VolumeKeyAction.PAUSE,
                            downHold = VolumeKeyAction.EASY
                        ),
                        fourRatingsEnabled = true
                    ),
                    settings.current()
                )
                assertNull(db.importDao().pendingSettings())
            }
        } finally {
            settings.restore(before)
        }
    }

    @Test
    fun restoreIntoEmptyInstallWithAndWithoutGeneratedSpeechAndRollbackDamagedArchive() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        fun install(name: String): Context = object : ContextWrapper(app) {
            override fun getFilesDir(): File = File(app.cacheDir, name).also { it.mkdirs() }
        }
        val original = install("source")
        val settings = SettingsRepository(app)
        val before = settings.current()
        val preferences = before.copy(dailyNewLimit = 12, fourRatingsEnabled = true)
        val deck = DeckEntity(7, "Kaishi", 1, null, 1, learnAheadMinutes = 0)
        val card = CardEntity(id = 9, deckId = 7, sourceKey = "g:0", noteId = 22, ankiCardId = 32,
            guid = "g", sortIndex = 0, word = "word", front = "front", formsJson = "[]",
            definitionsJson = "[]", example = "", translation = "", fsrsState = 2, due = 123456,
            reps = 2, wordAudioPath = "media-sha256/word.mp3", answerAudioPathsJson = "[\"tts/answer.wav\"]",
            audioSignature = "voice")
        val review = ReviewEntity("p", 9, "g:0", 10, 11, 3, true, "2024-01-01", 0, 2, null, 2.0, null, 4.0, 0, 123456)
        try {
            settings.restore(preferences)
            val source = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
            source.useDatabase {
                val store = AudioAssetStore(original)
                File(store.mediaDir, "word.mp3").writeText("word")
                File(store.ttsDir, "answer.wav").writeTestWav()
                source.importDao().putDeck(deck)
                source.cardDao().insert(card)
                source.reviewDao().insert(review)
                for (includeSpeech in listOf(false, true)) {
                    settings.restore(preferences)
                    val bytes = ByteArrayOutputStream()
                    PortableBackup(original, source, store, settings).export(bytes, includeSpeech)
                    settings.restore(before)
                    val target = install("target-$includeSpeech")
                    val targetStore = AudioAssetStore(target)
                    Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().useDatabase { fresh ->
                        val backup = PortableBackup(target, fresh, targetStore, settings)
                        backup.restore(ByteArrayInputStream(bytes.toByteArray()))
                        assertEquals(deck, fresh.importDao().getActiveDeck())
                        assertEquals(review, fresh.reviewDao().byPresentation("p"))
                        assertEquals(preferences, settings.current())
                        val restored = requireNotNull(fresh.cardDao().byId(9))
                        assertEquals(123456L, restored.due)
                        assertEquals("word", targetStore.absolute(restored.wordAudioPath)?.readText())
                        assertEquals(includeSpeech, targetStore.exists("tts/answer.wav"))
                        assertEquals(includeSpeech, targetStore.isCardAudioReady(restored, CACHED_AUDIO_SIGNATURE))
                        assertEquals(if (includeSpeech) "voice" else null, restored.audioSignature)
                        val damaged = ByteArrayOutputStream()
                        ZipOutputStream(damaged).use { out ->
                            ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
                                while (true) {
                                    val entry = zip.nextEntry ?: break
                                    if (entry.name.startsWith("audio/")) continue
                                    out.putNextEntry(ZipEntry(entry.name))
                                    zip.copyTo(out)
                                    out.closeEntry()
                                }
                            }
                        }
                        assertTrue(runCatching { backup.restore(ByteArrayInputStream(damaged.toByteArray())) }.isFailure)
                        assertEquals(restored, fresh.cardDao().byId(9))
                        assertEquals(review, fresh.reviewDao().byPresentation("p"))
                    }
                }
            }
        } finally {
            settings.restore(before)
        }
    }
}

private fun File.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(readBytes()).joinToString("") { "%02x".format(it) }

private inline fun <T> AppDatabase.useDatabase(block: (AppDatabase) -> T): T = try {
    block(this)
} finally {
    close()
}
