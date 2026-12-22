package com.persistentalarm.schedule

import android.app.AlarmManager
import android.content.Intent
import com.persistentalarm.core.Level
import com.persistentalarm.engine.RegistrationRequest
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
class AlarmSchedulerTest {
  private val context = RuntimeEnvironment.getApplication()
  private val system = shadowOf(context.getSystemService(AlarmManager::class.java))
  private val intents = AlarmIntents(context)
  private val scheduler = AlarmScheduler(context, intents)
  private val at = Instant.parse("2030-01-01T08:00:00Z")

  private fun request(id: String, at: Instant?, level: Level = Level.QUIET) =
    RegistrationRequest(id, at, if (at == null) null else level)

  private fun triggers(): Map<String, ShadowAlarmManager.ScheduledAlarm> =
    system.scheduledAlarms
      .filter { intentOf(it).action == AlarmIntents.ACTION_TRIGGER }
      .associateBy { checkNotNull(AlarmIntents.triggerId(intentOf(it))) }

  private fun checks() =
    system.scheduledAlarms.filter { intentOf(it).action == AlarmIntents.ACTION_CHECK }

  private fun intentOf(alarm: ShadowAlarmManager.ScheduledAlarm): Intent =
    shadowOf(alarm.operation).savedIntent

  @Test
  fun `loud levels use an alarm clock, quiet ones do not`() {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    val result =
      scheduler.sync(
        listOf(request("quiet", at), request("alarm", at.plusSeconds(3600), Level.ALARM)),
        null,
        null,
      )
    assertTrue(result.exact)
    assertNull(triggers().getValue("quiet").alarmClockInfo)
    assertNotNull(triggers().getValue("alarm").alarmClockInfo)
    assertEquals(at.toEpochMilli(), triggers().getValue("quiet").triggerAtMs)
  }

  @Test
  fun `ids that look alike never overwrite each other`() {
    // "Aa" and "BB" have the same hash code.
    val ids = listOf("Aa", "BB", "a/b", "a", "b", "a b", "ä?#%", "a%2Fb")
    assertEquals("Aa".hashCode(), "BB".hashCode())
    scheduler.sync(ids.map { request(it, at) }, null, null)
    assertEquals(ids.toSet(), triggers().keys)
  }

  @Test
  fun `a new time replaces the old trigger`() {
    scheduler.sync(listOf(request("a", at)), null, null)
    scheduler.sync(listOf(request("a", at.plusSeconds(60))), null, null)
    assertEquals(at.plusSeconds(60).toEpochMilli(), triggers().getValue("a").triggerAtMs)
    assertEquals(1, system.scheduledAlarms.size)
  }

  @Test
  fun `removing works for triggers of an earlier process`() {
    scheduler.sync(listOf(request("a", at), request("b", at)), null, null)
    AlarmScheduler(context, intents).remove("a")
    assertEquals(setOf("b"), triggers().keys)
    AlarmScheduler(context, intents).sync(listOf(request("b", null)), null, null)
    assertTrue(triggers().isEmpty())
  }

  @Test
  fun `a delivered trigger can be registered for the same time again`() {
    scheduler.sync(listOf(request("a", at)), null, null)
    system.scheduledAlarms.toList().forEach {
      context.getSystemService(AlarmManager::class.java).cancel(checkNotNull(it.operation))
    }
    scheduler.delivered("a")
    scheduler.sync(listOf(request("a", at)), null, null)
    assertEquals(setOf("a"), triggers().keys)
  }

  @Test
  fun `without permission the triggers are inexact and the result says so`() {
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    val result = scheduler.sync(listOf(request("a", at, Level.ALARM)), null, null)
    assertFalse(result.exact)
    assertNull(result.failure)
    assertNull(triggers().getValue("a").alarmClockInfo)
    assertTrue(triggers().getValue("a").isAllowWhileIdle)

    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    assertTrue(scheduler.sync(listOf(request("a", at, Level.ALARM)), null, null).exact)
    assertNotNull(triggers().getValue("a").alarmClockInfo)
  }

  @Test
  fun `the check is inexact, so taking away the permission does not delete it`() {
    scheduler.sync(listOf(request("a", at)), null, at.plusSeconds(60))
    val check = checks().single()
    assertEquals(at.plusSeconds(60).toEpochMilli(), check.triggerAtMs)
    assertTrue(check.windowLengthMs != 0L)
    scheduler.sync(listOf(request("a", at)), null, null)
    assertTrue(checks().isEmpty())
  }

  @Test
  fun `the limit of the system is respected and the nearest triggers win`() {
    val requests = (0 until 600).map { request("item-$it", at.plusSeconds(600L - it)) }
    assertNull(scheduler.sync(requests, null, at).failure)
    assertEquals(400, triggers().size)
    assertTrue("item-599" in triggers())
    assertFalse("item-0" in triggers())
    // The rest moves up.
    scheduler.sync(requests.take(300), null, at)
    assertEquals((0 until 300).map { "item-$it" }.toSet(), triggers().keys)
  }
}
