package com.wordway.shared.core.cards

import com.wordway.shared.core.Clock

internal object LocalDateCodec {
    private const val MILLIS_PER_MINUTE: Long = 60_000L
    private const val MILLIS_PER_DAY: Long = 86_400_000L
    private val ISO_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

    fun localDateString(clock: Clock): String =
        localDateString(clock.utcMs, clock.tzOffsetMinutes)

    fun localDateString(utcMs: Long, tzOffsetMinutes: Int): String {
        val localMs = utcMs + tzOffsetMinutes.toLong() * MILLIS_PER_MINUTE
        val epochDay = localMs.floorDiv(MILLIS_PER_DAY)
        return epochDayToIsoDate(epochDay)
    }

    fun isValidIsoDate(value: String): Boolean {
        if (!ISO_DATE_REGEX.matches(value)) return false
        val year = value.substring(0, 4).toInt()
        val month = value.substring(5, 7).toInt()
        val day = value.substring(8, 10).toInt()
        if (month !in 1..12) return false
        val maxDay = daysInMonth(year, month)
        return day in 1..maxDay
    }

    fun epochDayToIsoDate(epochDay: Long): String {
        // Howard Hinnant's civil-from-days algorithm (proleptic Gregorian calendar)
        val z = epochDay + 719_468L
        val era = (if (z >= 0L) z else z - 146_096L) / 146_097L
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1_460L + doe / 36_524L - doe / 146_096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
        val month = (mp + if (mp < 10L) 3L else -9L).toInt()
        val year = (y + if (month <= 2) 1L else 0L).toInt()
        return "${pad4(year)}-${pad2(month)}-${pad2(day)}"
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeapYear(year)) 29 else 28
        else -> 0
    }

    private fun isLeapYear(year: Int): Boolean =
        (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

    private fun pad2(value: Int): String = value.toString().padStart(2, '0')

    private fun pad4(value: Int): String = value.toString().padStart(4, '0')
}
