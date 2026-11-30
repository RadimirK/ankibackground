package com.ankibackground.session

import android.content.Context
import androidx.room.Room
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.TtsManager
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.SettingsRepository
import com.ankibackground.data.Side
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionEngineTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var store: AudioAssetStore
    private lateinit var settings: SettingsRepository
    private lateinit var tts: TtsManager
    private lateinit var scope: CoroutineScope
    private lateinit var engine: SessionEngine
    private lateinit var player: FakePlayer

    private class FakePlayer : AudioPlayer {
        var playCount = 0
        var lastFiles: List<File> = emptyList()
        override fun play(files: List<File>, onEnded: () -> Unit, onError: (String) -> Unit) {
            playCount++
            lastFiles = files
        }
        override fun stop() = Unit
        override fun release() = Unit
        override val isPlaying: Boolean get() = false
    }

    @Before
    fun setUp() = runBlocking {
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        store = AudioAssetStore(context)
        settings = SettingsRepository(context)
        tts = TtsManager(context) { settings.current() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        engine = SessionEngine(context, db, settings, store, tts, scope)
        player = FakePlayer()
        engine.attachPlayer(player)

        val audio = File(store.mediaDir, "test.mp3").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val audioPath = store.relative(audio)
        for (index in 1..3) {
            db.cardDao().insert(
                CardEntity(
                    deckId = 1L,
                    sourceKey = "guid-$index:0",
                    noteId = index.toLong(),
                    ankiCardId = index.toLong(),
                    guid = "guid-$index",
                    sortIndex = index,
                    word = "wort$index",
                    front = "wort$index",
                    formsJson = "[]",
                    definitionsJson = "[\"meaning $index\"]",
                    example = "",
                    translation = "translation $index",
                    wordAudioPath = audioPath,
                    answerAudioPathsJson = "[\"$audioPath\"]"
                )
            )
        }
    }

    private suspend fun await(
        predicate: (SessionSnapshot) -> Boolean
    ): SessionSnapshot = withTimeout(10_000) { engine.state.first(predicate) }

    @Test
    fun gradeAdvancesOnceAndDuplicateCommandCreatesOneReview() = runBlocking {
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION && it.presentationId != null }

        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        assertEquals(question.presentationId, answer.presentationId)
        assertNotEquals(0, player.playCount)

        // Two deliveries of the same command, as produced by a duplicated notification tap.
        engine.grade(answer.presentationId, Rating.GOOD)
        engine.grade(answer.presentationId, Rating.GOOD)

        val next = await {
            it.phase == Phase.QUESTION && it.presentationId != answer.presentationId
        }
        delay(250) // allow the second command to finish and be rejected
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(1, db.cardDao().byId(question.cardId!!)!!.reps)
        assertNotEquals(answer.presentationId, next.presentationId)
        assertEquals(3, db.reviewDao().byPresentation(answer.presentationId!!)!!.rating)
        val today = com.ankibackground.srs.StudyDay.key(System.currentTimeMillis())
        assertEquals(1, db.cardDao().introducedOn(today))
        assertEquals(today, db.cardDao().byId(question.cardId!!)!!.introducedOn)
        // The next new card is on screen but has not been graded, so it is not counted yet.
        assertEquals(null, db.cardDao().byId(next.cardId!!)!!.introducedOn)
    }

    @Test
    fun pausedAnswerSideIsRestoredAndRequiresExplicitResume() = runBlocking {
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION && it.presentationId != null }
        engine.reveal(question.presentationId)
        await { it.phase == Phase.ANSWER }

        engine.pause("interrupted")
        val paused = await { it.phase == Phase.PAUSED }
        assertEquals(Side.ANSWER, paused.side)
        assertEquals(Side.ANSWER.name, db.sessionDao().get()!!.side)
        assertTrue(db.sessionDao().get()!!.paused)

        // Simulate process death: a new engine sees only the persisted row.
        engine.detachPlayer()
        val restartedPlayer = FakePlayer()
        val restarted = SessionEngine(context, db, settings, store, tts, scope)
        restarted.attachPlayer(restartedPlayer)
        restarted.startSession()

        val restored = withTimeout(10_000) {
            restarted.state.first { it.phase == Phase.PAUSED }
        }
        assertEquals(Side.ANSWER, restored.side)
        assertEquals(question.presentationId, restored.presentationId)
        assertEquals(0, restartedPlayer.playCount)

        restarted.resumeSession()
        val resumed = withTimeout(10_000) {
            restarted.state.first { it.phase == Phase.ANSWER }
        }
        assertEquals(question.presentationId, resumed.presentationId)
        assertTrue(restartedPlayer.playCount > 0)
    }

    @Test
    fun gradingTheLastCardFinishesTheSessionAndReleasesKeys() = runBlocking {
        settings.setSideButtonsEnabled(true)
        delay(100)
        engine.startSession()
        repeat(3) { index ->
            val question = await { it.phase == Phase.QUESTION && it.presentationId != null }
            assertTrue(engine.acceptsHardwareKeys())
            engine.reveal(question.presentationId)
            val answer = await { it.phase == Phase.ANSWER }
            engine.grade(answer.presentationId, if (index == 2) Rating.AGAIN else Rating.GOOD)
            if (index < 2) {
                await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
            }
        }
        val finished = await { it.phase == Phase.FINISHED }
        assertEquals(3, finished.reviewed)
        assertEquals(3, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(false, db.sessionDao().get()!!.active)
        assertEquals(false, engine.acceptsHardwareKeys())
    }
}
