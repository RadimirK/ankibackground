package com.ankibackground.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device test for the real DE1K archive. Run with:
 *
 *   adb push "DE1K v1.0.1.apkg" /sdcard/Download/DE1K.apkg
 *   ./gradlew connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.apkgPath=/sdcard/Download/DE1K.apkg
 *
 * The test is skipped when apkgPath is not supplied, so a normal device test run still passes.
 */
@RunWith(AndroidJUnit4::class)
class ApkgImportInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var store: AudioAssetStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.databaseBuilder(context, AppDatabase::class.java, "import-instrumented.db").build()
        store = AudioAssetStore(context)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase("import-instrumented.db")
    }

    @Test
    fun importsAllCardsAndPreservesSchedulingOnReimport() = runBlocking {
        val path = InstrumentationRegistry.getArguments().getString("apkgPath")
        assumeTrue("Pass -e apkgPath /sdcard/Download/DE1K.apkg", !path.isNullOrBlank())
        val archive = File(path!!)
        assumeTrue("APKG not found at $path", archive.isFile)

        val importer = ApkgImporter(context, db, store, this)
        val first = importer.import(Uri.fromFile(archive), "DE1K v1.0.1.apkg")
        assertEquals(1_000, first.cards)
        assertEquals(1_000, db.cardDao().count())
        assertEquals(1_000, first.inserted)

        val sample = db.cardDao().all().first()
        assertTrue(sample.word.isNotBlank())
        assertTrue(sample.definitionsJson.contains("\""))
        assertNotNull(sample.wordAudioPath)
        assertTrue(store.exists(sample.wordAudioPath))
        assertTrue(store.exists(sample.exampleAudioPath))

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

        val second = importer.import(Uri.fromFile(archive), "DE1K v1.0.1.apkg")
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
    }
}
