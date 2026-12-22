package com.persistentalarm.reliability

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import com.persistentalarm.core.AlarmSpec
import com.persistentalarm.core.Level
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.Sound
import com.persistentalarm.core.Stage
import com.persistentalarm.engine.EngineHarness.Companion.reminder
import com.persistentalarm.notify.ChannelKind
import com.persistentalarm.notify.Channels
import com.persistentalarm.schedule.AlarmIntents
import com.persistentalarm.schedule.AlarmScheduler
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
class ReliabilityTest {
  private val context = RuntimeEnvironment.getApplication()
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val channels = Channels(context)
  private val checker =
    ReliabilityChecker(context, channels, AlarmScheduler(context, AlarmIntents(context)))
  private val opener = SettingsOpener(context, channels)

  @Before
  fun allowEverything() {
    shadowOf(manager).setNotificationsEnabled(true)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
  }

  private fun statuses() = checker.report().associate { it.id to it.status }

  @Test
  fun `the report covers everything that matters`() {
    assertEquals(
      listOf(
        "notifications",
        "channel-quiet",
        "channel-normal",
        "channel-loud",
        "channel-alarm",
        "channel-backup",
        "channel-backup-vibration",
        "exact-alarms",
        "full-screen-intent",
        "battery-optimization",
        "vendor-sleep-list",
        "background-restricted",
        "alarm-volume",
      ),
      checker.report().map { it.id },
    )
  }

  @Test
  fun `problems are found`() {
    assertEquals(IssueStatus.OK, statuses()["notifications"])
    assertEquals(IssueStatus.OK, statuses()["exact-alarms"])
    assertEquals(IssueStatus.OK, statuses()["channel-loud"])
    shadowOf(manager).setNotificationsEnabled(false)
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    channels.ensure(ChannelKind.LOUD)
    manager.getNotificationChannel(ChannelKind.LOUD.id).importance =
      NotificationManager.IMPORTANCE_LOW
    assertEquals(IssueStatus.PROBLEM, statuses()["notifications"])
    assertEquals(IssueStatus.PROBLEM, statuses()["exact-alarms"])
    assertEquals(IssueStatus.PROBLEM, statuses()["channel-loud"])
    assertEquals(IssueStatus.OK, statuses()["channel-alarm"])
  }

  @Test
  fun `warnings only name what the item needs`() {
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    val quiet = reminder(stages = listOf(Stage(0, "Water the plants", null, Level.QUIET)))
    assertEquals(listOf("exact-alarms"), checker.warnings(quiet).map { it.id })

    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    val alarm =
      AlarmSpec(
        id = "wake-up",
        title = "Wake up",
        schedule = Schedule.Once(LocalDateTime.parse("2030-01-01T08:00")),
        sound = Sound.Custom("does_not_exist"),
      )
    val ids = checker.warnings(alarm).map { it.id }
    assertTrue("sound" in ids)
    assertFalse("channel-quiet" in ids)
  }

  @Test
  fun `vendors with their own sleep list are known`() {
    assertEquals(VendorSettings.SAMSUNG, VendorSettings.current("samsung"))
    assertEquals(VendorSettings.XIAOMI, VendorSettings.current("Xiaomi"))
    assertEquals(VendorSettings.HUAWEI, VendorSettings.current("HUAWEI"))
    assertEquals(VendorSettings.ONEPLUS, VendorSettings.current("OnePlus"))
    assertEquals(VendorSettings.OPPO, VendorSettings.current("OPPO"))
    assertEquals(VendorSettings.VIVO, VendorSettings.current("vivo"))
    assertNull(VendorSettings.current("Google"))
  }

  @Test
  fun `every target opens a page of this app`() {
    for (target in SettingsTarget.entries) {
      val opened = mutableListOf<Intent>()
      assertTrue(opener.open(target) { opened += it })
      assertEquals(target.json, 1, opened.size)
      assertTrue(opened.single().flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
      assertEquals(target, SettingsTarget.fromJson(target.json))
    }
    assertNull(SettingsTarget.fromJson("unknown"))
  }

  @Test
  fun `a missing or forbidden page falls back to the page of the app`() {
    val tried = mutableListOf<String?>()
    assertTrue(
      opener.open(SettingsTarget.CHANNEL_LOUD) { intent ->
        tried += intent.action
        when (intent.action) {
          Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS -> throw ActivityNotFoundException()
          Settings.ACTION_APP_NOTIFICATION_SETTINGS -> throw SecurityException()
        }
      }
    )
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, tried.last())
    assertFalse(opener.open(SettingsTarget.APP_DETAILS) { throw ActivityNotFoundException() })
  }
}
