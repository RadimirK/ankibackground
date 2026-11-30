package com.ankibackground.session

import androidx.room.Room
import androidx.room.withTransaction
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.TtsManager
import com.ankibackground.audio.writeTestWav
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.SettingsRepository
import io.github.openspacedrepetition.Rating
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionQueueBenchmarkTest {
    @Test
    fun gradeToNextWithReadyOrMissingAudio() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = AudioAssetStore(context)
        val storedAudio = StoredSessionAudio(store, TtsManager(context) { AppSettings() })
        val trace = Trace()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback({ sql, _ -> trace.recordQuery(sql) }, Runnable::run)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val now = Instant.parse("2026-11-30T12:00:00Z").toEpochMilli()
        val audio = object : SessionAudio by storedAudio {
            override suspend fun isReady(card: CardEntity, signature: String?): Boolean =
                storedAudio.isReady(card, signature).also { trace.recordAudioCheck(it) }
        }
        val engine = SessionEngine(db, SettingsRepository(context), audio, scope) { now }
        engine.attachPlayer(SilentPlayer)
        val wordFiles = (1..CARD_COUNT).map { File(store.mediaDir, "word-$it.wav") }
        val answerFiles = (1..CARD_COUNT).map { File(store.mediaDir, "answer-$it.wav") }
        try {
            (wordFiles + answerFiles).forEach { it.writeTestWav() }
            db.withTransaction {
                db.importDao().putDeck(
                    DeckEntity(1, "Benchmark", CARD_COUNT, null, now, dailyNewLimit = 20, learnAheadMinutes = 0)
                )
                for (id in 1..CARD_COUNT) {
                    db.cardDao().insert(CardEntity(
                        id = id.toLong(),
                        deckId = 1,
                        sourceKey = "fixture:$id",
                        noteId = id.toLong(),
                        ankiCardId = id.toLong(),
                        guid = "fixture-$id",
                        sortIndex = id,
                        word = "Wort $id",
                        front = "Wort $id",
                        formsJson = "[]",
                        definitionsJson = "[\"Meaning $id\"]",
                        example = "",
                        translation = "",
                        wordAudioPath = store.relative(wordFiles[id - 1]),
                        explanationAudioPath = store.relative(answerFiles[id - 1]),
                        audioSignature = RECORDED_AUDIO_SIGNATURE
                    ))
                }
            }
            engine.startSession()
            val first = withTimeout(10_000) { engine.state.first { it.phase == Phase.QUESTION } }
            assertEquals(1L, first.cardId)
            engine.reveal(first.presentationId)
            var answer = withTimeout(10_000) { engine.state.first { it.phase == Phase.ANSWER } }

            val readySamples = mutableListOf<Sample>()
            val missingSamples = mutableListOf<Sample>()
            val removableAnswers = answerFiles.subList(1, MISSING_COUNT + 1)
            repeat(WARMUP_RUNS + MEASURED_RUNS) { run ->
                for (missing in listOf(false, true)) {
                    if (missing) removableAnswers.forEach { check(it.delete()) }
                    val expectedNext = if (missing) MISSING_COUNT + 2L else 2L
                    trace.start()
                    val start = System.nanoTime()
                    engine.grade(answer.presentationId, Rating.GOOD)
                    val next = withTimeout(10_000) {
                        engine.state.first { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
                    }
                    val sample = trace.finish(System.nanoTime() - start)
                    assertEquals(expectedNext, next.cardId)
                    val candidateQueryBudget = if (missing) 6 else 2
                    assertTrue(
                        "Expected 1–$candidateQueryBudget candidate queries, got ${sample.candidateQueries}",
                        sample.candidateQueries in 1..candidateQueryBudget
                    )
                    assertEquals(if (missing) MISSING_COUNT + 1 else 1, sample.audioChecks)
                    assertEquals(sample.audioChecks + 1, sample.inferredRecordingPathsChecked)
                    if (run >= WARMUP_RUNS) {
                        val samples = if (missing) missingSamples else readySamples
                        samples.add(sample)
                    }

                    engine.onControl(SessionControl.UNDO, next.controlId)
                    answer = withTimeout(10_000) { engine.state.first { it.phase == Phase.ANSWER } }
                    assertEquals(1L, answer.cardId)
                    if (missing) removableAnswers.forEach { it.writeTestWav() }
                }
            }
            report("all ready", readySamples)
            report("first 100 answer recordings missing", missingSamples)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    private fun report(scenario: String, samples: List<Sample>) {
        val byTime = samples.map { it.nanos }.sorted()
        val medianMs = byTime[byTime.size / 2] / 1_000_000.0
        val maxMs = byTime.last() / 1_000_000.0
        println("Queue benchmark: $scenario ($CARD_COUNT cards, ${samples.size} grades)")
        println("  SQL statements per grade: ${samples.map { it.sql }.distinct()}")
        println("  Audio candidate queries per grade: ${samples.map { it.candidateQueries }.distinct()}")
        println("  Audio readiness checks per grade: ${samples.map { it.audioChecks }.distinct()}")
        println("  Recording paths checked per grade (inferred): " +
            samples.map { it.inferredRecordingPathsChecked }.distinct())
        println(String.format(Locale.ROOT, "  Grade to next question: median %.2f ms, max %.2f ms", medianMs, maxMs))
    }

    private data class Sample(
        val sql: Int,
        val candidateQueries: Int,
        val audioChecks: Int,
        val inferredRecordingPathsChecked: Int,
        val nanos: Long
    )

    private class Trace {
        @Volatile private var enabled = false
        private val sql = AtomicInteger()
        private val candidateQueries = AtomicInteger()
        private val audioChecks = AtomicInteger()
        private val inferredRecordingPathsChecked = AtomicInteger()

        fun start() {
            sql.set(0)
            candidateQueries.set(0)
            audioChecks.set(0)
            inferredRecordingPathsChecked.set(0)
            enabled = true
        }

        fun recordQuery(statement: String) {
            if (!enabled) return
            val verb = statement.trimStart().substringBefore(' ')
            if (!statement.contains("room_table_modification_log")) {
                when (verb) {
                    "SELECT", "UPDATE", "INSERT", "DELETE" -> sql.incrementAndGet()
                }
            }
            if (statement.startsWith("SELECT * FROM cards WHERE ") && statement.contains("audioSignature")) {
                candidateQueries.incrementAndGet()
            }
        }

        fun recordAudioCheck(ready: Boolean) {
            if (!enabled) return
            audioChecks.incrementAndGet()
            // This recorded fixture checks the answer first, then the word only when the answer exists.
            inferredRecordingPathsChecked.addAndGet(if (ready) 2 else 1)
        }

        fun finish(nanos: Long): Sample {
            enabled = false
            return Sample(sql.get(), candidateQueries.get(), audioChecks.get(), inferredRecordingPathsChecked.get(), nanos)
        }
    }

    private object SilentPlayer : AudioPlayer {
        override fun play(files: List<File>, onEnded: () -> Unit, onError: (String) -> Unit) = Unit
        override fun stop() = Unit
        override fun release() = Unit
        override val isPlaying = false
    }

    private companion object {
        const val CARD_COUNT = 1_500
        const val MISSING_COUNT = 100
        const val WARMUP_RUNS = 5
        const val MEASURED_RUNS = 15
    }
}
