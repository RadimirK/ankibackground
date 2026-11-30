package com.ankibackground.srs

import com.ankibackground.data.CardEntity
import java.time.Instant
import java.time.ZoneId

object QueuePolicy {
    /**
     * Due reviews first, then new cards in deck order. The daily new-card limit is shared across
     * sessions and counts cards already introduced on the local study date.
     */
    fun build(
        due: List<CardEntity>,
        newCards: List<CardEntity>,
        introducedToday: Int,
        dailyNewLimit: Int
    ): List<CardEntity> {
        val remainingNew = (dailyNewLimit - introducedToday).coerceAtLeast(0)
        return due + newCards.take(remainingNew)
    }
}

object StudyDay {
    fun key(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()
}
