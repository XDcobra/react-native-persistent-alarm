package com.persistentalarm.engine

import com.persistentalarm.core.EventSource
import com.persistentalarm.core.Level
import com.persistentalarm.core.OccurrenceStatus
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.SpecParser
import com.persistentalarm.core.Stage
import com.persistentalarm.core.TestTexts
import com.persistentalarm.engine.EngineHarness.Companion.TODAY
import com.persistentalarm.engine.EngineHarness.Companion.TOMORROW
import com.persistentalarm.engine.EngineHarness.Companion.alarm
import com.persistentalarm.engine.EngineHarness.Companion.reminder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AlarmEngineTest {
  private val h = EngineHarness()
  private val engine
    get() = h.engine

  @After
  fun close() = h.database.close()

  /** Not an exception, so no safety net in the engine catches it. */
  private class ProcessDied : Error()

  private fun status(id: String, occurrence: String): OccurrenceStatus? =
    h.engine.items().first { it.spec.id == id }.state.occurrences[occurrence]?.status

  // The normal course

  @Test
  fun `a reminder goes through its stages until it is completed`() {
    val outcome = engine.schedule(reminder())
    assertEquals(h.instant(TODAY), outcome.next?.at)
    assertTrue(outcome.exact)

    h.runUntil("2026-12-22T08:45")
    assertEquals(listOf("fired", "fired"), h.types())
    assertEquals(Level.NORMAL, h.presenter.visible["plants"]?.content?.level)
    assertEquals(h.instant("2026-12-22T09:00"), h.registrar.triggers["plants"])

    engine.act("plants", TODAY, "done", true, EventSource.NOTIFICATION)
    assertEquals(listOf("fired", "fired", "completed"), h.types())
    assertTrue(h.presenter.visible.isEmpty())
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["plants"])

    h.runUntil("2026-12-23T07:59")
    assertEquals(3, h.events().size)
  }

  @Test
  fun `events say what was planned and what happened`() {
    engine.schedule(reminder())
    h.goTo("2026-12-22T08:00:02")
    engine.process(Cause.DELIVERY, "plants")
    val fired = h.events().single()
    assertEquals("plants", fired.getString("id"))
    assertEquals(TODAY, fired.getString("occurrence"))
    assertEquals(h.instant(TODAY).toEpochMilli(), fired.getLong("plannedAt"))
    assertEquals(h.instant("2026-12-22T08:00:02").toEpochMilli(), fired.getLong("at"))
    assertEquals("quiet", fired.getString("level"))
    assertEquals(0, fired.getInt("stage"))
  }

  @Test
  fun `an alarm rings and leaves nothing behind after it was stopped`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    assertEquals("Wake up", h.presenter.ringing?.title)
    assertTrue(engine.stop(EventSource.FULL_SCREEN, "wake-up", TODAY))
    assertNull(h.presenter.ringing)
    assertTrue(h.presenter.visible.isEmpty())
    assertEquals(OccurrenceStatus.ENDED, status("wake-up", TODAY))
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["wake-up"])
  }

  // Only completing completes

  @Test
  fun `stop, dismiss, snooze and timeout never complete`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T09:00")
    engine.stop(EventSource.NOTIFICATION, "plants", TODAY)
    engine.dismissed("plants", TODAY)
    engine.snooze("plants", 5, EventSource.NOTIFICATION)
    h.runUntil("2026-12-22T09:30")
    val ringing = checkNotNull(h.presenter.ringing)
    assertEquals(Level.ALARM, ringing.level)
    h.goTo("2026-12-22T09:40")
    engine.ringTimedOut(ringing.seq)

    assertEquals(0, h.count("completed"))
    listOf("stopped", "dismissed", "snoozed", "timeout").forEach {
      assertEquals(it, 1, h.count(it))
    }
    assertEquals(OccurrenceStatus.OPEN, status("plants", TODAY))
  }

  @Test
  fun `an action without completes does not complete and does not end the chain`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    engine.act("plants", TODAY, "later", false, EventSource.NOTIFICATION)
    engine.act("plants", TODAY, "later", false, EventSource.NOTIFICATION)
    assertEquals(listOf("fired", "action"), h.types())
    assertEquals(OccurrenceStatus.OPEN, status("plants", TODAY))
    assertEquals(h.instant("2026-12-22T08:30"), h.registrar.triggers["plants"])
  }

  @Test
  fun `stopping a reminder keeps it visible with its actions and the chain goes on`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T09:00")
    assertEquals(Level.LOUD, h.presenter.ringing?.level)
    engine.stop(EventSource.NOTIFICATION)
    assertNull(h.presenter.ringing)
    assertEquals(true, h.presenter.visible["plants"]?.silent)
    assertEquals(h.instant("2026-12-22T09:30"), h.registrar.triggers["plants"])
  }

  @Test
  fun `an answer right after the stop counts like one while it rings`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    engine.stop(EventSource.FULL_SCREEN, "wake-up", TODAY)
    engine.act("wake-up", TODAY, "up", true, EventSource.FULL_SCREEN)
    engine.act("wake-up", TODAY, "up", true, EventSource.FULL_SCREEN)
    assertEquals(listOf("fired", "stopped", "completed"), h.types())
    val completed = h.events().last()
    assertEquals("full-screen", completed.getString("source"))
    assertEquals("up", completed.getString("actionId"))
    assertEquals(OccurrenceStatus.COMPLETED, status("wake-up", TODAY))
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["wake-up"])
  }

  @Test
  fun `an answer after the stop of a reminder ends its chain, another action does not`() {
    val stages =
      listOf(Stage(0, "Water the plants", null, Level.ALARM), Stage(30, "Again", null, Level.ALARM))
    engine.schedule(reminder(stages = stages))
    h.runUntil(TODAY)
    engine.stop(EventSource.FULL_SCREEN, "plants", TODAY)
    engine.act("plants", TODAY, "later", false, EventSource.FULL_SCREEN)
    engine.act("plants", TODAY, "later", false, EventSource.FULL_SCREEN)
    assertEquals(listOf("fired", "stopped", "action"), h.types())
    assertEquals(h.instant("2026-12-22T08:30"), h.registrar.triggers["plants"])
    assertNotNull(h.presenter.visible["plants"])

    engine.act("plants", TODAY, "done", true, EventSource.FULL_SCREEN)
    assertEquals(1, h.count("completed"))
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["plants"])
    assertTrue(h.presenter.visible.isEmpty())
  }

  @Test
  fun `the end of level loud is no timeout`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T09:00")
    engine.ringTimedOut(checkNotNull(h.presenter.ringing).seq)
    assertEquals(0, h.count("timeout"))
    assertNotNull(h.presenter.visible["plants"])
  }

  @Test
  fun `an alarm nobody heard leaves a silent notification`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    h.goTo("2026-12-22T08:10")
    engine.ringTimedOut(checkNotNull(h.presenter.ringing).seq)
    assertEquals(listOf("fired", "timeout"), h.types())
    assertEquals(true, h.presenter.visible["wake-up"]?.missed)
  }

  // Exactly one completed event

  @Test
  fun `every way to complete counts only once`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T09:30")
    engine.act("plants", TODAY, "done", true, EventSource.FULL_SCREEN)
    engine.act("plants", TODAY, "done", true, EventSource.NOTIFICATION)
    assertFalse(engine.complete("plants", TODAY, EventSource.APP))
    engine.stop(EventSource.NOTIFICATION, "plants", TODAY)
    assertEquals(1, h.count("completed"))
    assertEquals(0, h.count("stopped"))
    assertNull(h.presenter.ringing)
  }

  @Test
  fun `many threads that complete at once give exactly one event`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    val threads = 16
    val pool = Executors.newFixedThreadPool(threads)
    try {
      repeat(20) { round ->
        val occurrence = LocalDate.of(2026, 12, 22).plusDays(round.toLong()).toString() + "T08:00"
        val barrier = CyclicBarrier(threads)
        // Two engines on one database, so the test does not depend on the lock of one engine.
        val other = AlarmEngine(h.store, FakeRegistrar(), h.presenter, h.clock) {}
        val results =
          pool.invokeAll(
            List(threads) { index ->
              Callable {
                barrier.await(10, TimeUnit.SECONDS)
                when (index % 4) {
                  0 -> engine.complete("plants", occurrence, EventSource.APP)
                  1 -> other.complete("plants", occurrence, EventSource.NOTIFICATION, "done")
                  2 -> h.store.transaction { false }
                  else -> engine.complete("plants", occurrence, EventSource.FULL_SCREEN, "done")
                }
              }
            }
          )
        assertEquals(1, results.count { it.get(30, TimeUnit.SECONDS) })
        val completed =
          h.events().filter {
            it.getString("type") == "completed" && it.getString("occurrence") == occurrence
          }
        assertEquals(1, completed.size)
      }
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `a stop and a completion at the same time never lose the completion`() {
    val pool = Executors.newFixedThreadPool(2)
    try {
      engine.schedule(reminder())
      repeat(20) { round ->
        val day = LocalDate.of(2026, 12, 22).plusDays(round.toLong())
        val occurrence = "${day}T08:00"
        h.runUntil("${day}T09:00")
        val barrier = CyclicBarrier(2)
        val tasks =
          listOf(
            Callable {
              barrier.await(10, TimeUnit.SECONDS)
              engine.stop(EventSource.NOTIFICATION, "plants", occurrence)
            },
            Callable {
              barrier.await(10, TimeUnit.SECONDS)
              engine.act("plants", occurrence, "done", true, EventSource.NOTIFICATION)
              true
            },
          )
        pool.invokeAll(tasks).forEach { it.get(30, TimeUnit.SECONDS) }
        assertEquals(OccurrenceStatus.COMPLETED, status("plants", occurrence))
        assertNull(h.presenter.ringing)
        assertNull(h.presenter.visible["plants"])
      }
      assertEquals(20, h.count("completed"))
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `an occurrence can be completed before it starts`() {
    engine.schedule(reminder())
    assertTrue(engine.complete("plants", TODAY, EventSource.APP))
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["plants"])
    h.runUntil("2026-12-22T12:00")
    assertEquals(listOf("completed"), h.types())
  }

  @Test
  fun `unknown items and occurrences are refused`() {
    engine.schedule(reminder())
    fun code(block: () -> Unit) = assertThrows(EngineException::class.java) { block() }.code
    assertEquals("E_UNKNOWN_ID", code { engine.complete("other", TODAY, EventSource.APP) })
    assertEquals(
      "E_UNKNOWN_OCCURRENCE",
      code { engine.complete("plants", "2026-12-22T08:01", EventSource.APP) },
    )
    assertEquals("E_NOTHING_TO_SNOOZE", code { engine.snooze("plants", 5, EventSource.APP) })
  }

  // Storing first

  @Test
  fun `an event is stored before anything is planned, shown or reported`() {
    engine.schedule(reminder())
    h.registrar.log.clear()
    var storedWhenReported = -1
    var loggedWhenReported = -1
    val watching =
      AlarmEngine(h.store, h.registrar, h.presenter, h.clock) {
        storedWhenReported = h.store.transaction { tx -> tx.events(10) }.size
        loggedWhenReported = h.registrar.log.size
      }
    h.goTo(TODAY)
    watching.process(Cause.DELIVERY, "plants")
    assertEquals(1, storedWhenReported)
    assertEquals(0, loggedWhenReported)
    // The next trigger comes before the notification.
    assertEquals("register", h.registrar.log.first())
    assertTrue(h.registrar.log.contains("show"))
  }

  @Test
  fun `a listener that throws changes nothing`() {
    val broken =
      AlarmEngine(h.store, h.registrar, h.presenter, h.clock) { throw IllegalStateException() }
    broken.schedule(reminder())
    h.goTo(TODAY)
    broken.process(Cause.DELIVERY, "plants")
    assertNotNull(h.presenter.visible["plants"])
    assertEquals(1, h.count("fired"))
  }

  // Problems while showing

  @Test
  fun `the next trigger is planned even when showing throws`() {
    engine.schedule(reminder())
    h.presenter.showError = IllegalStateException("no")
    h.runUntil(TODAY)
    assertEquals(h.instant("2026-12-22T08:30"), h.registrar.triggers["plants"])
    assertEquals(listOf("notification-failed"), h.reasons())
    // It is tried again soon.
    assertEquals(h.instant("2026-12-22T08:01"), h.registrar.checkAt)

    h.presenter.showError = null
    h.goTo("2026-12-22T08:01")
    engine.process(Cause.DELIVERY)
    assertNotNull(h.presenter.visible["plants"])
    assertEquals(1, h.count("fired"))
  }

  @Test
  fun `a notification that never works is given up after a few attempts`() {
    engine.schedule(reminder())
    h.presenter.showError = IllegalStateException("no")
    h.runUntil(TODAY)
    repeat(10) { engine.process(Cause.DELIVERY) }
    assertEquals(5, h.count("degraded"))
    assertEquals(h.instant("2026-12-22T08:30"), h.registrar.triggers["plants"])
  }

  @Test
  fun `a crash between storing and showing loses nothing`() {
    engine.schedule(reminder())
    h.goTo(TODAY)
    val dying =
      object : Presenter by h.presenter {
        override fun show(content: AlertContent, silent: Boolean, missed: Boolean): String? =
          throw ProcessDied()
      }
    assertThrows(ProcessDied::class.java) {
      AlarmEngine(h.store, h.registrar, dying, h.clock) {}.process(Cause.DELIVERY)
    }
    assertTrue(h.presenter.visible.isEmpty())
    h.restartAt("2026-12-22T08:01")
    assertNotNull(h.presenter.visible["plants"])
    assertEquals(1, h.count("fired"))
  }

  @Test
  fun `an insistent notification takes over when the service cannot start`() {
    engine.schedule(alarm())
    h.presenter.ringError = "foreground-service-not-allowed"
    h.runUntil(TODAY)
    assertEquals("Wake up", h.presenter.backup?.title)
    assertEquals(listOf("foreground-service-not-allowed"), h.reasons())
    engine.stop(EventSource.NOTIFICATION, "wake-up", TODAY)
    assertNull(h.presenter.backup)
    assertEquals(1, h.count("stopped"))
  }

  @Test
  fun `an insistent notification takes over when the service fails later`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    val seq = checkNotNull(h.presenter.ringing).seq
    engine.ringFailed(seq, "sound-failed")
    engine.ringFailed(seq, "sound-failed")
    assertNotNull(h.presenter.backup)
    assertEquals(listOf("sound-failed"), h.reasons())
  }

  @Test
  fun `blocked notifications are reported`() {
    h.presenter.problem = "notifications-disabled"
    engine.schedule(reminder())
    engine.schedule(alarm())
    h.runUntil(TODAY)
    assertEquals(listOf("notifications-disabled", "notifications-disabled"), h.reasons())
  }

  @Test
  fun `one broken item does not hold back the others`() {
    engine.schedule(reminder(id = "a"))
    engine.schedule(reminder(id = "b"))
    h.database.writableDatabase.execSQL("UPDATE specs SET json = '{}' WHERE id = 'a'")
    h.goTo(TODAY)
    engine.process(Cause.DELIVERY)
    engine.process(Cause.DELIVERY)
    assertNotNull(h.presenter.visible["b"])
    assertEquals(listOf("item-unreadable"), h.reasons())
    // It stays stored for an app version that can read it.
    assertTrue(h.store.transaction { it.exists("a") })
    assertEquals(setOf("b"), h.registrar.triggers.keys)
  }

  // Exactness

  @Test
  fun `inexact triggers are part of the result and lost permission is an event`() {
    h.registrar.exact = false
    assertFalse(engine.schedule(reminder()).exact)
    assertEquals(0, h.count("degraded"))
    h.registrar.exact = true
    engine.process(Cause.RESTART)
    h.registrar.exact = false
    engine.process(Cause.DELIVERY)
    engine.process(Cause.DELIVERY)
    assertEquals(listOf("exact-alarms-not-allowed"), h.reasons())
  }

  @Test
  fun `a refused registration is reported once and tried again`() {
    h.registrar.failure = IllegalStateException("too many")
    assertEquals("IllegalStateException", engine.schedule(reminder()).failure)
    assertEquals(listOf("registration-failed"), h.reasons())
    h.registrar.failure = null
    engine.process(Cause.RESTART)
    assertEquals(h.instant(TODAY), h.registrar.triggers["plants"])
    assertEquals(1, h.count("degraded"))
  }

  @Test
  fun `the check brings back a trigger that the system has deleted`() {
    engine.schedule(alarm())
    assertEquals(h.instant("2026-12-22T08:01"), h.registrar.checkAt)
    h.registrar.triggers = emptyMap()
    h.registrar.exact = false
    // The inexact check may be an hour late.
    h.goTo("2026-12-22T09:01")
    engine.process(Cause.DELIVERY)
    assertNotNull(h.presenter.ringing)
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["wake-up"])
  }

  // Undo

  @Test
  fun `undo plans the next future stage and fires nothing right away`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T08:10")
    engine.complete("plants", TODAY, EventSource.APP)
    val shown = h.presenter.shows.size
    // The stage at 08:30 passes while the occurrence is completed.
    h.runUntil("2026-12-22T08:40")
    assertTrue(engine.undoComplete("plants", TODAY))
    engine.process(Cause.RESTART)
    assertEquals(shown, h.presenter.shows.size)
    assertEquals(h.instant("2026-12-22T09:00"), h.registrar.triggers["plants"])
    assertEquals(listOf("fired", "completed", "reopened"), h.types())

    h.runUntil("2026-12-22T09:00")
    assertEquals(Level.LOUD, h.presenter.ringing?.level)
    engine.complete("plants", TODAY, EventSource.APP)
    assertEquals(2, h.count("completed"))
  }

  @Test
  fun `undo of an occurrence in the future restores it completely`() {
    engine.schedule(reminder())
    engine.complete("plants", TODAY, EventSource.APP)
    assertTrue(engine.undoComplete("plants", TODAY))
    assertEquals(h.instant(TODAY), h.registrar.triggers["plants"])
    assertFalse(engine.undoComplete("plants", TODAY))
    assertEquals(1, h.count("reopened"))
  }

  @Test
  fun `undo of an old occurrence brings no old stages back`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    engine.complete("plants", TODAY, EventSource.APP)
    h.runUntil("2026-12-23T08:10")
    engine.undoComplete("plants", TODAY)
    assertEquals(OccurrenceStatus.EXPIRED, status("plants", TODAY))
    assertEquals(OccurrenceStatus.OPEN, status("plants", TOMORROW))
    assertEquals(h.instant("2026-12-23T08:30"), h.registrar.triggers["plants"])
  }

  @Test
  fun `undo of an alarm does not ring again`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    engine.act("wake-up", TODAY, "up", true, EventSource.FULL_SCREEN)
    h.goTo("2026-12-22T08:02")
    engine.undoComplete("wake-up", TODAY)
    engine.process(Cause.RESTART)
    assertNull(h.presenter.ringing)
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["wake-up"])
  }

  // Scheduling again

  @Test
  fun `scheduling again does not fire past stages`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T08:10")
    val stages = listOf(Stage(0, "Changed", null, Level.QUIET), Stage(5, "Changed", null, Level.ALARM))
    engine.schedule(reminder(stages = stages + Stage(45, "Changed", null, Level.NORMAL)))
    engine.process(Cause.RESTART)
    assertNull(h.presenter.ringing)
    assertEquals(1, h.count("fired"))
    assertEquals(h.instant("2026-12-22T08:45"), h.registrar.triggers["plants"])
  }

  @Test
  fun `scheduling again keeps the completion of the current occurrence`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    engine.complete("plants", TODAY, EventSource.APP)
    h.goTo("2026-12-22T08:05")
    engine.schedule(reminder(stages = listOf(Stage(0, "Changed", null, Level.QUIET, 10, 20))))
    assertEquals(OccurrenceStatus.COMPLETED, status("plants", TODAY))
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["plants"])
  }

  @Test
  fun `the same options change nothing, so an app may schedule at every start`() {
    engine.schedule(reminder())
    h.goTo("2026-12-22T08:00:01")
    // The trigger is on its way while the app starts and schedules again.
    engine.schedule(reminder())
    engine.process(Cause.DELIVERY, "plants")
    assertEquals(1, h.count("fired"))
  }

  @Test
  fun `a new schedule without the running occurrence closes it visibly`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    h.goTo("2026-12-22T08:05")
    engine.schedule(reminder(schedule = EngineHarness.DAILY.copy(time = LocalTime.of(9, 0))))
    assertTrue(h.presenter.visible.isEmpty())
    val expired = h.events().last()
    assertEquals("expired", expired.getString("type"))
    assertEquals("replaced", expired.getString("reason"))
    assertEquals(h.instant("2026-12-22T09:00"), h.registrar.triggers["plants"])
  }

  @Test
  fun `a schedule without a future is refused and changes nothing`() {
    engine.schedule(reminder())
    val past = Schedule.Once(LocalDateTime.parse("2026-12-22T06:59"))
    val error =
      assertThrows(EngineException::class.java) { engine.schedule(reminder(schedule = past)) }
    assertEquals("E_NO_FUTURE_OCCURRENCE", error.code)
    assertEquals(EngineHarness.DAILY, engine.items().single().spec.schedule)
    assertEquals(h.instant(TODAY), h.registrar.triggers["plants"])
  }

  @Test
  fun `a one time item is over after its last stage`() {
    engine.schedule(
      reminder(
        schedule = Schedule.Once(LocalDateTime.parse(TODAY)),
        stages = listOf(Stage(0, "Team stand-up", null, Level.NORMAL)),
      )
    )
    h.runUntil("2026-12-22T12:00")
    assertTrue(h.registrar.triggers.isEmpty())
    assertTrue(engine.complete("plants", TODAY, EventSource.APP))
  }

  // Cancel

  @Test
  fun `cancel removes trigger, sound and notification but keeps events`() {
    engine.schedule(alarm())
    engine.schedule(reminder())
    h.runUntil(TODAY)
    assertNotNull(h.presenter.ringing)
    engine.cancel("wake-up")
    engine.cancel("plants")
    engine.cancel("never-existed")
    assertNull(h.presenter.ringing)
    assertTrue(h.presenter.visible.isEmpty())
    assertTrue(h.registrar.triggers.isEmpty())
    assertTrue(engine.items().isEmpty())
    assertEquals(listOf("fired", "fired"), h.types())
    // Late reactions and triggers of a removed item do nothing.
    engine.process(Cause.DELIVERY, "wake-up")
    engine.act("wake-up", TODAY, "up", true, EventSource.NOTIFICATION)
    engine.dismissed("wake-up", TODAY)
    assertEquals(2, h.events().size)
  }

  @Test
  fun `cancel ends a test that rings, and a planned one never rings`() {
    val texts = TestTexts("Test", "How it looks", "Done")
    val options = """{"inSeconds":10,"level":"alarm"}"""
    engine.schedule(SpecParser().parseTest(options, texts, h.clock.now))
    h.runUntil("2026-12-22T07:01")
    assertEquals("__test", h.presenter.ringing?.id)
    engine.cancel("__test")
    assertNull(h.presenter.ringing)
    assertTrue(h.presenter.visible.isEmpty())
    assertTrue(h.registrar.triggers.isEmpty())

    engine.schedule(SpecParser().parseTest(options, texts, h.clock.now))
    engine.cancel("__test")
    h.runUntil("2026-12-22T07:30")
    // Android may still deliver a trigger that was on its way.
    engine.process(Cause.DELIVERY, "__test")
    assertEquals(1, h.presenter.rings.size)
    assertEquals(listOf("fired"), h.types())
  }

  // Delivery of events

  @Test
  fun `events stay until they are acknowledged`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T09:30")
    val first = engine.events(2)
    assertEquals(2, first.size)
    assertEquals(first, engine.events(2))
    engine.acknowledge(first.map { it.eventId })
    val rest = engine.events(100)
    assertEquals(2, rest.size)
    assertTrue(rest.none { it in first })
    engine.acknowledge(rest.map { it.eventId })
    engine.acknowledge(rest.map { it.eventId })
    assertTrue(engine.events(100).isEmpty())
  }

  @Test
  fun `event ids are unique`() {
    engine.schedule(reminder())
    h.runUntil("2027-01-20T12:00")
    val ids = h.events().map { it.getString("eventId") }
    assertTrue(ids.size > 100)
    assertEquals(ids.size, ids.toSet().size)
  }

  // Ringing

  @Test
  fun `two alarms at the same time ring one after the other`() {
    engine.schedule(alarm(id = "a"))
    engine.schedule(alarm(id = "b"))
    h.runUntil(TODAY)
    assertEquals("a", h.presenter.ringing?.id)
    assertEquals(true, h.presenter.visible["b"]?.silent)
    // A late tap for another item does not stop this one.
    assertFalse(engine.stop(EventSource.NOTIFICATION, "b", TODAY))
    engine.stop(EventSource.NOTIFICATION, "a", TODAY)
    assertEquals("b", h.presenter.ringing?.id)
    engine.stop(EventSource.NOTIFICATION, "b", TODAY)
    assertNull(h.presenter.ringing)
    assertEquals(2, h.count("stopped"))
  }

  @Test
  fun `ringing continues for the remaining time after the process was killed`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    h.restartAt("2026-12-22T08:03", reboot = false)
    assertEquals(2, h.presenter.rings.size)
    assertEquals(1, h.count("fired"))
    h.restartAt("2026-12-22T08:11", reboot = false)
    assertNull(h.presenter.ringing)
    assertEquals(1, h.count("timeout"))
  }

  @Test
  fun `a snoozed alarm rings again`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    engine.snooze("wake-up", 10, EventSource.FULL_SCREEN)
    assertNull(h.presenter.ringing)
    assertEquals(h.instant("2026-12-22T08:10"), h.registrar.triggers["wake-up"])
    h.runUntil("2026-12-22T08:10")
    assertNotNull(h.presenter.ringing)
    assertEquals(listOf("fired", "snoozed", "fired"), h.types())
  }

  @Test
  fun `a quieter stage does not silence a ringing alarm of the same item`() {
    val stages = listOf(Stage(0, "Now", null, Level.ALARM), Stage(5, "Later", null, Level.QUIET))
    engine.schedule(reminder(stages = stages))
    h.runUntil("2026-12-22T08:05")
    assertNotNull(h.presenter.ringing)
    assertEquals(2, h.count("fired"))
  }

  // Reboot, time zones and clocks

  @Test
  fun `after a reboot only the latest due stage is shown and the chain continues`() {
    engine.schedule(reminder())
    h.restartAt("2026-12-22T08:40")
    assertEquals(1, h.presenter.shows.size)
    assertEquals(Level.NORMAL, h.presenter.visible["plants"]?.content?.level)
    assertEquals(1, h.events().single().getInt("merged"))
    assertEquals(h.instant("2026-12-22T09:00"), h.registrar.triggers["plants"])
  }

  @Test
  fun `a reboot restores a notification silently`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T08:31")
    h.restartAt("2026-12-22T08:35")
    assertEquals(true, h.presenter.visible["plants"]?.silent)
    assertEquals(2, h.count("fired"))
  }

  @Test
  fun `a dismissed notification does not come back after a reboot`() {
    engine.schedule(reminder())
    h.runUntil("2026-12-22T08:31")
    engine.dismissed("plants", TODAY)
    h.presenter.visible.clear()
    h.restartAt("2026-12-22T08:35")
    assertTrue(h.presenter.visible.isEmpty())
  }

  @Test
  fun `an alarm that was missed long ago does not ring but is reported and visible`() {
    engine.schedule(alarm())
    h.restartAt("2026-12-22T08:30")
    assertNull(h.presenter.ringing)
    assertEquals(listOf("missed"), h.types())
    assertEquals(true, h.presenter.visible["wake-up"]?.missed)
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["wake-up"])
  }

  @Test
  fun `an alarm that is a little late after a reboot still rings`() {
    engine.schedule(alarm())
    h.restartAt("2026-12-22T08:09")
    assertNotNull(h.presenter.ringing)
  }

  @Test
  fun `flying west does not repeat a completed occurrence`() {
    engine.schedule(reminder())
    h.runUntil(TODAY)
    engine.complete("plants", TODAY, EventSource.APP)
    h.clock.zone = ZoneId.of("America/New_York")
    engine.process(Cause.RESTART)
    assertEquals(h.instant(TOMORROW), h.registrar.triggers["plants"])
    h.runUntil("2026-12-22T23:00")
    assertEquals(1, h.count("fired"))
  }

  @Test
  fun `a clock set back during an alarm does not make it ring forever`() {
    engine.schedule(alarm())
    h.runUntil(TODAY)
    h.goTo("2026-12-22T07:30")
    engine.process(Cause.RESTART)
    engine.ringTimedOut(checkNotNull(h.presenter.ringing).seq)
    assertNull(h.presenter.ringing)
    assertEquals(h.instant(TODAY), h.registrar.triggers["wake-up"])
  }

  @Test
  fun `a year of daily reminders gives one completed event per day`() {
    engine.schedule(reminder())
    var day = LocalDate.of(2026, 12, 22)
    repeat(366) {
      h.runUntil("${day}T08:45")
      engine.complete("plants", "${day}T08:00", EventSource.NOTIFICATION)
      engine.acknowledge(engine.events(1000).filterNot { "completed" in it.json }.map { it.eventId })
      day = day.plusDays(1)
    }
    assertEquals(366, h.count("completed"))
    assertEquals(366, h.events().map { it.getString("occurrence") }.toSet().size)
    // Old occurrences do not pile up.
    assertTrue(engine.items().single().state.occurrences.size <= 201)
  }
}
