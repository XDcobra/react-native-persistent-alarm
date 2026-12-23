package com.persistentalarm

import android.app.NotificationManager
import com.persistentalarm.core.Action
import com.persistentalarm.core.EventSource
import com.persistentalarm.core.Level
import com.persistentalarm.core.ReminderSpec
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.Stage
import com.persistentalarm.core.TimeZonePolicy
import com.persistentalarm.store.AlarmDatabase
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

/** What native code of the app can do without React Native. */
@RunWith(RobolectricTestRunner::class)
class PersistentAlarmTest {
  private val context = RuntimeEnvironment.getApplication()
  private val events = mutableListOf<PersistentAlarm.Event>()
  private val listener = PersistentAlarm.Listener { events += it }
  private val occurrence = "2090-01-01T08:00"

  @Before
  fun start() {
    forgetProcess()
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
    AlarmRuntime.get(context)
      .engine
      .schedule(
        ReminderSpec(
          id = "plants",
          schedule = Schedule.Once(LocalDateTime.parse(occurrence)),
          timeZone = TimeZonePolicy.Fixed(ZoneOffset.UTC),
          stages = listOf(Stage(0, "Water the plants", null, Level.QUIET)),
          actions = listOf(Action("done", "Done", true)),
        )
      )
    PersistentAlarm.addListener(listener)
  }

  @After
  fun stop() {
    PersistentAlarm.removeListener(listener)
    AlarmDatabase.get(context).close()
    forgetProcess()
  }

  private fun forgetProcess() {
    listOf(AlarmRuntime::class.java, AlarmDatabase::class.java).forEach { type ->
      type.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }
  }

  @Test
  fun `completes and takes it back, each only once`() {
    assertTrue(PersistentAlarm.complete(context, "plants", occurrence))
    assertFalse(PersistentAlarm.complete(context, "plants", occurrence))
    assertTrue(PersistentAlarm.undoComplete(context, "plants", occurrence))
    assertFalse(PersistentAlarm.undoComplete(context, "plants", occurrence))
    assertEquals(listOf("completed", "reopened"), events.map { it.type })
    assertEquals(listOf("app", "app"), events.map { it.source })
  }

  @Test
  fun `changes nothing for an item or an occurrence that the phone does not know`() {
    assertFalse(PersistentAlarm.complete(context, "nobody", occurrence))
    assertFalse(PersistentAlarm.complete(context, "plants", "2090-01-02T08:00"))
    assertFalse(PersistentAlarm.undoComplete(context, "plants", "not a time"))
    assertEquals(emptyList<PersistentAlarm.Event>(), events)
  }

  @Test
  fun `tells about a tap on a notification`() {
    AlarmRuntime.get(context)
      .engine
      .act("plants", occurrence, "done", true, EventSource.NOTIFICATION)
    val event = events.single()
    assertEquals("completed", event.type)
    assertEquals("plants", event.id)
    assertEquals(occurrence, event.occurrence)
    assertEquals("notification", event.source)
    assertEquals("done", event.actionId)
  }

  @Test
  fun `a listener that fails holds up nobody`() {
    val broken = PersistentAlarm.Listener { error("broken") }
    PersistentAlarm.removeListener(listener)
    PersistentAlarm.addListener(broken)
    PersistentAlarm.addListener(listener)
    try {
      assertTrue(PersistentAlarm.complete(context, "plants", occurrence))
      assertEquals(1, events.size)
    } finally {
      PersistentAlarm.removeListener(broken)
    }
  }
}
