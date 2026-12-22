package com.persistentalarm.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Something that has to be shown or has to ring now. */
data class DueTrigger(
  val key: String,
  /** Start of the occurrence. */
  val startedAt: Instant,
  /** The instant this trigger was planned for: the stage, or the end of a snooze. */
  val plannedAt: Instant,
  val stageIndex: Int,
  val repeatIndex: Int,
  val level: Level,
  /** Number of earlier triggers of the same occurrence that are covered by this one. */
  val merged: Int,
)

/** An occurrence whose chain is over although nobody completed it. */
data class ClosedOccurrence(val key: String, val plannedAt: Instant)

/** What has to happen to bring the stored state up to the current time. */
data class CatchUpPlan(
  /** States that were recorded under a clock that was ahead. They are forgotten, so they fire again. */
  val reset: List<String> = emptyList(),
  val expired: List<ClosedOccurrence> = emptyList(),
  val missed: List<ClosedOccurrence> = emptyList(),
  /** An occurrence that starts now. */
  val opened: Occurrence? = null,
  val due: DueTrigger? = null,
  /** An alarm that is too late to ring. It gets a silent notification instead. */
  val tooLate: DueTrigger? = null,
  val activeFromLow: LocalDateTime? = null,
)

/**
 * Decides what to do with everything that became due up to now.
 *
 * The same rules apply to a trigger that arrives on time, to one that arrives late, and to the time
 * after a reboot or a clock change. That way no path can forget an occurrence.
 */
object CatchUp {
  /** After a reboot or clock change an alarm still rings when it is at most this late. */
  val MAX_ALARM_DELAY: Duration = Duration.ofMinutes(10)

  /**
   * An alarm that Android delivers late still rings within this time. Without permission for exact
   * alarms Android may deliver up to one hour after the planned time.
   */
  val MAX_DELIVERY_DELAY: Duration = Duration.ofMinutes(70)

  /** Older occurrences are neither shown nor reported. */
  const val LOOK_BACK_DAYS = 45L

  /** A clock before this instant has not been set yet, for example 1970 right after a reboot. */
  private val EARLIEST_PLAUSIBLE_TIME: Instant = Instant.parse("2026-01-01T00:00:00Z")

  /** Small corrections of the clock do not reopen anything. */
  private val CLOCK_TOLERANCE: Duration = Duration.ofMinutes(1)

  fun evaluate(
    spec: ItemSpec,
    state: ItemState,
    now: Instant,
    deviceZone: ZoneId,
    maxAlarmDelay: Duration,
  ): CatchUpPlan {
    val zone = spec.timeZone.zone(deviceZone)
    val clockPlausible = !now.isBefore(EARLIEST_PLAUSIBLE_TIME)
    val nowLocal = OccurrenceCalculator.localUntil(now, zone)

    val activeFromLow =
      if (clockPlausible && state.activeFrom.isAfter(nowLocal)) {
        state.activeFromLow?.let { minOf(it, nowLocal) } ?: nowLocal
      } else {
        state.activeFromLow
      }
    val reset =
      if (clockPlausible) {
        state.occurrences.values
          .filter { it.status != OccurrenceStatus.COMPLETED }
          .filter { it.startedAt?.isAfter(now.plus(CLOCK_TOLERANCE)) == true }
          .map { it.key }
      } else {
        emptyList()
      }
    val current =
      state.copy(activeFromLow = activeFromLow, occurrences = state.occurrences - reset.toSet())

    val from = maxOf(current.effectiveFrom(nowLocal), nowLocal.minusDays(LOOK_BACK_DAYS))
    val started =
      OccurrenceCalculator.after(spec.schedule, from, zone).takeWhile { !it.at.isAfter(now) }.toList()
    val latest = started.lastOrNull()
    val open = current.open

    val opened =
      latest?.takeIf { it.key !in current.occurrences && (open == null || it.key > open.key) }
    val passed =
      started
        .filter { it.key !in current.occurrences && it != opened }
        .map { ClosedOccurrence(it.key, it.at) }
    // The next occurrence ends a chain, even when that next occurrence is already completed.
    val superseded =
      current.occurrences.values
        .filter { it.status == OccurrenceStatus.OPEN }
        .filter { it != open || (latest != null && latest.key > it.key) }
        .map { ClosedOccurrence(it.key, it.startedAt ?: now) }

    val plan =
      CatchUpPlan(
        reset = reset,
        expired =
          (superseded + if (spec.kind == ItemKind.REMINDER) passed else emptyList())
            .sortedBy { it.key },
        missed = if (spec.kind == ItemKind.ALARM) passed else emptyList(),
        opened = opened,
        activeFromLow = activeFromLow,
      )

    val running =
      when {
        opened != null ->
          OccurrenceState(opened.key, OccurrenceStatus.OPEN, startedAt = opened.at)
        superseded.none { it.key == open?.key } -> open
        else -> null
      }
    val due = running?.let { due(spec, it, now, zone) } ?: return plan
    val late = Duration.between(due.plannedAt, now) > maxAlarmDelay
    return if (spec.kind == ItemKind.ALARM && late) plan.copy(tooLate = due) else plan.copy(due = due)
  }

  private fun due(spec: ItemSpec, state: OccurrenceState, now: Instant, zone: ZoneId): DueTrigger? {
    val start = state.startedAt ?: return null
    val snoozedUntil = state.snoozedUntil
    if (snoozedUntil != null && now.isBefore(snoozedUntil)) return null

    val chain = chainOf(spec, state.key, start, zone)
    val passed = chain.filter { !it.at.isAfter(now) }
    val fresh = passed.filter { state.progressAt == null || it.at.isAfter(state.progressAt) }
    // Only the latest stage is shown. After a snooze that can be one that was shown before.
    val shown = (if (snoozedUntil != null) passed.lastOrNull() else fresh.lastOrNull()) ?: return null
    return DueTrigger(
      key = state.key,
      startedAt = start,
      plannedAt = snoozedUntil ?: shown.at,
      stageIndex = shown.stageIndex,
      repeatIndex = shown.repeatIndex,
      level = shown.level,
      merged = fresh.count { it != shown },
    )
  }

  /** The triggers of an occurrence, cut off where the next occurrence starts. */
  internal fun chainOf(
    spec: ItemSpec,
    key: String,
    start: Instant,
    zone: ZoneId,
  ): List<ChainTrigger> = StagePlanner.chain(spec.stages, start, endOf(spec, key, zone))

  internal fun endOf(spec: ItemSpec, key: String, zone: ZoneId): Instant? {
    val local = LocalTimes.parseKey(key) ?: return null
    return OccurrenceCalculator.after(spec.schedule, local, zone).firstOrNull()?.at
  }
}

/** The next moment at which an item has to be woken up. */
data class PlannedTrigger(val key: String, val at: Instant, val stageIndex: Int, val level: Level)

/** Finds the one trigger that has to be registered for an item. */
object TriggerPlanner {
  /** Bounds the search when many upcoming occurrences were completed in advance. */
  private const val MAX_SKIPPED = 1000

  fun next(spec: ItemSpec, state: ItemState, now: Instant, deviceZone: ZoneId): PlannedTrigger? {
    val zone = spec.timeZone.zone(deviceZone)
    val nowLocal = OccurrenceCalculator.localUntil(now, zone)
    val upcoming =
      OccurrenceCalculator.after(
          spec.schedule,
          maxOf(state.effectiveFrom(nowLocal), nowLocal),
          zone,
        )
        .take(MAX_SKIPPED)
        .filter { it.key !in state.occurrences }
        .firstNotNullOfOrNull { occurrence ->
          CatchUp.chainOf(spec, occurrence.key, occurrence.at, zone).firstOrNull()?.let {
            PlannedTrigger(occurrence.key, it.at, it.stageIndex, it.level)
          }
        }
    val running = state.open?.let { next(spec, it, zone) } ?: return upcoming
    return if (upcoming == null || running.at.isBefore(upcoming.at)) running else upcoming
  }

  private fun next(spec: ItemSpec, state: OccurrenceState, zone: ZoneId): PlannedTrigger? {
    val start = state.startedAt ?: return null
    val chain = CatchUp.chainOf(spec, state.key, start, zone)
    val snoozedUntil = state.snoozedUntil
    if (snoozedUntil != null) {
      val end = CatchUp.endOf(spec, state.key, zone)
      if (end != null && !snoozedUntil.isBefore(end)) return null
      val shown = chain.lastOrNull { !it.at.isAfter(snoozedUntil) } ?: return null
      return PlannedTrigger(state.key, snoozedUntil, shown.stageIndex, shown.level)
    }
    return chain
      .firstOrNull { state.progressAt == null || it.at.isAfter(state.progressAt) }
      ?.let { PlannedTrigger(state.key, it.at, it.stageIndex, it.level) }
  }
}
