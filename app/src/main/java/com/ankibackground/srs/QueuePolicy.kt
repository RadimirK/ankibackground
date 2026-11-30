package com.ankibackground.srs

import com.ankibackground.data.CardDao
import com.ankibackground.data.CardEntity
import java.time.Instant
import java.time.ZoneId

object QueuePolicy {
    /**
     * Among cards prepared for the current audio settings, due reviews come first, then new cards
     * in deck order. The daily limit counts all cards introduced on the local study date.
     */
    suspend fun next(
        cards: CardDao,
        now: Long,
        studyDay: String,
        dailyNewLimit: Int,
        audioSignature: String?,
        excludeId: Long? = null
    ): CardEntity? {
        if (audioSignature == null) return null
        cards.nextPreparedDue(now, audioSignature, excludeId)?.let { return it }
        if (remainingNew(dailyNewLimit, cards.introducedOn(studyDay)) == 0) return null
        return cards.nextPreparedNew(audioSignature, excludeId)
    }

    suspend fun hasEligibleCards(
        cards: CardDao,
        now: Long,
        studyDay: String,
        dailyNewLimit: Int,
        excludeId: Long? = null
    ): Boolean =
        cards.hasEligibleCards(
            now = now,
            allowNew = remainingNew(dailyNewLimit, cards.introducedOn(studyDay)) > 0,
            excludeId = excludeId
        )

    fun remainingNew(dailyNewLimit: Int, introducedToday: Int): Int =
        (dailyNewLimit - introducedToday).coerceAtLeast(0)
}

object StudyDay {
    fun key(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()
}
