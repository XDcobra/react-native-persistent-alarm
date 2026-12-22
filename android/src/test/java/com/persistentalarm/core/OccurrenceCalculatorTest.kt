package com.persistentalarm.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OccurrenceCalculatorTest {
  private val berlin = ZoneId.of("Europe/Berlin")
  private val newYork = ZoneId.of("America/New_York")
  private val everyDay = DayOfWeek.entries.toSet()

  private fun daily(time: String) = Schedule.Weekly(LocalTime.parse(time), everyDay)

  private fun keys(schedule: Schedule, after: String, zone: ZoneId, count: Int) =
    OccurrenceCalculator.after(schedule, LocalDateTime.parse(after), zone)
      .take(count)
      .map { it.key }
      .toList()

  @Test
  fun `a key is the planned local time`() {
    val next = OccurrenceCalculator.next(daily("08:00"), Instant.parse("2026-12-22T06:59:59Z"), berlin)
    assertEquals("2026-12-22T08:00", next?.key)
    assertEquals(Instant.parse("2026-12-22T07:00:00Z"), next?.at)
  }

  @Test
  fun `an occurrence at exactly this moment is not in the future`() {
    val next = OccurrenceCalculator.next(daily("08:00"), Instant.parse("2026-12-22T07:00:00Z"), berlin)
    assertEquals("2026-12-23T08:00", next?.key)
  }

  @Test
  fun `seconds appear in the key only when needed`() {
    val schedule = Schedule.Once(LocalDateTime.parse("2026-12-22T08:00:05"))
    assertEquals(listOf("2026-12-22T08:00:05"), keys(schedule, "2026-12-22T08:00", berlin, 3))
  }

  @Test
  fun `a time in the gap moves to the first valid instant after it`() {
    // 2026-03-29 in Berlin: 02:00 becomes 03:00.
    val occurrence = OccurrenceCalculator.find(daily("02:30"), "2026-03-29T02:30", berlin)
    assertEquals(Instant.parse("2026-03-29T01:00:00Z"), occurrence?.at)
    assertEquals("2026-03-29T02:30", occurrence?.key)
  }

  @Test
  fun `a time in the overlap is the first of the two and happens once`() {
    // 2026-10-25 in Berlin: 03:00 becomes 02:00.
    val schedule = daily("02:30")
    val beforeFirst = Instant.parse("2026-10-25T00:29:00Z")
    val betweenBoth = Instant.parse("2026-10-25T00:45:00Z")
    val inSecondHour = Instant.parse("2026-10-25T01:10:00Z")

    val first = OccurrenceCalculator.next(schedule, beforeFirst, berlin)
    assertEquals("2026-10-25T02:30", first?.key)
    assertEquals(Instant.parse("2026-10-25T00:30:00Z"), first?.at)
    assertEquals("2026-10-26T02:30", OccurrenceCalculator.next(schedule, betweenBoth, berlin)?.key)
    assertEquals("2026-10-26T02:30", OccurrenceCalculator.next(schedule, inSecondHour, berlin)?.key)
  }

  @Test
  fun `every instant of a year has a next occurrence that is later and at most a day away`() {
    val schedule = daily("02:30")
    var now = Instant.parse("2026-01-01T00:00:00Z")
    val end = Instant.parse("2027-01-01T00:00:00Z")
    val seen = mutableSetOf<String>()
    while (now.isBefore(end)) {
      val next = checkNotNull(OccurrenceCalculator.next(schedule, now, berlin))
      assertTrue(next.at.isAfter(now))
      assertTrue(next.at.isBefore(now.plusSeconds(25 * 3600 + 1)))
      seen += next.key
      now = now.plusSeconds(17 * 60)
    }
    assertEquals(366, seen.size)
  }

  @Test
  fun `leap day exists only in leap years`() {
    val schedule = Schedule.Dates(LocalTime.of(9, 0), listOf(LocalDate.of(2028, 2, 29)))
    assertEquals(listOf("2028-02-29T09:00"), keys(schedule, "2026-01-01T00:00", berlin, 5))
    assertEquals(
      listOf("2028-02-28T09:00", "2028-02-29T09:00", "2028-03-01T09:00"),
      keys(daily("09:00"), "2028-02-28T00:00", berlin, 3),
    )
    assertEquals(
      listOf("2027-02-28T09:00", "2027-03-01T09:00"),
      keys(daily("09:00"), "2027-02-28T00:00", berlin, 2),
    )
  }

  @Test
  fun `weekly schedules cross month and year ends`() {
    val schedule = Schedule.Weekly(LocalTime.of(7, 15), setOf(DayOfWeek.THURSDAY, DayOfWeek.FRIDAY))
    assertEquals(
      listOf("2026-12-31T07:15", "2027-01-01T07:15", "2027-01-07T07:15"),
      keys(schedule, "2026-12-29T00:00", berlin, 3),
    )
  }

  @Test
  fun `dates are filtered by time and end`() {
    val schedule =
      Schedule.Dates(LocalTime.of(8, 0), listOf(LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 24)))
    assertEquals(listOf("2026-12-24T08:00"), keys(schedule, "2026-12-22T08:00", berlin, 5))
    assertNull(OccurrenceCalculator.next(schedule, Instant.parse("2026-12-24T07:00:00Z"), berlin))
    assertEquals(LocalDateTime.parse("2026-12-24T08:00"), OccurrenceCalculator.last(schedule))
    assertNull(OccurrenceCalculator.last(daily("08:00")))
  }

  @Test
  fun `the same key has another instant in another zone`() {
    val schedule = daily("08:00")
    assertEquals(
      Instant.parse("2026-12-22T07:00:00Z"),
      OccurrenceCalculator.find(schedule, "2026-12-22T08:00", berlin)?.at,
    )
    assertEquals(
      Instant.parse("2026-12-22T13:00:00Z"),
      OccurrenceCalculator.find(schedule, "2026-12-22T08:00", newYork)?.at,
    )
  }

  @Test
  fun `find knows only occurrences of the schedule`() {
    val schedule = Schedule.Weekly(LocalTime.of(8, 0), setOf(DayOfWeek.TUESDAY))
    assertNotNull(OccurrenceCalculator.find(schedule, "2026-12-22T08:00", berlin))
    assertNull(OccurrenceCalculator.find(schedule, "2026-12-23T08:00", berlin))
    assertNull(OccurrenceCalculator.find(schedule, "2026-12-22T08:01", berlin))
    assertNull(OccurrenceCalculator.find(schedule, "nonsense", berlin))
    assertNull(OccurrenceCalculator.find(schedule, "2026-02-30T08:00", berlin))
  }

  @Test
  fun `a skipped calendar day moves to the next valid instant`() {
    // Samoa skipped the whole of 2011-12-30.
    val apia = ZoneId.of("Pacific/Apia")
    val skipped = OccurrenceCalculator.find(daily("08:00"), "2011-12-30T08:00", apia)
    assertEquals(Instant.parse("2011-12-30T10:00:00Z"), skipped?.at)
  }
}
