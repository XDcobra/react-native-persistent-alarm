package com.persistentalarm.core

import java.time.Duration
import java.time.Instant

/** How a trigger is handed to the system. */
enum class TriggerMethod {
  /** Never delayed, leaves Doze, shows the alarm icon in the status bar. */
  ALARM_CLOCK,

  /** Exact, but limited to one trigger every few minutes per app while the device is in Doze. */
  EXACT_WHILE_IDLE,

  /** Best effort without the permission for exact alarms. */
  INEXACT_WHILE_IDLE,
}

object TriggerPolicy {
  /** Triggers that follow each other faster than this would be held back by Doze. */
  val DOZE_INTERVAL: Duration = Duration.ofMinutes(15)

  /**
   * [previousAt] is the trigger of this app that comes directly before this one, no matter whether
   * it already fired or is still planned.
   */
  fun choose(level: Level, at: Instant, previousAt: Instant?, exactAllowed: Boolean): TriggerMethod =
    when {
      !exactAllowed -> TriggerMethod.INEXACT_WHILE_IDLE
      level.rings -> TriggerMethod.ALARM_CLOCK
      previousAt != null && Duration.between(previousAt, at).abs() < DOZE_INTERVAL ->
        TriggerMethod.ALARM_CLOCK
      else -> TriggerMethod.EXACT_WHILE_IDLE
    }
}
