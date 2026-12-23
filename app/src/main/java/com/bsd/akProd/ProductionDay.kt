package com.bsd.akProd

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 생산일자: 1근 08:00 ~ 3근 끝 다음날 07:59가 하루 (AKEP "CPVC 사출 공정 조회"와 같은 기준). */
internal object ProductionDay {
    private const val START_HOUR = 8
    private const val DAY = 24 * 60 * 60 * 1000L
    private val clock = Regex("([01]?[0-9]|2[0-3]):[0-5][0-9].*")

    /** The 생산일자 of a journal measured on calendar [date] (yyyy-MM-dd) at [time] (HH:mm); [date] itself without a time. */
    fun of(date: String, time: String): String {
        val value = time.trim()
        return if (clock.matches(value) && value.substringBefore(':').toInt() < START_HOUR) shift(date, -1) else date
    }

    fun next(date: String): String = shift(date, 1)

    fun at(now: Date): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now.time - START_HOUR * 60 * 60 * 1000L))

    private fun shift(date: String, days: Int): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return runCatching { format.format(Date(format.parse(date)!!.time + days * DAY)) }.getOrDefault(date)
    }
}
