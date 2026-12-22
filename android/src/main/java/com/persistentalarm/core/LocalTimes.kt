package com.persistentalarm.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Text form of local dates and times.
 *
 * The key of an occurrence is its planned LOCAL date and time, for example `2026-12-22T08:00`.
 * Seconds only appear when they are not zero. Keys sort chronologically as plain text.
 */
object LocalTimes {
  private val DATE = Regex("""(\d{4})-(\d{2})-(\d{2})""")
  private val TIME = Regex("""(\d{2}):(\d{2})(?::(\d{2}))?""")

  fun formatDate(date: LocalDate): String =
    "${pad(date.year, 4)}-${pad(date.monthValue, 2)}-${pad(date.dayOfMonth, 2)}"

  fun formatTime(time: LocalTime): String {
    val base = "${pad(time.hour, 2)}:${pad(time.minute, 2)}"
    return if (time.second == 0) base else "$base:${pad(time.second, 2)}"
  }

  fun formatKey(local: LocalDateTime): String =
    "${formatDate(local.toLocalDate())}T${formatTime(local.toLocalTime())}"

  fun parseDate(text: String): LocalDate? {
    val match = DATE.matchEntire(text) ?: return null
    val (year, month, day) = match.destructured
    return valid { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }
  }

  fun parseTime(text: String): LocalTime? {
    val match = TIME.matchEntire(text) ?: return null
    val (hour, minute, second) = match.destructured
    return valid { LocalTime.of(hour.toInt(), minute.toInt(), second.ifEmpty { "0" }.toInt()) }
  }

  fun parseKey(text: String): LocalDateTime? {
    val separator = text.indexOf('T')
    if (separator < 0) return null
    val date = parseDate(text.substring(0, separator)) ?: return null
    val time = parseTime(text.substring(separator + 1)) ?: return null
    return LocalDateTime.of(date, time)
  }

  private fun pad(value: Int, length: Int) = value.toString().padStart(length, '0')

  private inline fun <T> valid(create: () -> T): T? =
    try {
      create()
    } catch (_: DateTimeException) {
      null
    }
}
