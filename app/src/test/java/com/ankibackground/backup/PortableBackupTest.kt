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


private inline fun <T> AppDatabase.useDatabase(block: (AppDatabase) -> T): T = try {
    block(this)
} finally {
    close()
}
