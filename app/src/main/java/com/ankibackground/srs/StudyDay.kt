package com.ankibackground.srs

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

object StudyDay {
    private const val ROLLOVER_HOUR = 4

    fun date(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate {
        val localDate = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return if (nowMillis < startsAt(localDate, zone)) localDate.minusDays(1) else localDate
    }

    fun key(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String = date(nowMillis, zone).toString()

    fun startsAt(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
        date.atTime(ROLLOVER_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
}
