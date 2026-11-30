package com.ankibackground.srs

import com.ankibackground.data.QueueOrder
import com.ankibackground.data.CardStudyState
import com.ankibackground.data.CardEntity
import io.github.openspacedrepetition.Rating
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FsrsSchedulerTest {
    private val t0 = 1_700_000_000_000L
    private val utc = ZoneOffset.UTC

    private fun time(instant: String): Long = Instant.parse(instant).toEpochMilli()

    private fun card(
        state: Int = 0,
        step: Int? = null,
        stability: Double? = null,
        difficulty: Double? = null,
        due: Long = 0L,
        lastReview: Long? = null,
        reps: Int = 0
    ) = CardEntity(
        id = 1L,
        deckId = 1L,
        sourceKey = "guid:0",
        noteId = 10L,
        ankiCardId = 11L,
        guid = "guid",
        sortIndex = 1,
        word = "haben",
        front = "haben",
        formsJson = "[]",
        definitionsJson = "[\"to have\"]",
        example = "Ich habe kein Geld.",
        translation = "I have no money.",
        fsrsState = state,
        fsrsStep = step,
        stability = stability,
        difficulty = difficulty,
        due = due,
        lastReview = lastReview,
        reps = reps
    )

    @Test
    fun storageValuesRemainCompatibleWithExistingCardsAndDecks() {
        assertEquals(listOf(0, 1, 2, 3), CardStudyState.entries.map { it.storageCode })
        for (state in CardStudyState.entries) {
            assertEquals(state, card(state = state.storageCode).studyState)
        }
        assertEquals(CardStudyState.LEARNING, card(state = 99).studyState)
        assertEquals(listOf("REVIEWS_FIRST", "NEW_FIRST", "MIXED"), QueueOrder.entries.map { it.storageKey })
        for (order in QueueOrder.entries) {
            assertEquals(order, QueueOrder.fromStorage(order.storageKey))
        }
        assertEquals(QueueOrder.REVIEWS_FIRST, QueueOrder.fromStorage("unknown"))
    }

    @Test
    fun ankiRustReferenceForOverdueAgainGoodGoodHistory() {
        // FSRS engine pinned by Anki 26.09.4: upstream v6.6.2 inference.rs::test_next_states.
        // Its 19-weight test preset expands with w19=0 and decay=0.5 in check_and_fill_parameters.
        val weights = "0.6845422 1.6790825 4.7349424 10.042885 7.4410233 0.64219797 " +
            "1.071918 0.0025195254 1.432437 0.1544 0.8692766 2.0696752 0.0953 0.2975 " +
            "2.4691248 0.19542035 3.201072 0.18046261 0.121442534 0 0.5"
        var current = card()
        var now = time("2026-03-01T04:00:00Z")
        for ((days, rating) in listOf(0 to Rating.AGAIN, 1 to Rating.GOOD, 3 to Rating.GOOD, 8 to Rating.GOOD)) {
            now += days * 86_400_000L
            val result = FsrsScheduler.schedule(current, rating, now, fsrsWeights = weights, zone = utc)
            current = current.copy(fsrsState = result.state.storageCode, fsrsStep = result.step, stability = result.stability,
                difficulty = result.difficulty, lastReview = result.lastReview, reps = result.reps, due = result.due)
        }
        now += 21 * 86_400_000L
        val good = FsrsScheduler.schedule(current, Rating.GOOD, now, fsrsWeights = weights, zone = utc)
        assertEquals(31.722992, good.stability!!, 0.0001)
        assertEquals(7.382128, good.difficulty!!, 0.0001)
        assertEquals(CardStudyState.REVIEW, good.state)
        assertEquals(now + 32 * 86_400_000L, good.due)
    }

    @Test
    fun customAndEmptyLearningStepsAreRespected() {
        val now = time("2024-01-02T10:00:00Z")
        val first = FsrsScheduler.schedule(card(), Rating.AGAIN, now, zone = utc, learningSteps = "0.5 5")
        assertEquals(now + 30_000, first.due)
        val graduate = FsrsScheduler.schedule(card(), Rating.GOOD, now, zone = utc, learningSteps = "")
        assertEquals(CardStudyState.REVIEW, graduate.state)
        val relearn = FsrsScheduler.schedule(card(state = 2, stability = 4.0, difficulty = 5.0,
            lastReview = now - 86_400_000), Rating.AGAIN, now, zone = utc, relearningSteps = "4")
        assertEquals(now + 240_000, relearn.due)
    }

    @Test
    fun newCardGoodThenGoodThenAgainHasDeterministicSchedule() {
        val first = FsrsScheduler.schedule(card(), Rating.GOOD, t0, zone = utc)
        assertEquals(CardStudyState.LEARNING, first.state)
        assertEquals(1, first.step)
        assertEquals(2.3065, first.stability!!, 1e-9)
        assertEquals(2.118103970459015, first.difficulty!!, 1e-9)
        assertEquals(t0 + 10 * 60 * 1000L, first.due)
        assertEquals(t0, first.lastReview)
        assertEquals(1, first.reps)

        val secondCard = card(
            state = first.state.storageCode,
            step = first.step,
            stability = first.stability,
            difficulty = first.difficulty,
            due = first.due,
            lastReview = first.lastReview,
            reps = first.reps
        )
        val second = FsrsScheduler.schedule(secondCard, Rating.GOOD, first.due, zone = utc)
        assertEquals(CardStudyState.REVIEW, second.state)
        assertNull(second.step)
        assertEquals(2.3065, second.stability!!, 1e-9)
        assertEquals(2.1112142357853942, second.difficulty!!, 1e-9)
        assertEquals(time("2023-11-16T04:00:00Z"), second.due)
        assertEquals(2, second.reps)

        val thirdCard = card(
            state = second.state.storageCode,
            step = second.step,
            stability = second.stability,
            difficulty = second.difficulty,
            due = second.due,
            lastReview = second.lastReview,
            reps = second.reps
        )
        val third = FsrsScheduler.schedule(thirdCard, Rating.AGAIN, second.due, zone = utc)
        assertEquals(CardStudyState.RELEARNING, third.state)
        assertEquals(0, third.step)
        assertEquals(0.6077016626638644, third.stability!!, 1e-9)
        assertEquals(7.392238132342694, third.difficulty!!, 1e-9)
        assertEquals(second.due + 10 * 60 * 1000L, third.due)
        assertEquals(3, third.reps)
        assertEquals(1, third.lapses)
    }

    @Test
    fun learningStepCrossingRolloverIsDueAtTheNextStudyDayAndUsesOneElapsedDay() {
        val beforeRollover = time("2024-01-02T03:55:00Z")
        val first = FsrsScheduler.schedule(card(), Rating.GOOD, beforeRollover, zone = utc)
        assertEquals(CardStudyState.LEARNING, first.state)
        assertEquals(time("2024-01-02T04:00:00Z"), first.due)

        val learningCard = card(
            state = first.state.storageCode,
            step = first.step,
            stability = first.stability,
            difficulty = first.difficulty,
            due = first.due,
            lastReview = first.lastReview,
            reps = first.reps
        )
        val graduated = FsrsScheduler.schedule(learningCard, Rating.GOOD, first.due, zone = utc)
        assertEquals(CardStudyState.REVIEW, graduated.state)
        assertEquals(7.315300744077282, graduated.stability!!, 1e-9)
        assertEquals(time("2024-01-09T04:00:00Z"), graduated.due)
        assertEquals(first.due, graduated.lastReview)
    }

    @Test
    fun nextReviewFollowsLocalRolloverAcrossDaylightSaving() {
        val now = time("2024-03-09T22:00:00Z")
        val learningCard = card(
            state = 1,
            step = 1,
            stability = 2.3065,
            difficulty = 2.118103970459015,
            due = now,
            lastReview = now - 60_000
        )
        val graduated = FsrsScheduler.schedule(
            learningCard, Rating.GOOD, now, desiredRetentionPercent = 99,
            zone = ZoneId.of("America/New_York")
        )
        assertEquals(time("2024-03-10T08:00:00Z"), graduated.due)
    }

    @Test
    fun goodOnReviewIsLongerThanHardEvenWhenBothMemoryIntervalsRoundToOneDay() {
        val reviewCard = card(
            state = 2,
            stability = 1.0,
            difficulty = 8.0,
            due = t0,
            lastReview = t0 - 60_000
        )
        val hard = FsrsScheduler.schedule(reviewCard, Rating.HARD, t0, zone = utc)
        val good = FsrsScheduler.schedule(reviewCard, Rating.GOOD, t0, zone = utc)
        assertEquals(time("2023-11-15T04:00:00Z"), hard.due)
        assertEquals(time("2023-11-16T04:00:00Z"), good.due)
    }

    @Test
    fun againOnReviewCardCountsLapse() {
        val reviewCard = card(
            state = 2,
            step = null,
            stability = 10.0,
            difficulty = 5.0,
            due = t0,
            lastReview = t0 - 5L * 24 * 60 * 60 * 1000,
            reps = 4
        )
        val scheduled = FsrsScheduler.schedule(reviewCard, Rating.AGAIN, t0)
        assertEquals(CardStudyState.RELEARNING, scheduled.state)
        assertEquals(0, scheduled.step)
        assertEquals(1, scheduled.lapses)
        assertEquals(5, scheduled.reps)
    }

    @Test
    fun againDuringRelearningRepeatsTheTenMinuteStepWithoutCountingAnotherLapse() {
        val relearningCard = card(
            state = 3,
            step = 0,
            stability = 1.0,
            difficulty = 5.0,
            due = t0,
            lastReview = t0 - 10 * 60 * 1000L,
            reps = 4
        ).copy(lapses = 1)

        val again = FsrsScheduler.schedule(relearningCard, Rating.AGAIN, t0, zone = utc)
        assertEquals(CardStudyState.RELEARNING, again.state)
        assertEquals(0, again.step)
        assertEquals(t0 + 10 * 60 * 1000L, again.due)
        assertEquals(1, again.lapses)

        val good = FsrsScheduler.schedule(relearningCard, Rating.GOOD, t0, zone = utc)
        assertEquals(CardStudyState.REVIEW, good.state)
        assertNull(good.step)
        assertEquals(time("2023-11-15T04:00:00Z"), good.due)
        assertEquals(1, good.lapses)
    }

    @Test
    fun desiredRetentionIsNinetyPercentAndVersionIsFixed() {
        assertEquals(0.9, FsrsScheduler.DESIRED_RETENTION, 0.0)
        assertEquals("FSRS-6", FsrsScheduler.ALGORITHM)
        assertEquals("io.github.open-spaced-repetition:fsrs:1.0.0", FsrsScheduler.IMPLEMENTATION)
    }

    @Test
    fun raisingDesiredRetentionShortensTheNextReviewInterval() {
        val reviewCard = card(
            state = 2,
            stability = 20.0,
            difficulty = 5.0,
            due = t0,
            lastReview = t0 - 20L * 24 * 60 * 60 * 1000,
            reps = 4
        )
        val default = FsrsScheduler.schedule(reviewCard, Rating.GOOD, t0)
        val higherRetention = FsrsScheduler.schedule(reviewCard, Rating.GOOD, t0, desiredRetentionPercent = 97)
        assertTrue(higherRetention.due < default.due)
        assertEquals(default.stability, higherRetention.stability)
    }

    @Test
    fun customWeightsAreValidatedAndUsedToSchedule() {
        val weights = "[0.212, 1.2931, 7.5, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, " +
            "0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542]"
        val parsed = FsrsWeights.parse(weights).getOrThrow()
        assertEquals(parsed, FsrsWeights.parse(parsed.joinToString("\n")).getOrThrow())
        assertTrue(FsrsWeights.parse("1, 2, 3").isFailure)
        assertTrue(FsrsWeights.parse(weights.replace("7.5", "NaN")).isFailure)
        val invalidDecay = weights.replace("0.1542", "0")
        assertTrue(FsrsWeights.parse(invalidDecay).isFailure)
        assertEquals(7.5, FsrsScheduler.schedule(card(), Rating.GOOD, t0, fsrsWeights = weights).stability)
        assertEquals(
            FsrsScheduler.schedule(card(), Rating.GOOD, t0),
            FsrsScheduler.schedule(card(), Rating.GOOD, t0, fsrsWeights = invalidDecay)
        )
    }
}
