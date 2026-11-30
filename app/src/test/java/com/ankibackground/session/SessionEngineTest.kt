package com.ankibackground.session

import android.content.Context
import androidx.room.Room
import com.ankibackground.audio.AudioPlayer
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.AppSettings
import com.ankibackground.data.CardEntity
import com.ankibackground.data.CardStudyState
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import com.ankibackground.data.SettingsRepository
import com.ankibackground.data.Side
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyBindings
import com.ankibackground.data.VolumeKeyGesture
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.QueuePolicy
import com.ankibackground.srs.StudyDay
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionEngineTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var scope: CoroutineScope
    private lateinit var engine: SessionEngine
    private lateinit var player: FakePlayer
    private val now = StudyDay.startsAt(LocalDate.of(2026, 11, 30)) + 6 * 60 * 60_000L

    @Volatile
    private var audioSignature: String? = "current-audio"

    private val commandJobs = Channel<Job>(Channel.UNLIMITED)
    private val resolvedOrders = Channel<Pair<Side, PlaybackOrder?>>(Channel.UNLIMITED)

    private val audio = object : SessionAudio {
        override fun currentSignature(settings: AppSettings): String? = audioSignature

        override fun filesForSide(
            card: CardEntity,
            side: Side,
            playExamples: Boolean,
            order: PlaybackOrder?
        ): List<File> {
            resolvedOrders.trySend(side to order)
            return listOf(File("${side.name}.mp3"))
        }

        override fun finishFile(manual: Boolean, ttsRate: Float): File? = null
    }

    private class FakePlayer : AudioPlayer {
        private val played = Channel<List<File>>(Channel.UNLIMITED)

        override fun play(files: List<File>, onEnded: () -> Unit, onError: (String) -> Unit) {
            check(played.trySend(files).isSuccess)
        }

        suspend fun awaitSide(side: Side) {
            assertEquals(listOf(File("${side.name}.mp3")), withTimeout(10_000) { played.receive() })
        }

        fun assertNoPlayback() {
            assertTrue("Unexpected playback", played.tryReceive().isFailure)
        }

        override fun stop() = Unit
        override fun release() = Unit
        override val isPlaying: Boolean get() = false
    }

    @Before
    fun setUp() = runBlocking {
        context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        settings = SettingsRepository(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        engine = newEngine()
        player = FakePlayer()
        engine.attachPlayer(player)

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
                    audioSignature = audioSignature
                )
            )
        }
    }

    @After
    fun tearDown() = runBlocking {
        scope.coroutineContext[Job]?.cancelAndJoin()
        db.close()
    }

    private fun newEngine() = SessionEngine(
        db, settings, audio, scope,
        onCommandLaunched = { check(commandJobs.trySend(it).isSuccess) },
        nowMillis = { now }
    )

    private suspend fun awaitCommands() {
        val commands = generateSequence { commandJobs.tryReceive().getOrNull() }.toList()
        withTimeout(10_000) { commands.joinAll() }
        assertTrue("A session command failed", commands.none { it.isCancelled })
    }

    private suspend fun awaitSettings() {
        val saved = settings.current()
        withTimeout(10_000) { engine.cachedSettings.first { it == saved } }
    }

    private suspend fun await(
        target: SessionEngine = engine,
        predicate: (SessionSnapshot) -> Boolean
    ): SessionSnapshot {
        awaitCommands()
        return target.state.value.also { assertTrue("Unexpected session state: $it", predicate(it)) }
    }

    private suspend fun introducedToday() =
        QueuePolicy.observeStudyCounts(db.cardDao(), now, audioSignature).first().introducedToday

    @Test
    fun gradeAdvancesOnceAndDuplicateCommandCreatesOneReview() = runBlocking {
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION && it.presentationId != null }

        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        assertEquals(question.presentationId, answer.presentationId)
        player.awaitSide(Side.QUESTION)
        player.awaitSide(Side.ANSWER)

        // Two deliveries of the same command, as produced by a duplicated notification tap.
        engine.grade(answer.presentationId, Rating.GOOD)
        engine.grade(answer.presentationId, Rating.GOOD)

        val next = await {
            it.phase == Phase.QUESTION && it.presentationId != answer.presentationId
        }
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(1, db.cardDao().byId(question.cardId!!)!!.reps)
        assertNotEquals(answer.presentationId, next.presentationId)
        assertEquals(3, db.reviewDao().byPresentation(answer.presentationId!!)!!.rating)
        val today = StudyDay.key(now)
        assertEquals(1, introducedToday())
        assertEquals(today, db.cardDao().byId(question.cardId!!)!!.introducedOn)
        // The next new card is on screen but has not been graded, so it is not counted yet.
        assertEquals(null, db.cardDao().byId(next.cardId!!)!!.introducedOn)
    }

    @Test
    fun notificationControlsExpireOnSideChangesAndAcrossPauseResume() = runBlocking {
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.onControl(SessionControl.REVEAL, question.controlId)
        val answer = await { it.phase == Phase.ANSWER }

        engine.onControl(SessionControl.PAUSE, question.controlId)
        engine.onControl(SessionControl.PAUSE, answer.controlId)
        val paused = await { it.phase == Phase.PAUSED }
        engine.onControl(SessionControl.RESUME, paused.controlId)
        val resumed = await { it.phase == Phase.ANSWER }
        assertEquals(answer.presentationId, resumed.presentationId)
        assertNotEquals(answer.controlId, resumed.controlId)

        engine.onControl(SessionControl.GOOD, answer.controlId)
        engine.onControl(SessionControl.PAUSE, resumed.controlId)
        val pausedAgain = await { it.phase == Phase.PAUSED && it.controlId != paused.controlId }
        engine.onControl(SessionControl.RESUME, paused.controlId)
        engine.onControl(SessionControl.FINISH, pausedAgain.controlId)
        assertEquals(0, await { it.phase == Phase.FINISHED }.reviewed)

        engine.startSession()
        val next = await { it.phase == Phase.QUESTION && it.presentationId != question.presentationId }
        engine.onControl(SessionControl.FINISH, pausedAgain.controlId)
        engine.onControl(SessionControl.REVEAL, next.controlId)
        val ready = await { it.phase == Phase.ANSWER }
        engine.onControl(SessionControl.GOOD, ready.controlId)
        assertEquals(1, await { it.phase == Phase.QUESTION && it.reviewed == 1 }.reviewed)
    }

    @Test
    fun undoRestoresNewCardAndDailyLimitWithoutReplacingNewerAudio() = runBlocking {
        val cards = db.cardDao()
        val original = checkNotNull(cards.bySourceKey("guid-1:0"))
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        engine.grade(answer.presentationId, Rating.GOOD)
        val next = await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
        assertEquals(1, introducedToday())
        val changed = db.cardDao().byId(original.id)!!.copy(wordAudioPath = "recorded/fresh.mp3", updatedAt = now + 10)
        cards.update(changed)

        engine.onControl(SessionControl.UNDO, next.controlId)
        val undone = await { it.phase == Phase.ANSWER && it.presentationId != answer.presentationId }
        assertEquals(original.id, undone.cardId)
        assertEquals(0, undone.reviewed)
        assertEquals(0, undone.good)
        assertFalse(undone.canUndo)
        assertEquals(original.copy(wordAudioPath = "recorded/fresh.mp3", updatedAt = now + 10), cards.byId(original.id))
        assertEquals(0, introducedToday())
        assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(undone.presentationId, db.sessionDao().get()?.presentationId)

        engine.grade(answer.presentationId, Rating.AGAIN)
        engine.onControl(SessionControl.UNDO, next.controlId)
        engine.grade(undone.presentationId, Rating.GOOD)
        val corrected = await { it.phase == Phase.QUESTION && it.reviewed == 1 }
        assertTrue(corrected.canUndo)
        assertEquals(1, corrected.good)
        assertEquals(0, corrected.again)
        assertEquals(1, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
    }

    @Test
    fun restoredFinalGradeCanBeUndoneAndReturnsTheReviewScheduleExactly() = runBlocking {
        val cards = db.cardDao()
        val original = checkNotNull(cards.bySourceKey("guid-1:0")).copy(
            fsrsState = CardStudyState.REVIEW.storageCode,
            stability = 6.0,
            difficulty = 5.0,
            due = now - 1,
            lastReview = now - 6 * 86_400_000,
            reps = 8,
            lapses = 2,
            introducedOn = "2026-10-01",
            updatedAt = now - 6 * 86_400_000
        )
        cards.update(original)
        db.importDao().putDeck(DeckEntity(1L, "Deck", 3, null, importedAt = 1L, dailyNewLimit = 0))
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        engine.grade(answer.presentationId, Rating.GOOD)
        val finished = await { it.phase == Phase.FINISHED }
        assertTrue(finished.canUndo)
        assertEquals(answer.ratingIntervals.getValue(Rating.GOOD).due, finished.nextRepeatAt)
        assertEquals(cards.byId(original.id)?.due, finished.nextRepeatAt)
        engine.detachPlayer()

        val restarted = newEngine()
        restarted.attachPlayer(FakePlayer())
        restarted.restoreResult()
        val restored = await(restarted) { it.phase == Phase.FINISHED }
        assertEquals(1, restored.reviewed)
        assertEquals(1, restored.good)
        assertEquals(finished.nextRepeatAt, restored.nextRepeatAt)
        assertNotEquals(finished.controlId, restored.controlId)
        restarted.onControl(SessionControl.UNDO, restored.controlId)
        val undone = await(restarted) { it.phase == Phase.ANSWER }
        assertEquals(0, undone.reviewed)
        assertEquals(0, undone.good)
        assertEquals(original, cards.byId(original.id))
        assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(null, db.sessionDao().get()?.finishedAt)
    }

    @Test
    fun audioFocusMustBeReacquiredBeforeResumeReplaysTheSavedSide() = runBlocking {
        var focusGranted = true
        engine.attachPlayer(player, acquireFocus = { focusGranted })
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.reveal(question.presentationId)
        await { it.phase == Phase.ANSWER }
        player.awaitSide(Side.QUESTION)
        player.awaitSide(Side.ANSWER)

        focusGranted = false
        engine.onAudioInterrupted()
        val paused = await { it.phase == Phase.PAUSED }
        assertEquals(Side.ANSWER, paused.side)
        engine.resumeSession()
        await { it.phase == Phase.PAUSED && it.message.orEmpty().contains("busy") }
        player.assertNoPlayback()
        assertTrue(db.sessionDao().get()!!.paused)

        focusGranted = true
        engine.resumeSession()
        val resumed = await { it.phase == Phase.ANSWER }
        assertEquals(question.presentationId, resumed.presentationId)
        player.awaitSide(Side.ANSWER)
        assertFalse(db.sessionDao().get()!!.paused)
    }

    @Test
    fun optionalHardAndEasyUseThePreviewedSchedulesAndPersistTheirCounters() = runBlocking {
        val previousSettings = settings.current()
        val deck = DeckEntity(1L, "Deck", 3, null, importedAt = 1L, learningSteps = "0.5 8")
        db.importDao().putDeck(deck)
        try {
            settings.setFourRatingsEnabled(false)
            settings.setVolumeKeyAction(VolumeKeyGesture.UP_PRESS, VolumeKeyAction.HARD)
            settings.setSideButtonsEnabled(true)
            engine.startSession()
            val first = await { it.phase == Phase.QUESTION }
            engine.reveal(first.presentationId)
            val firstAnswer = await { it.phase == Phase.ANSWER }
            assertEquals("30 s", firstAnswer.ratingIntervals.getValue(Rating.AGAIN).label)
            assertEquals("8 min", firstAnswer.ratingIntervals.getValue(Rating.GOOD).label)
            engine.grade(firstAnswer.presentationId, Rating.EASY)
            awaitCommands()
            assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))

            settings.setFourRatingsEnabled(true)
            assertTrue(SettingsRepository(context).current().fourRatingsEnabled)
            awaitSettings()
            engine.onHardwareKey(VolumeKeyGesture.UP_PRESS, firstAnswer)
            val second = await { it.phase == Phase.QUESTION && it.presentationId != first.presentationId }
            assertEquals(1, second.hard)
            val hardReview = checkNotNull(db.reviewDao().byPresentation(firstAnswer.presentationId!!))
            assertEquals(Rating.HARD.value, hardReview.rating)
            assertEquals(firstAnswer.ratingIntervals.getValue(Rating.HARD).due, hardReview.dueAfter)

            engine.reveal(second.presentationId)
            val secondAnswer = await { it.phase == Phase.ANSWER }
            engine.grade(secondAnswer.presentationId, Rating.EASY)
            val third = await { it.phase == Phase.QUESTION && it.presentationId != second.presentationId }
            assertEquals(1, third.easy)
            val easyReview = checkNotNull(db.reviewDao().byPresentation(secondAnswer.presentationId!!))
            assertEquals(Rating.EASY.value, easyReview.rating)
            assertEquals(secondAnswer.ratingIntervals.getValue(Rating.EASY).due, easyReview.dueAfter)
            assertEquals(1, db.sessionDao().get()?.hardCount)
            assertEquals(1, db.sessionDao().get()?.easyCount)
        } finally {
            settings.setFourRatingsEnabled(previousSettings.fourRatingsEnabled)
            settings.setSideButtonsEnabled(previousSettings.sideButtonsEnabled)
            settings.setVolumeKeyAction(VolumeKeyGesture.UP_PRESS, previousSettings.volumeKeys.upPress)
        }
    }

    @Test
    fun gradingANewCardAppliesTheDailyLimitBeforeAdvancing() = runBlocking {
        db.importDao().putDeck(DeckEntity(1L, "First deck", 3, null, importedAt = 1L))
        val previousLimit = settings.current().dailyNewLimit
        settings.setDailyNewLimit(1)
        try {
            engine.startSession()
            val question = await { it.phase == Phase.QUESTION }
            engine.reveal(question.presentationId)
            val answer = await { it.phase == Phase.ANSWER }

            engine.grade(answer.presentationId, Rating.GOOD)
            val learning = await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
            assertEquals(question.cardId, learning.cardId)
            assertEquals(2, db.cardDao().newCount())
            assertEquals(1, introducedToday())
            engine.reveal(learning.presentationId)
            await { it.phase == Phase.ANSWER }
            engine.grade(learning.presentationId, Rating.GOOD)
            val finished = await { it.phase == Phase.FINISHED }
            assertEquals(2, finished.reviewed)
            assertEquals(2, finished.good)
            assertEquals(0, finished.again)
            assertEquals(2, db.cardDao().newCount())
            assertEquals(1, introducedToday())

            engine.startSession()
            val noCards = await { it.phase == Phase.FINISHED && it.reviewed == 0 }
            assertEquals(false, noCards.active)
            assertEquals(null, db.sessionDao().get()!!.cardId)
        } finally {
            settings.setDailyNewLimit(previousLimit)
        }
    }

    @Test
    fun eachDeckUsesItsOwnDailyLimitAndRetention() = runBlocking {
        val decks = db.importDao()
        val cards = db.cardDao()
        val first = requireNotNull(cards.bySourceKey("guid-1:0"))
        val reviewCard = first.copy(
            fsrsState = CardStudyState.REVIEW.storageCode,
            due = now - 1_000,
            lastReview = now - 20L * 24 * 60 * 60 * 1000,
            stability = 20.0,
            difficulty = 5.0,
            reps = 4
        )
        cards.update(reviewCard)
        val otherCard = first.copy(id = 0, deckId = 2, sourceKey = "other-deck:0")
        val otherCardId = cards.insert(otherCard)
        decks.putDeck(
            DeckEntity(1, "First deck", 3, null, importedAt = 2, dailyNewLimit = 0, desiredRetentionPercent = 97)
        )
        decks.putDeck(DeckEntity(2, "Second deck", 1, null, importedAt = 1, dailyNewLimit = 1))

        engine.startSession()
        val firstQuestion = await { it.phase == Phase.QUESTION }
        assertEquals(first.id, firstQuestion.cardId)
        engine.reveal(firstQuestion.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        engine.grade(answer.presentationId, Rating.GOOD)
        await { it.phase == Phase.FINISHED && it.reviewed == 1 }
        val review = checkNotNull(db.reviewDao().byPresentation(requireNotNull(answer.presentationId)))
        val expected = FsrsScheduler.schedule(reviewCard, Rating.GOOD, review.ratedAt, desiredRetentionPercent = 97)
        assertEquals(expected.due, review.dueAfter)
        assertEquals(expected.due, cards.byId(reviewCard.id)?.due)
        assertEquals(2, cards.newCount())

        decks.selectDeck(2, selectedAt = 3)
        engine.startSession()
        val secondQuestion = await { it.phase == Phase.QUESTION }
        assertEquals(otherCardId, secondQuestion.cardId)
        engine.reveal(secondQuestion.presentationId)
        await { it.phase == Phase.ANSWER }
        engine.grade(secondQuestion.presentationId, Rating.GOOD)
        val next = await { it.phase == Phase.QUESTION && it.presentationId != secondQuestion.presentationId }
        assertEquals(otherCardId, next.cardId)
        engine.reveal(next.presentationId)
        await { it.phase == Phase.ANSWER }
        engine.grade(next.presentationId, Rating.GOOD)
        await { it.phase == Phase.FINISHED && it.reviewed == 2 }
        assertEquals(1, introducedToday())
        decks.selectDeck(1, selectedAt = 4)
        assertEquals(0, introducedToday())
    }

    @Test
    fun gradingPreservesAudioPreparedDuringThePresentation() = runBlocking {
        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }

        val cardId = requireNotNull(answer.cardId)
        db.cardDao().updateAudio(
            id = cardId,
            wordTtsPath = "tts/new-word.mp3",
            exampleTtsPath = "tts/new-example.mp3",
            answerPathsJson = "[\"tts/new-answer.mp3\"]",
            signature = "new-signature",
            preparedAt = 123L
        )
        engine.grade(answer.presentationId, Rating.GOOD)
        await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }

        val saved = requireNotNull(db.cardDao().byId(cardId))
        assertEquals(1, saved.reps)
        assertEquals("tts/new-word.mp3", saved.wordTtsPath)
        assertEquals("tts/new-example.mp3", saved.exampleTtsPath)
        assertEquals("[\"tts/new-answer.mp3\"]", saved.answerAudioPathsJson)
        assertEquals("new-signature", saved.audioSignature)
        assertEquals(123L, saved.audioPreparedAt)
    }

    @Test
    fun startAndAdvanceUseCardsPreparedForTheCurrentAudioSettings() = runBlocking {
        val cards = db.cardDao()
        val first = requireNotNull(cards.bySourceKey("guid-1:0"))
        val second = requireNotNull(cards.bySourceKey("guid-2:0"))
        val third = requireNotNull(cards.bySourceKey("guid-3:0"))
        cards.update(first.copy(audioSignature = null))
        cards.update(third.copy(audioSignature = "old"))

        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        assertEquals(second.id, question.cardId)
        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }

        audioSignature = "changed"
        cards.update(third.copy(audioSignature = "changed"))
        engine.grade(answer.presentationId, Rating.GOOD)
        val next = await { it.phase == Phase.QUESTION }
        assertEquals(third.id, next.cardId)
        engine.reveal(next.presentationId)
        await { it.phase == Phase.ANSWER }
        engine.grade(next.presentationId, Rating.GOOD)
        val learning = await { it.phase == Phase.QUESTION && it.presentationId != next.presentationId }
        assertEquals(third.id, learning.cardId)
        engine.reveal(learning.presentationId)
        await { it.phase == Phase.ANSWER }
        engine.grade(learning.presentationId, Rating.GOOD)

        val finished = await { it.phase == Phase.FINISHED }
        assertEquals(3, finished.reviewed)
        assertTrue(finished.message.orEmpty().contains("when their offline audio is ready"))
        assertEquals(null, cards.byId(first.id)?.introducedOn)
    }

    @Test
    fun noReadyCardsLeavesTheQueueUnchanged() = runBlocking {
        audioSignature = "different"
        engine.startSession()

        val finished = await { it.phase == Phase.FINISHED }
        assertTrue(finished.message.orEmpty().contains("waiting for offline audio"))
        assertEquals(3, db.cardDao().newCount())
        assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(null, db.sessionDao().get()?.cardId)
    }

    @Test
    fun recordedCardsStartAndAdvanceWithoutATtsSignature() = runBlocking {
        val cards = db.cardDao()
        val second = requireNotNull(cards.bySourceKey("guid-2:0"))
        val third = requireNotNull(cards.bySourceKey("guid-3:0"))
        cards.update(second.copy(sourceLanguage = "ja", audioSignature = RECORDED_AUDIO_SIGNATURE))
        cards.update(third.copy(sourceLanguage = "ja", audioSignature = RECORDED_AUDIO_SIGNATURE))
        audioSignature = null

        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        assertEquals(second.id, question.cardId)
        assertEquals(false, question.showsWord)

        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        assertTrue(answer.showsWord)
        engine.grade(answer.presentationId, Rating.GOOD)
        val next = await { it.phase == Phase.QUESTION }
        assertEquals(third.id, next.cardId)
        assertEquals(false, next.showsWord)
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
        audioSignature = "changed"
        engine.detachPlayer()
        val restartedPlayer = FakePlayer()
        val restarted = newEngine()
        restarted.attachPlayer(restartedPlayer)
        restarted.startSession()

        val restored = await(restarted) { it.phase == Phase.PAUSED }
        assertEquals(Side.ANSWER, restored.side)
        assertEquals(question.presentationId, restored.presentationId)
        restartedPlayer.assertNoPlayback()

        restarted.resumeSession()
        val resumed = await(restarted) { it.phase == Phase.ANSWER }
        assertEquals(question.presentationId, resumed.presentationId)
        restartedPlayer.awaitSide(Side.ANSWER)
    }

    @Test
    fun processDeathRestoresEachUnpausedSideWithoutAutomaticallyPlayingIt() = runBlocking {
        for (side in Side.entries) {
            engine.startSession()
            val question = await { it.phase == Phase.QUESTION }
            val beforeDeath = if (side == Side.ANSWER) {
                engine.reveal(question.presentationId)
                await { it.phase == Phase.ANSWER }
            } else {
                question
            }
            assertFalse(db.sessionDao().get()!!.paused)
            engine.detachPlayer()

            val restartedPlayer = FakePlayer()
            val restarted = newEngine()
            restarted.attachPlayer(restartedPlayer)
            restarted.startSession()
            val restored = await(restarted) { it.phase == Phase.PAUSED }
            assertEquals(side, restored.side)
            assertEquals(beforeDeath.presentationId, restored.presentationId)
            assertNotEquals(beforeDeath.controlId, restored.controlId)
            restartedPlayer.assertNoPlayback()

            restarted.resumeSession()
            val resumed = await(restarted) { it.active && !it.paused }
            restartedPlayer.awaitSide(side)
            assertEquals(side, resumed.side)
            assertEquals(beforeDeath.presentationId, resumed.presentationId)
            assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
            restarted.finishSession()
            await(restarted) { it.phase == Phase.FINISHED }
            restarted.detachPlayer()
            engine = newEngine()
            engine.attachPlayer(FakePlayer())
        }
    }

    @Test
    fun gradingTheLastCardFinishesTheSessionAndReleasesKeys() = runBlocking {
        settings.setSideButtonsEnabled(true)
        awaitSettings()
        engine.startSession()
        repeat(6) { index ->
            val question = await { it.phase == Phase.QUESTION && it.presentationId != null }
            assertTrue(engine.acceptsHardwareKeys())
            engine.reveal(question.presentationId)
            val answer = await { it.phase == Phase.ANSWER }
            engine.grade(answer.presentationId, Rating.GOOD)
            if (index < 5) {
                await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
            }
        }
        val finished = await { it.phase == Phase.FINISHED }
        assertEquals(6, finished.reviewed)
        assertEquals(6, db.reviewDao().countBetween(0L, Long.MAX_VALUE))
        assertEquals(false, db.sessionDao().get()!!.active)
        assertEquals(false, engine.acceptsHardwareKeys())
    }

    @Test
    fun failingTheOnlyDueReviewKeepsItsRelearningInTheSameSession() = runBlocking {
        val cards = db.cardDao()
        val first = requireNotNull(cards.bySourceKey("guid-1:0"))
        cards.update(first.copy(
            fsrsState = CardStudyState.REVIEW.storageCode,
            due = now - 1,
            lastReview = now - 7 * 24 * 60 * 60_000L,
            stability = 5.0,
            difficulty = 5.0,
            reps = 2
        ))
        db.importDao().putDeck(DeckEntity(1L, "First deck", 3, null, importedAt = 1L, dailyNewLimit = 0))

        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        engine.reveal(question.presentationId)
        val answer = await { it.phase == Phase.ANSWER }
        engine.grade(answer.presentationId, Rating.AGAIN)
        val relearning = await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
        assertEquals(first.id, relearning.cardId)
        assertEquals(1, relearning.again)
        assertEquals(question.sessionStartedAt, relearning.sessionStartedAt)
        assertEquals(CardStudyState.RELEARNING, cards.byId(first.id)?.studyState)
        assertTrue(relearning.active)

        engine.reveal(relearning.presentationId)
        await { it.phase == Phase.ANSWER }
        engine.grade(relearning.presentationId, Rating.GOOD)
        val finished = await { it.phase == Phase.FINISHED }
        assertEquals(2, finished.reviewed)
        assertEquals(CardStudyState.REVIEW, cards.byId(first.id)?.studyState)
    }

    @Test
    fun persistedVolumeBindingsReplayRevealPauseAndGradeTheExpectedSide() = runBlocking {
        val previous = settings.current()
        val bindings = VolumeKeyBindings(
            upPress = VolumeKeyAction.GOOD,
            downPress = VolumeKeyAction.PAUSE,
            upHold = VolumeKeyAction.REPLAY,
            downHold = VolumeKeyAction.REVEAL
        )
        try {
            settings.setSideButtonsEnabled(false)
            VolumeKeyGesture.entries.forEach { gesture -> settings.setVolumeKeyAction(gesture, bindings[gesture]) }
            assertEquals(bindings, SettingsRepository(context).current().volumeKeys)

            engine.startSession()
            val question = await { it.phase == Phase.QUESTION }
            player.awaitSide(Side.QUESTION)
            settings.setSideButtonsEnabled(true)
            awaitSettings()
            assertTrue(engine.acceptsHardwareKeys())

            engine.onHardwareKey(VolumeKeyGesture.UP_HOLD, question)
            awaitCommands()
            player.awaitSide(Side.QUESTION)
            assertEquals(question.presentationId, engine.state.value.presentationId)

            engine.onHardwareKey(VolumeKeyGesture.DOWN_HOLD, question)
            val answer = await { it.phase == Phase.ANSWER }
            engine.onHardwareKey(VolumeKeyGesture.UP_PRESS, question)
            engine.onHardwareKey(VolumeKeyGesture.DOWN_PRESS, answer)
            await { it.phase == Phase.PAUSED }
            assertEquals(0, db.reviewDao().countBetween(0L, Long.MAX_VALUE))

            engine.resumeSession()
            val resumedAnswer = await { it.phase == Phase.ANSWER }
            engine.onHardwareKey(VolumeKeyGesture.DOWN_PRESS, answer)
            engine.onHardwareKey(VolumeKeyGesture.UP_PRESS, resumedAnswer)
            val next = await { it.phase == Phase.QUESTION && it.presentationId != answer.presentationId }
            assertEquals(1, next.good)
        } finally {
            VolumeKeyGesture.entries.forEach { gesture ->
                settings.setVolumeKeyAction(gesture, previous.volumeKeys[gesture])
            }
            settings.setSideButtonsEnabled(previous.sideButtonsEnabled)
        }
    }

    @Test
    fun playbackOrderComesFromTheCardsDeckAfterRestoringASession() = runBlocking {
        val decks = db.importDao()
        val order = PlaybackOrder.defaultFor("de").move(Side.ANSWER, 1, Side.QUESTION, 0)
        decks.putDeck(DeckEntity(1L, "First deck", 3, null, 2L))
        decks.putDeck(DeckEntity(2L, "Other deck", 0, null, 1L))
        decks.setPlaybackOrder(1L, order.encode())

        engine.startSession()
        val question = await { it.phase == Phase.QUESTION }
        assertEquals(Side.QUESTION to order, withTimeout(10_000) { resolvedOrders.receive() })
        engine.reveal(question.presentationId)
        awaitCommands()
        assertEquals(Side.ANSWER to order, withTimeout(10_000) { resolvedOrders.receive() })
        engine.pause()
        await { it.phase == Phase.PAUSED }

        decks.selectDeck(2L, 3L)
        engine.detachPlayer()
        val restarted = newEngine()
        restarted.attachPlayer(FakePlayer())
        restarted.startSession()
        await(restarted) { it.phase == Phase.PAUSED }
        restarted.resumeSession()
        awaitCommands()
        assertEquals(Side.ANSWER to order, withTimeout(10_000) { resolvedOrders.receive() })
    }
}
