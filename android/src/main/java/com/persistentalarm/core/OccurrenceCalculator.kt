package com.persistentalarm.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** One planned date and time of a schedule. */
data class Occurrence(val key: String, val local: LocalDateTime, val at: Instant)

/** Turns schedules into occurrences. */
object OccurrenceCalculator {
  /** Later years do not fit the four digit form of a key. */
  private const val MAX_YEAR = 9999

  /**
   * The instant of a local time.
   *
   * A local time that is skipped by a daylight saving change moves to the first valid instant after
   * the gap. A local time that happens twice means the first of the two.
   */
  fun resolve(local: LocalDateTime, zone: ZoneId): Instant {
    val transition = zone.rules.getTransition(local)
    if (transition != null && transition.isGap) return transition.instant
    return ZonedDateTime.ofLocal(local, zone, null).toInstant()
  }

  /**
   * The latest local time that is not in the future at [now], in the sense of [resolve].
   *
   * This is the local clock time, except in the second pass of an hour that happens twice: every
   * local time in that hour already took place in the first pass.
   */
  fun localUntil(now: Instant, zone: ZoneId): LocalDateTime {
    val local = LocalDateTime.ofInstant(now, zone)
    val transition = zone.rules.getTransition(local)
    if (transition != null && transition.isOverlap && !now.isBefore(transition.instant)) {
      return transition.dateTimeBefore.minusNanos(1)
    }
    return local
  }

  /** All occurrences with a local time after [after], in order. */
  fun after(schedule: Schedule, after: LocalDateTime, zone: ZoneId): Sequence<Occurrence> =
    localTimes(schedule, after).map { Occurrence(LocalTimes.formatKey(it), it, resolve(it, zone)) }

  /** The first occurrence whose instant is after [now]. */
  fun next(schedule: Schedule, now: Instant, zone: ZoneId): Occurrence? =
    after(schedule, localUntil(now, zone), zone).firstOrNull()

  /** The occurrence for a key, or null when the schedule does not contain it. */
  fun find(schedule: Schedule, key: String, zone: ZoneId): Occurrence? {
    val local = LocalTimes.parseKey(key) ?: return null
    val contained =
      when (schedule) {
        is Schedule.Once -> schedule.at == local
        is Schedule.Weekly -> schedule.time == local.toLocalTime() && local.dayOfWeek in schedule.days
        is Schedule.Dates ->
          schedule.time == local.toLocalTime() && local.toLocalDate() in schedule.dates
      }
    return if (contained) Occurrence(LocalTimes.formatKey(local), local, resolve(local, zone)) else null
  }

  /** The local time of the last occurrence, or null when the schedule never ends. */
  fun last(schedule: Schedule): LocalDateTime? =
    when (schedule) {
      is Schedule.Once -> schedule.at
      is Schedule.Weekly -> null
      is Schedule.Dates -> schedule.dates.lastOrNull()?.atTime(schedule.time)
    }

  private fun localTimes(schedule: Schedule, after: LocalDateTime): Sequence<LocalDateTime> =
    when (schedule) {
      is Schedule.Once -> sequenceOf(schedule.at).filter { it.isAfter(after) }
      is Schedule.Dates ->
        schedule.dates.asSequence().map { it.atTime(schedule.time) }.filter { it.isAfter(after) }
      is Schedule.Weekly ->
        if (schedule.days.isEmpty()) {
          emptySequence()
        } else {
          generateSequence(after.toLocalDate()) { it.plusDays(1) }
            .takeWhile { it.year <= MAX_YEAR }
            .filter { it.dayOfWeek in schedule.days }
            .map { it.atTime(schedule.time) }
            .filter { it.isAfter(after) }
        }
    }
}
