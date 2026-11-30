package com.ankibackground.importer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.AppSettings
import com.ankibackground.data.Side
import com.ankibackground.audio.TtsManager
import com.ankibackground.session.StoredSessionAudio
import com.ankibackground.srs.StudyDay
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * JVM integration tests. The shipped 177 MB archive test is skipped unless the build is run
 * with -PapkgTest=true.
 *
 *   ./gradlew :app:testDebugUnitTest -PapkgTest=true \
 *     --tests '*ApkgImportRobolectricTest'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApkgImportRobolectricTest {
    @Test
    fun firstImportReportsCopyExtractionAndSaveBeforeCompletion() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val archive = createArchive(context, listOf(FixtureCard("new", null, null)), emptyMap())
        val importer = ApkgImporter(context, db, AudioAssetStore(context), this)
        val seen = mutableListOf<ImportProgress>()
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            importer.state.collect { seen.add(it) }
        }
        try {
            importer.start(Uri.fromFile(archive))
            assertTrue(importer.state.value.running)
            val result = withTimeout(10_000) {
                importer.state.first { !it.running && it.message != null }
            }
            assertNull(result.error)
            assertTrue(seen.any { it.message?.startsWith("Copying archive") == true })
            assertTrue(seen.any { it.message?.startsWith("Extracting") == true && it.fraction == 1f })
            assertTrue(seen.any { it.message?.startsWith("Saving cards") == true })
            assertEquals(1, db.cardDao().count())
        } finally {
            observer.cancel()
            db.close()
            archive.delete()
        }
    }

    @Test
    fun reimportRefreshesChangedAudioAndKeepsOtherRecordingReferences() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val store = AudioAssetStore(context)
            val importer = ApkgImporter(context, db, store, this)
            val wordName = "voice one.mp3"
            val exampleName = "voice_one.mp3"
            val edited = FixtureCard("edited", wordName, exampleName)
            val other = FixtureCard("other", wordName, exampleName)

            val legacyRecording = File(context.filesDir, "media/$exampleName").apply {
                parentFile!!.mkdirs()
                writeText("first")
            }
            val initial = createArchive(context, listOf(edited, other), mapOf(
                wordName to "first", exampleName to "other"
            ))
            importer.import(Uri.fromFile(initial), initial.name)
            val before = checkNotNull(db.cardDao().bySourceKey("edited:0"))
            assertEquals(store.relative(legacyRecording), before.wordAudioPath)
            assertNotEquals(before.wordAudioPath, before.exampleAudioPath)
            assertEquals("first", store.absolute(before.wordAudioPath)?.readText())
            assertEquals("other", store.absolute(before.exampleAudioPath)?.readText())

            val prepared = before.copy(
                wordTtsPath = "tts/word.wav",
                exampleTtsPath = "tts/example.wav",
                answerAudioPathsJson = "[\"tts/answer.wav\"]",
                audioSignature = "fixture-voice",
                audioPreparedAt = 123L,
                reps = 4
            )
            db.cardDao().update(prepared)
            val weights = "0.212, 1.2931, 7.5, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, " +
                "0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542"
            db.importDao().setFsrsWeights(before.deckId, weights)
            importer.import(Uri.fromFile(initial), initial.name)
            val unchanged = checkNotNull(db.cardDao().byId(before.id))
            assertEquals(prepared.copy(updatedAt = unchanged.updatedAt), unchanged)
            assertEquals(weights, db.importDao().deckById(before.deckId)?.fsrsWeights)

            val revision = createArchive(context, listOf(edited), mapOf(
                wordName to "after", exampleName to "other"
            ))
            importer.import(Uri.fromFile(revision), initial.name)
            val after = checkNotNull(db.cardDao().byId(before.id))
            assertNotEquals(before.wordAudioPath, after.wordAudioPath)
            assertEquals("after", store.absolute(after.wordAudioPath)?.readText())
            assertEquals(before.exampleAudioPath, after.exampleAudioPath)
            assertEquals("other", store.absolute(after.exampleAudioPath)?.readText())
            assertNull(after.wordTtsPath)
            assertNull(after.exampleTtsPath)
            assertNull(after.answerAudioPathsJson)
            assertNull(after.audioSignature)
            assertNull(after.audioPreparedAt)
            assertEquals(4, after.reps)

            val unaffected = checkNotNull(db.cardDao().bySourceKey("other:0"))
            assertEquals(before.wordAudioPath, unaffected.wordAudioPath)
            assertEquals("first", store.absolute(unaffected.wordAudioPath)?.readText())

            db.cardDao().update(after.copy(audioSignature = "fixture-voice"))
            val incomplete = createArchive(
                context, listOf(edited.copy(wordAudio = null)), mapOf(exampleName to null)
            )
            importer.import(Uri.fromFile(incomplete), initial.name)
            val removed = checkNotNull(db.cardDao().byId(before.id))
            assertNull(removed.wordAudioPath)
            assertNull(removed.audioSignature)
            assertEquals(after.exampleAudioPath, removed.exampleAudioPath)
        } finally {
            db.close()
        }
    }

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
            assertEquals(10, db.importDao().getActiveDeck()?.dailyNewLimit)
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
            assertEquals(sample.wordAudioPath, after.wordAudioPath)
            assertEquals(sample.exampleAudioPath, after.exampleAudioPath)
            assertEquals(10.0, after.stability!!, 0.0)
            assertEquals(4, after.reps)
            assertEquals(1_800_000_000_000L, after.due)
            assertEquals("2026-01-01", after.introducedOn)
        } finally {
            db.close()
        }
    }

    @Test
    fun realKaishiPlaysItsRecordingsAndRepairsPreviouslyImportedCards() = runBlocking {
        assumeTrue(System.getProperty("apkgTest") == "true")
        val archive = File(System.getProperty("kaishiPath"))
        assumeTrue("Kaishi archive missing", archive.isFile)
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val store = AudioAssetStore(context)
            val audio = StoredSessionAudio(store, TtsManager(context) { AppSettings() })
            val importer = ApkgImporter(context, db, store, this)
            val imported = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals("MvJ Kaishi", imported.deckName)
            assertEquals(1500, imported.inserted)
            assertEquals(20, db.importDao().getActiveDeck()?.dailyNewLimit)
            val cards = db.cardDao().allForActiveDeck()
            assertEquals((1..1500).toList(), cards.map { it.sortIndex })
            assertTrue(cards.all { it.sourceLanguage == "ja" && it.audioSignature == RECORDED_AUDIO_SIGNATURE })
            val first = cards.first()
            assertEquals("私", first.word)
            assertEquals("私はアンです。", first.example)
            assertTrue(first.definitionsJson.contains("A pronoun"))
            val playlist = audio.filesForSide(first, Side.QUESTION, true) +
                audio.filesForSide(first, Side.ANSWER, true)
            val names = listOf("私_ワタシ━_0_NHK-2016.mp3", "JLPT_Tango_N5_0001.mp3", "openai_tts_shimmer_1746363497.mp3")
            assertEquals(names.size, playlist.size)
            ZipFile(archive).use { zip ->
                val media = JSONObject(zip.getInputStream(zip.getEntry("media")).bufferedReader().use { it.readText() })
                val entries = media.keys().asSequence().associateBy { media.getString(it) }
                for ((name, file) in names.zip(playlist)) {
                    val expected = zip.getInputStream(zip.getEntry(entries.getValue(name))).use { it.readBytes() }
                    org.junit.Assert.assertArrayEquals(name, expected, file.readBytes())
                }
            }
            val sentenceOnly = cards.single { it.word == "失礼します" }
            assertEquals(
                listOf(store.absolute(sentenceOnly.exampleAudioPath)),
                audio.filesForSide(sentenceOnly, Side.QUESTION, false)
            )
            db.cardDao().update(first.copy(word = "", sourceLanguage = "de", explanationAudioPath = null,
                reps = 4, audioSignature = "obsolete"))
            db.importDao().setStudySettings(first.deckId, dailyNewLimit = 7, desiredRetentionPercent = 85)
            val customOrder = """{"question":["DEFINITIONS"],"answer":["WORD","EXAMPLE"]}"""
            db.importDao().setPlaybackOrder(first.deckId, customOrder)
            val repeated = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals(0, repeated.inserted)
            val savedDeck = checkNotNull(db.importDao().getActiveDeck())
            assertEquals(7, savedDeck.dailyNewLimit)
            assertEquals(85, savedDeck.desiredRetentionPercent)
            assertEquals(customOrder, savedDeck.playbackOrder)
            val repaired = checkNotNull(db.cardDao().byId(first.id))
            assertEquals(4, repaired.reps)
            assertEquals("私", repaired.word)
            assertEquals("ja", repaired.sourceLanguage)
            assertEquals(RECORDED_AUDIO_SIGNATURE, repaired.audioSignature)
            assertEquals(first.explanationAudioPath, repaired.explanationAudioPath)
        } finally {
            db.close()
        }
    }

    @Test
    fun importsSchedulingAndDeckPresetsFromEachActualDeck() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val reviewDate = LocalDate.parse("2024-01-02")
        val reviewAt = Instant.parse("2024-01-02T18:00:00Z").toEpochMilli()
        val learningDue = Instant.parse("2024-01-04T18:03:00Z").epochSecond
        val archive = createScheduledArchive(context) { db ->
            db.execSQL("INSERT INTO cards VALUES (1, 1, 0, 10, 9, 2, 2, 9, 2200, 2, 1, 0, 0, 0, ?)",
                arrayOf("""{"s":8.6,"d":5.3}"""))
            db.execSQL("INSERT INTO cards VALUES (2, 2, 0, 10, 2, 0, -1, 0, 0, 0, 0, 0, 0, 0, '')")
            // The currently filtered card belongs to its home deck and uses its original due.
            db.execSQL(
                "INSERT INTO cards VALUES (3, 3, 0, 30, -100001, 1, 1, 0, 0, 1, 0, 1002, ?, 20, '')",
                arrayOf(learningDue)
            )
            db.execSQL("INSERT INTO cards VALUES (4, 4, 0, 20, 7, 3, 3, 5, 2300, 3, 2, 1, 0, 0, '')")
            db.execSQL("INSERT INTO cards VALUES (5, 5, 0, 20, 5, 0, -2, 0, 0, 0, 0, 0, 0, 0, '')")
            db.execSQL("INSERT INTO revlog VALUES (?, 1, 1, 0, -60, 0, 2000)", arrayOf(reviewAt))
            db.execSQL("INSERT INTO revlog VALUES (?, 1, 3, 0, 9, 630, 4000)", arrayOf(reviewAt + 60_000))
            db.execSQL("INSERT INTO revlog VALUES (?, 1, 0, 4, 11, 0, 0)", arrayOf(reviewAt + 90_000))
        }
        try {
            val importer = ApkgImporter(context, db, AudioAssetStore(context), this)
            val result = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals(5, result.inserted)
            assertEquals(2, result.deckCount)

            val german = checkNotNull(db.importDao().getActiveDeck())
            val listening = checkNotNull(db.importDao().deckById(20))
            assertEquals("German", german.name)
            assertEquals(2, german.cardCount)
            assertEquals(3, listening.cardCount)
            assertEquals(5, german.dailyNewLimit)
            assertEquals(8, listening.dailyNewLimit)
            assertEquals(85, german.desiredRetentionPercent)
            assertEquals(92, listening.desiredRetentionPercent)
            assertNotNull(listening.fsrsWeights)
            assertEquals("1 10", german.learningSteps)
            assertEquals("0.5 3 12", listening.learningSteps)
            assertEquals("", german.relearningSteps)
            assertEquals("12", listening.relearningSteps)
            assertNull(db.importDao().deckById(30))
            assertEquals(0, db.cardDao().newCount())

            val review = checkNotNull(db.cardDao().bySourceKey("scheduled-1:0"))
            assertEquals(2, review.fsrsState)
            assertEquals(2, review.reps)
            assertEquals(1, review.lapses)
            assertEquals(8.6, review.stability!!, 0.0001)
            assertEquals(5.3, review.difficulty!!, 0.0001)
            assertEquals(StudyDay.startsAt(reviewDate.plusDays(9)), review.due)
            assertEquals(reviewAt + 60_000, review.lastReview)
            assertEquals(StudyDay.key(reviewAt), review.introducedOn)
            val first = checkNotNull(db.reviewDao().byPresentation("anki:${review.sourceKey}:$reviewAt"))
            val second = checkNotNull(db.reviewDao().byPresentation("anki:${review.sourceKey}:${reviewAt + 60_000}"))
            assertTrue(first.wasNew)
            assertFalse(second.wasNew)
            assertEquals(reviewAt - 2_000, first.presentedAt)
            assertEquals(reviewAt + 60_000, first.dueAfter)
            assertEquals(3, second.rating)
            assertEquals(2, db.reviewDao().countBetween(reviewAt, reviewAt + 100_000))

            val suspended = checkNotNull(db.cardDao().bySourceKey("scheduled-2:0"))
            assertTrue(suspended.suspended)
            assertEquals(0, suspended.fsrsState)
            val learning = checkNotNull(db.cardDao().bySourceKey("scheduled-3:0"))
            assertEquals(1, learning.fsrsState)
            assertEquals(1, learning.fsrsStep)
            assertEquals(20L, learning.deckId)
            assertEquals(learningDue * 1_000L, learning.due)
            val relearning = checkNotNull(db.cardDao().bySourceKey("scheduled-4:0"))
            assertEquals(3, relearning.fsrsState)
            assertEquals(0, relearning.fsrsStep)
            assertEquals(StudyDay.startsAt(reviewDate.plusDays(7)), relearning.due)
            assertNotNull(relearning.stability)

            db.importDao().setQueueOptions(10, "6 7", "9", 10, "NEW_FIRST")
            val local = review.copy(reps = 8, due = review.due + 123_456, stability = 12.0)
            db.cardDao().update(local)
            val rerun = importer.import(Uri.fromFile(archive), archive.name)
            assertEquals(0, rerun.inserted)
            assertEquals(5, rerun.updated)
            val saved = checkNotNull(db.cardDao().byId(review.id))
            assertEquals(local.copy(updatedAt = saved.updatedAt), saved)
            assertEquals(2, db.reviewDao().countBetween(reviewAt, reviewAt + 100_000))
            assertEquals("6 7", db.importDao().deckById(10)?.learningSteps)
            assertEquals("9", db.importDao().deckById(10)?.relearningSteps)

            val move = createScheduledArchive(context) { db ->
                db.execSQL("INSERT INTO cards VALUES (1, 1, 0, 20, 35, 2, 2, 34, 2200, 3, 1, 0, 0, 0, '')")
                db.execSQL("INSERT INTO revlog VALUES (?, 1, 4, 1, 34, 2200, 4000)", arrayOf(reviewAt + 95_000))
            }
            try {
                importer.import(Uri.fromFile(move), move.name)
                val moved = checkNotNull(db.cardDao().byId(review.id))
                assertEquals(local.copy(deckId = 20, updatedAt = moved.updatedAt), moved)
                assertEquals(1, db.importDao().deckById(10)?.cardCount)
                assertEquals(4, db.importDao().deckById(20)?.cardCount)
                assertEquals(3, db.reviewDao().countBetween(reviewAt, reviewAt + 100_000))
            } finally {
                move.delete()
            }
        } finally {
            db.close()
            archive.delete()
        }
    }

    @Test
    fun removesScratchFilesAndNewRecordingsWhenDiskFillsDuringImport() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val olderArchive = createArchive(context, listOf(FixtureCard("saved", "kept.mp3", null)),
            mapOf("kept.mp3" to "already stored"))
        val archive = createArchive(context, listOf(FixtureCard("failed", "fresh.mp3", "next.mp3")),
            mapOf("fresh.mp3" to "new recording", "next.mp3" to "needs more space"))
        try {
            val store = AudioAssetStore(context)
            val importer = ApkgImporter(context, db, store, this)
            importer.import(Uri.fromFile(olderArchive), null)
            val previous = store.mediaDir.listFiles()!!.toSet()
            var mediaChecks = 0

            val constrained = ApkgImporter(context, db, store, this) { directory ->
                if (directory == store.mediaDir && ++mediaChecks > 1) 0L else Long.MAX_VALUE
            }
            val failure = runCatching { constrained.import(Uri.fromFile(archive), null) }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(failure?.message.orEmpty().contains("not enough free storage"))
            assertEquals("FAILED", db.importDao().get()?.status)
            assertEquals(1, db.cardDao().count())
            assertEquals(previous, store.mediaDir.listFiles()?.toSet())
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("apkg-import-") })

            val preflight = ApkgImporter(context, db, store, this) { 0L }
            assertTrue(runCatching { preflight.import(Uri.fromFile(archive), null) }.isFailure)
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("apkg-import-") })

            val retried = importer.import(Uri.fromFile(archive), null)
            assertEquals(1, retried.inserted)
            assertEquals(2, db.cardDao().count())
        } finally {
            db.close()
            olderArchive.delete()
            archive.delete()
        }
    }

    private fun createScheduledArchive(context: Context, initCards: (SQLiteDatabase) -> Unit): File {
        val collection = File.createTempFile("collection-", ".sqlite", context.cacheDir)
        try {
            SQLiteDatabase.openOrCreateDatabase(collection, null).use { db ->
                db.execSQL("CREATE TABLE notes (id INTEGER, guid TEXT, flds TEXT)")
                db.execSQL(
                    """CREATE TABLE cards (
                        id INTEGER, nid INTEGER, ord INTEGER, did INTEGER, due INTEGER, type INTEGER,
                        queue INTEGER, ivl INTEGER, factor INTEGER, reps INTEGER, lapses INTEGER,
                        left INTEGER, odue INTEGER, odid INTEGER, data TEXT
                    )"""
                )
                db.execSQL("CREATE TABLE col (crt INTEGER, conf TEXT, decks TEXT, dconf TEXT)")
                db.execSQL(
                    "INSERT INTO col VALUES (?, ?, ?, ?)",
                    arrayOf(
                        Instant.parse("2024-01-02T07:00:00Z").epochSecond,
                        """{"creationOffset":0,"schedVer":2}""",
                        """{"10":{"name":"German","conf":1,"newLimit":5,"desiredRetention":85},
                            "20":{"name":"German::Listening","conf":2},"30":{"name":"Filtered","dyn":1}}""",
                        """{"1":{"new":{"delays":[1,10],"perDay":20},"lapse":{"delays":[]}},
                            "2":{"new":{"delays":[0.5,3,12],"perDay":8},"lapse":{"delays":[12]},
                                "desiredRetention":0.92,
                                "fsrsParams6":[0.212,1.2931,2.3065,8.2956,6.4133,0.8334,3.0194,0.001,
                                    1.8722,0.1666,0.796,1.4835,0.0614,0.2629,1.6483,0.6014,1.8729,
                                    0.5425,0.0912,0.0658,0.1542]}}"""
                    )
                )
                db.execSQL(
                    "CREATE TABLE revlog (id INTEGER, cid INTEGER, ease INTEGER, type INTEGER, " +
                        "ivl INTEGER, factor INTEGER, time INTEGER)"
                )
                for (id in 1..5) {
                    val fields = MutableList(14) { "" }
                    fields[0] = id.toString()
                    fields[1] = "haben"
                    fields[7] = "to have"
                    fields[10] = "Ich habe Zeit."
                    fields[11] = "I have time."
                    db.execSQL(
                        "INSERT INTO notes VALUES (?, ?, ?)",
                        arrayOf(id, "scheduled-$id", fields.joinToString(DeckParser.FIELD_SEPARATOR.toString()))
                    )
                }
                initCards(db)
            }
            return writeArchive(context, collection, emptyMap())
        } finally {
            collection.delete()
        }
    }

    private data class FixtureCard(val guid: String, val wordAudio: String?, val exampleAudio: String?)

    private fun createArchive(context: Context, cards: List<FixtureCard>, media: Map<String, String?>): File {
        val collection = File.createTempFile("collection-", ".sqlite", context.cacheDir)
        try {
            SQLiteDatabase.openOrCreateDatabase(collection, null).use { db ->
                db.execSQL("CREATE TABLE notes (id INTEGER, guid TEXT, flds TEXT)")
                db.execSQL("CREATE TABLE cards (id INTEGER, nid INTEGER, ord INTEGER, did INTEGER, due INTEGER)")
                db.execSQL("CREATE TABLE col (decks TEXT)")
                db.execSQL("INSERT INTO col VALUES (?)", arrayOf("""{"1":{"name":"Fixture"}}"""))
                for ((index, card) in cards.withIndex()) {
                    val id = index + 1
                    val fields = MutableList(14) { "" }
                    fields[0] = id.toString()
                    fields[1] = "haben"
                    fields[7] = "to have"
                    fields[10] = "Ich habe Zeit."
                    fields[11] = "I have time."
                    fields[12] = card.wordAudio?.let { "[sound:$it]" }.orEmpty()
                    fields[13] = card.exampleAudio?.let { "[sound:$it]" }.orEmpty()
                    db.execSQL("INSERT INTO notes VALUES (?, ?, ?)", arrayOf(
                        id, card.guid, fields.joinToString(DeckParser.FIELD_SEPARATOR.toString())
                    ))
                    db.execSQL("INSERT INTO cards VALUES (?, ?, 0, 1, ?)", arrayOf(id, id, id))
                }
            }

            return writeArchive(context, collection, media)
        } finally {
            collection.delete()
        }
    }

    private fun writeArchive(context: Context, collection: File, media: Map<String, String?>): File {
        val archive = File.createTempFile("fixture-", ".apkg", context.cacheDir)
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("collection.anki2"))
            collection.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
            val names = JSONObject()
            for ((index, entry) in media.entries.withIndex()) {
                val entryName = index.toString()
                names.put(entryName, entry.key)
                if (entry.value != null) {
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(entry.value!!.toByteArray())
                    zip.closeEntry()
                }
            }
            zip.putNextEntry(ZipEntry("media"))
            zip.write(names.toString().toByteArray())
            zip.closeEntry()
        }
        return archive
    }
}
