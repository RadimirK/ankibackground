package com.ankibackground.importer

import android.net.Uri
import androidx.room.Room
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * JVM integration test against the shipped 177 MB archive. It is skipped unless the build is run
 * with -PapkgTest=true, so the normal fast unit-test run does not copy 2,000 media files.
 *
 *   ./gradlew :app:testDebugUnitTest -PapkgTest=true \
 *     --tests '*ApkgImportRobolectricTest'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApkgImportRobolectricTest {
    @Test
    fun importsTheRealArchiveAndPreservesResearchStateOnReimport() = runBlocking {
        assumeTrue("Run with -PapkgTest=true", System.getProperty("apkgTest") == "true")
        val archive = File(
            System.getProperty("apkgPath")
                ?: error("apkgPath system property is not configured")
        )
        assumeTrue("APKG not found at ${archive.absolutePath}", archive.isFile)

        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val store = AudioAssetStore(context)
            val importer = ApkgImporter(context, db, store, this)

            val first = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals(1_000, first.cards)
            assertEquals(1_000, first.inserted)
            assertEquals(1_000, db.cardDao().count())

            val all = db.cardDao().all()
            assertEquals((1..1_000).toList(), all.map { it.sortIndex })
            val sample = all.first()
            assertEquals("haben", sample.word)
            assertTrue(sample.definitionsJson.contains("to have"))
            assertNotNull(sample.wordAudioPath)
            assertNotNull(sample.exampleAudioPath)
            assertTrue(store.exists(sample.wordAudioPath))
            assertTrue(store.exists(sample.exampleAudioPath))
            assertTrue(File(store.mediaDir, "DE1K_haben_word.mp3").isFile)
            assertTrue(File(store.mediaDir, "DE1K_haben_sentence.mp3").isFile)

            val scheduled = sample.copy(
                fsrsState = 2,
                fsrsStep = null,
                stability = 10.0,
                difficulty = 5.0,
                due = 1_800_000_000_000L,
                lastReview = 1_700_000_000_000L,
                reps = 4,
                introducedOn = "2026-01-01"
            )
            db.cardDao().update(scheduled)

            val second = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals(1_000, second.cards)
            assertEquals(0, second.inserted)
            assertEquals(1_000, second.updated)
            assertEquals(1_000, db.cardDao().count())

            val after = db.cardDao().byId(sample.id)
            assertNotNull(after)
            assertEquals(2, after!!.fsrsState)
            assertEquals(10.0, after.stability!!, 0.0)
            assertEquals(4, after.reps)
            assertEquals(1_800_000_000_000L, after.due)
            assertEquals("2026-01-01", after.introducedOn)
        } finally {
            db.close()
        }
    }
}
