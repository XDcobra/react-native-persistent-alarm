package com.persistentalarm.core

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchUpTest {
  private val berlin = ZoneId.of("Europe/Berlin")
  private val newYork = ZoneId.of("America/New_York")
  private val dubai = ZoneId.of("Asia/Dubai")
  private val daily = Schedule.Weekly(LocalTime.of(8, 0), DayOfWeek.entries.toSet())
  private val done = Action("done", "Done", completes = true)

  private val reminder =
    ReminderSpec(
      id = "plants",
      schedule = daily,
      stages =
        listOf(
          Stage(0, "Water the plants", null, Level.QUIET),
          Stage(30, "Water the plants", null, Level.NORMAL),
          Stage(60, "Water the plants", null, Level.LOUD),
        ),
      actions = listOf(done),
    )
  private val alarm = AlarmSpec(id = "wake-up", schedule = daily, title = "Wake up")

  private val fresh = ItemState(activeFrom = LocalDateTime.parse("2026-12-21T12:00"))

  private fun at(local: String, zone: ZoneId = berlin): Instant =
    LocalDateTime.parse(local).atZone(zone).toInstant()

  private fun evaluate(
    spec: ItemSpec,
    state: ItemState,
    now: Instant,
    zone: ZoneId = berlin,
    delay: Duration = CatchUp.MAX_ALARM_DELAY,
  ) = CatchUp.evaluate(spec, state, now, zone, delay)

  private fun open(key: String, progress: String?, zone: ZoneId = berlin) =
    OccurrenceState(
      key,
      OccurrenceStatus.OPEN,
      startedAt = at(key, zone),
      progressAt = progress?.let { at(it, zone) },
    )

  private fun ItemState.with(vararg occurrences: OccurrenceState) =
    copy(occurrences = this.occurrences + occurrences.associateBy { it.key })

  @Test
  fun `nothing happens before the first occurrence`() {
    val plan = evaluate(reminder, fresh, at("2026-12-22T07:59"))
    assertEquals(CatchUpPlan(), plan)
    val next = TriggerPlanner.next(reminder, fresh, at("2026-12-22T07:59"), berlin)
    assertEquals(PlannedTrigger("2026-12-22T08:00", at("2026-12-22T08:00"), 0, Level.QUIET), next)
  }

  @Test
  fun `an occurrence on time shows its first stage`() {
    val plan = evaluate(reminder, fresh, at("2026-12-22T08:00"))
    assertEquals("2026-12-22T08:00", plan.opened?.key)
    assertEquals(0, plan.due?.stageIndex)
    assertEquals(0, plan.due?.merged)
  }

  @Test
  fun `after downtime only the latest due stage is shown`() {
    val state = fresh.with(open("2026-12-22T08:00", "2026-12-22T08:00"))
    val plan = evaluate(reminder, state, at("2026-12-22T09:10"))
    assertEquals(2, plan.due?.stageIndex)
    assertEquals(at("2026-12-22T09:00"), plan.due?.plannedAt)
    assertEquals(1, plan.due?.merged)
    assertTrue(plan.expired.isEmpty())
  }

  @Test
  fun `the chain continues with the remaining stages after downtime`() {
    val state = fresh.with(open("2026-12-22T08:00", "2026-12-22T08:40"))
    val next = TriggerPlanner.next(reminder, state, at("2026-12-22T08:40"), berlin)
    assertEquals(at("2026-12-22T09:00"), next?.at)
    assertEquals(Level.LOUD, next?.level)
  }

  @Test
  fun `the next occurrence expires an open chain`() {
    val state = fresh.with(open("2026-12-22T08:00", "2026-12-22T09:00"))
    val plan = evaluate(reminder, state, at("2026-12-23T08:00"))
    assertEquals(listOf("2026-12-22T08:00"), plan.expired.map { it.key })
    assertEquals("2026-12-23T08:00", plan.due?.key)
  }

  @Test
  fun `days without power expire except for the latest one`() {
    val plan = evaluate(reminder, fresh, at("2026-12-25T08:05"))
    assertEquals(
      listOf("2026-12-22T08:00", "2026-12-23T08:00", "2026-12-24T08:00"),
      plan.expired.map { it.key },
    )
    assertEquals("2026-12-25T08:00", plan.due?.key)
  }

  @Test
  fun `an alarm rings when it is at most ten minutes late`() {
    val onTime = evaluate(alarm, fresh, at("2026-12-22T08:10"))
    assertEquals(Level.ALARM, onTime.due?.level)
    assertNull(onTime.tooLate)

    val late = evaluate(alarm, fresh, at("2026-12-22T08:10").plusSeconds(1))
    assertNull(late.due)
    assertEquals("2026-12-22T08:00", late.tooLate?.key)
  }

  @Test
  fun `a delayed delivery still rings`() {
    val plan =
      evaluate(alarm, fresh, at("2026-12-22T09:05"), delay = CatchUp.MAX_DELIVERY_DELAY)
    assertEquals("2026-12-22T08:00", plan.due?.key)
  }

  @Test
  fun `older alarms are missed`() {
    val plan = evaluate(alarm, fresh, at("2026-12-24T08:01"))
    assertEquals(listOf("2026-12-22T08:00", "2026-12-23T08:00"), plan.missed.map { it.key })
    assertEquals("2026-12-24T08:00", plan.due?.key)
  }

  @Test
  fun `a completed occurrence never fires again after a time zone change`() {
    val completed =
      OccurrenceState("2026-12-22T08:00", OccurrenceStatus.COMPLETED, at("2026-12-22T08:00"))
    val state = fresh.with(completed)
    // Flying west: it becomes 08:00 on the same day for a second time.
    val now = at("2026-12-22T08:00", newYork)
    val plan = evaluate(reminder, state, now, newYork)
    assertNull(plan.due)
    assertNull(plan.opened)
    val next = TriggerPlanner.next(reminder, state, now, newYork)
    assertEquals("2026-12-23T08:00", next?.key)
    assertEquals(at("2026-12-23T08:00", newYork), next?.at)
  }

  @Test
  fun `an open chain keeps its rhythm after a time zone change`() {
    val state = fresh.with(open("2026-12-22T08:00", "2026-12-22T08:00"))
    val now = at("2026-12-22T08:10")
    assertNull(evaluate(reminder, state, now, newYork).due)
    assertEquals(
      at("2026-12-22T08:30"),
      TriggerPlanner.next(reminder, state, now, newYork)?.at,
    )
  }

  @Test
  fun `flying east past the planned time shows the reminder at once`() {
    // 07:50 in Berlin is 10:50 in Dubai.
    val plan = evaluate(reminder, fresh, at("2026-12-22T07:50"), dubai)
    assertEquals("2026-12-22T08:00", plan.due?.key)
    assertEquals(2, plan.due?.stageIndex)
  }

  @Test
  fun `an item scheduled in the east fires on the same day in the west`() {
    val state = ItemState(activeFrom = LocalDateTime.parse("2026-12-22T10:00"))
    val now = at("2026-12-22T10:05")
    val plan = evaluate(reminder, state, now, newYork)
    assertEquals(LocalDateTime.parse("2026-12-22T04:05"), plan.activeFromLow)
    val moved = state.copy(activeFromLow = plan.activeFromLow)
    assertEquals(
      "2026-12-22T08:00",
      TriggerPlanner.next(reminder, moved, now, newYork)?.key,
    )
    assertEquals(
      "2026-12-22T08:00",
      evaluate(reminder, moved, at("2026-12-22T11:00", newYork), newYork).due?.key,
    )
  }

  @Test
  fun `a fixed time zone ignores the device`() {
    val fixed = reminder.copy(timeZone = TimeZonePolicy.Fixed(berlin))
    val next = TriggerPlanner.next(fixed, fresh, at("2026-12-22T07:00"), newYork)
    assertEquals(at("2026-12-22T08:00"), next?.at)
  }

  @Test
  fun `a clock that was ahead does not swallow the real occurrence`() {
    // The clock was one day ahead, the alarm of tomorrow rang, then the clock was corrected.
    val ended =
      OccurrenceState("2026-12-23T08:00", OccurrenceStatus.ENDED, at("2026-12-23T08:00"))
    val state = fresh.with(ended)
    val now = at("2026-12-22T09:00")
    val plan = evaluate(alarm, state, now)
    assertEquals(listOf("2026-12-23T08:00"), plan.reset)
    val corrected = state.copy(occurrences = state.occurrences - plan.reset.toSet())
    val next = TriggerPlanner.next(alarm, corrected, now, berlin)
    assertEquals("2026-12-23T08:00", next?.key)
  }

  @Test
  fun `a clock that was not set yet changes nothing`() {
    val state = fresh.with(open("2026-12-22T08:00", "2026-12-22T08:00"))
    val plan = evaluate(reminder, state, Instant.parse("1970-01-01T00:01:00Z"))
    assertTrue(plan.reset.isEmpty())
    assertNull(plan.activeFromLow)
    assertNull(plan.due)
  }

  @Test
  fun `an item scheduled with a clock far ahead still fires after the correction`() {
    val state = ItemState(activeFrom = LocalDateTime.parse("2030-01-01T00:00"))
    val now = at("2026-12-22T07:00")
    val low = evaluate(alarm, state, now).activeFromLow
    val corrected = state.copy(activeFromLow = low)
    assertEquals("2026-12-22T08:00", TriggerPlanner.next(alarm, corrected, now, berlin)?.key)
    assertEquals(
      "2026-12-22T08:00",
      evaluate(alarm, corrected, at("2026-12-22T08:00")).due?.key,
    )
  }

  @Test
  fun `a snooze moves the next trigger and then the chain goes on`() {
    val snoozed =
      open("2026-12-22T08:00", "2026-12-22T08:00").copy(snoozedUntil = at("2026-12-22T08:45"))
    val state = fresh.with(snoozed)
    assertEquals(
      at("2026-12-22T08:45"),
      TriggerPlanner.next(reminder, state, at("2026-12-22T08:05"), berlin)?.at,
    )
    assertNull(evaluate(reminder, state, at("2026-12-22T08:31")).due)
    val plan = evaluate(reminder, state, at("2026-12-22T08:45"))
    assertEquals(1, plan.due?.stageIndex)
    assertEquals(at("2026-12-22T08:45"), plan.due?.plannedAt)
    val after = fresh.with(open("2026-12-22T08:00", "2026-12-22T08:45"))
    assertEquals(
      at("2026-12-22T09:00"),
      TriggerPlanner.next(reminder, after, at("2026-12-22T08:45"), berlin)?.at,
    )
  }

  @Test
  fun `a snooze never reaches past the next occurrence`() {
    val snoozed =
      open("2026-12-22T08:00", "2026-12-22T08:00").copy(snoozedUntil = at("2026-12-23T09:00"))
    val state = fresh.with(snoozed)
    val next = TriggerPlanner.next(reminder, state, at("2026-12-22T08:05"), berlin)
    assertEquals("2026-12-23T08:00", next?.key)
  }

  @Test
  fun `an occurrence completed in advance is skipped but still ends the chain before it`() {
    val state =
      fresh.with(
        open("2026-12-22T08:00", "2026-12-22T09:00"),
        OccurrenceState("2026-12-23T08:00", OccurrenceStatus.COMPLETED),
      )
    assertEquals(
      "2026-12-24T08:00",
      TriggerPlanner.next(reminder, state, at("2026-12-22T10:00"), berlin)?.key,
    )
    val plan = evaluate(reminder, state, at("2026-12-23T08:00"))
    assertNull(plan.due)
    assertEquals(listOf("2026-12-22T08:00"), plan.expired.map { it.key })
  }

  @Test
  fun `a first stage after the planned time opens the occurrence without showing it`() {
    val later = reminder.copy(stages = listOf(Stage(15, "Team stand-up", null, Level.NORMAL)))
    val state = fresh.with(open("2026-12-21T08:00", "2026-12-21T08:15"))
    val plan = evaluate(later, state, at("2026-12-22T08:05"))
    assertEquals("2026-12-22T08:00", plan.opened?.key)
    assertEquals(listOf("2026-12-21T08:00"), plan.expired.map { it.key })
    assertNull(plan.due)
  }

  @Test
  fun `triggers of a whole year never repeat and never skip a day`() {
    // Walks from trigger to trigger like the real thing, through both daylight saving changes.
    val spec = alarm.copy(schedule = Schedule.Weekly(LocalTime.of(2, 30), DayOfWeek.entries.toSet()))
    var state = ItemState(activeFrom = LocalDateTime.parse("2026-01-01T00:00"))
    var now = at("2026-01-01T00:00")
    val fired = mutableListOf<String>()
    repeat(365) {
      val next = checkNotNull(TriggerPlanner.next(spec, state, now, berlin))
      assertTrue(next.at.isAfter(now))
      now = next.at
      val due = checkNotNull(evaluate(spec, state, now).due)
      fired += due.key
      state =
        state.with(OccurrenceState(due.key, OccurrenceStatus.ENDED, due.startedAt, progressAt = now))
    }
    assertEquals(365, fired.toSet().size)
    assertEquals("2026-12-31T02:30", fired.last())
  }
}
