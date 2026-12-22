package com.persistentalarm.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class TriggerPolicyTest {
  private val at = Instant.parse("2026-12-22T07:00:00Z")

  @Test
  fun `loud levels always use an alarm clock`() {
    assertEquals(TriggerMethod.ALARM_CLOCK, TriggerPolicy.choose(Level.LOUD, at, null, true))
    assertEquals(TriggerMethod.ALARM_CLOCK, TriggerPolicy.choose(Level.ALARM, at, null, true))
  }

  @Test
  fun `quiet levels use an alarm clock only shortly after another trigger`() {
    val before = at.minusSeconds(15 * 60)
    assertEquals(TriggerMethod.EXACT_WHILE_IDLE, TriggerPolicy.choose(Level.QUIET, at, null, true))
    assertEquals(TriggerMethod.EXACT_WHILE_IDLE, TriggerPolicy.choose(Level.QUIET, at, before, true))
    assertEquals(
      TriggerMethod.ALARM_CLOCK,
      TriggerPolicy.choose(Level.NORMAL, at, before.plusSeconds(1), true),
    )
  }

  @Test
  fun `without permission everything is inexact`() {
    Level.entries.forEach {
      assertEquals(TriggerMethod.INEXACT_WHILE_IDLE, TriggerPolicy.choose(it, at, at, false))
    }
  }
}
