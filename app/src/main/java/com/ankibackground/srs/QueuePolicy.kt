package com.ankibackground.srs

import com.ankibackground.data.CardDao
import com.ankibackground.data.CardEntity
import java.time.Instant
import java.time.ZoneId

object QueuePolicy {
    /**
     * Due reviews first, then new cards in deck order. The daily new-card limit is shared across
     * sessions and counts cards already introduced on the local study date.
     */
    suspend fun next(
        cards: CardDao,
        now: Long,
        studyDay: String,
        dailyNewLimit: Int,
        excludeId: Long? = null
    ): CardEntity? {
        cards.nextDue(now, excludeId)?.let { return it }
        if (remainingNew(dailyNewLimit, cards.introducedOn(studyDay)) == 0) return null
        return cards.nextNew(excludeId)
    }

    fun remainingNew(dailyNewLimit: Int, introducedToday: Int): Int =
        (dailyNewLimit - introducedToday).coerceAtLeast(0)
}

object StudyDay {
    fun key(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()
}
