package com.persistentalarm.core

import java.time.Instant
import java.time.LocalDateTime

enum class OccurrenceStatus(val json: String) {
  /** The chain has started and nobody has completed it yet. */
  OPEN("open"),

  /** A completing action or `complete()` ended it. */
  COMPLETED("completed"),

  /** An alarm that rang and was stopped, dismissed or timed out. Not completed. */
  ENDED("ended"),

  /** The next occurrence started before anybody completed this one. */
  EXPIRED("expired"),

  /** An alarm that could not ring in time. */
  MISSED("missed");

  companion object {
    fun fromJson(value: String): OccurrenceStatus? = entries.firstOrNull { it.json == value }
  }
}

/** What is known about an occurrence that has started or was completed early. */
data class OccurrenceState(
  val key: String,
  val status: OccurrenceStatus,
  /**
   * The instant the chain is based on. It stays the same when the time zone changes later, so
   * stages neither repeat nor jump. Null when the occurrence was completed before it started.
   */
  val startedAt: Instant? = null,
  /** Triggers up to and including this instant have been shown or skipped. */
  val progressAt: Instant? = null,
  val snoozedUntil: Instant? = null,
  /** Index of the stage that was shown last. */
  val stageIndex: Int = 0,
  /** Whether a notification of this occurrence should currently be visible. */
  val visible: Boolean = false,
)

/** The stored state of one item. */
data class ItemState(
  /** Occurrences at or before this local time were already over when the item was scheduled. */
  val activeFrom: LocalDateTime,
  /**
   * Replaces [activeFrom] while the local time is earlier than [activeFrom], which happens when the
   * device travels west or a wrong clock is corrected.
   */
  val activeFromLow: LocalDateTime? = null,
  val occurrences: Map<String, OccurrenceState> = emptyMap(),
) {
  /** The occurrence whose chain is running. */
  val open: OccurrenceState?
    get() =
      occurrences.values.filter { it.status == OccurrenceStatus.OPEN }.maxByOrNull { it.key }

  /** Start of the period in which occurrences count, seen from [nowLocal]. */
  fun effectiveFrom(nowLocal: LocalDateTime): LocalDateTime {
    val low = activeFromLow
    return when {
      low != null && (activeFrom.isAfter(nowLocal) || !low.isBefore(activeFrom.minusHours(27))) ->
        minOf(low, activeFrom)
      activeFrom.isAfter(nowLocal) -> nowLocal
      else -> activeFrom
    }
  }
}
