package com.persistentalarm.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.core.Action
import com.persistentalarm.core.ButtonTexts
import com.persistentalarm.core.Level
import com.persistentalarm.core.ReminderSpec
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.Sound
import com.persistentalarm.core.Stage
import com.persistentalarm.core.TimeZonePolicy
import com.persistentalarm.notify.AndroidPresenter
import com.persistentalarm.ring.OpenAppActivity
import com.persistentalarm.ring.RingActivity
import com.persistentalarm.ring.RingService
import com.persistentalarm.store.AlarmDatabase
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

/** Runs the real parts together: manifest, receivers, engine, database and notifications. */
@RunWith(RobolectricTestRunner::class)
class ReceiversTest {
  private val context: Application = RuntimeEnvironment.getApplication()
  private val notifications = context.getSystemService(NotificationManager::class.java)
  private lateinit var runtime: AlarmRuntime

  @Before
  fun start() {
    forgetProcess()
    shadowOf(notifications).setNotificationsEnabled(true)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(context).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED)
    runtime = AlarmRuntime.get(context)
  }

  @After
  fun stop() {
    settle()
    AlarmDatabase.get(context).close()
    forgetProcess()
  }

  /** Every test gets a new application, but static fields stay. */
  private fun forgetProcess() {
    listOf(AlarmRuntime::class.java, AlarmDatabase::class.java).forEach { type ->
      type.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }
  }

  /** Waits for the background thread and the main thread. */
  private fun settle() {
    repeat(3) {
      shadowOf(Looper.getMainLooper()).idle()
      val done = CountDownLatch(1)
      runtime.execute { done.countDown() }
      assertTrue(done.await(30, TimeUnit.SECONDS))
    }
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun deliver(intent: Intent) {
    context.sendBroadcast(intent)
    settle()
  }

  /** An item whose first stage was due a moment ago but has not been delivered yet. */
  private fun plan(
    level: Level = Level.QUIET,
    snoozeMinutes: Int? = null,
    buttonTexts: ButtonTexts = ButtonTexts(),
  ): String {
    val at = Instant.now().plusMillis(1200).truncatedTo(ChronoUnit.SECONDS)
    val local = LocalDateTime.ofInstant(at, ZoneOffset.UTC)
    runtime.engine.schedule(
      ReminderSpec(
        id = "plants",
        schedule = Schedule.Once(local),
        timeZone = TimeZonePolicy.Fixed(ZoneOffset.UTC),
        stages = listOf(Stage(0, "Water the plants", null, level), Stage(60, "Again", null, level)),
        actions = listOf(Action("done", "Done", true), Action("open", "Open", opensApp = true)),
        // The real ringing service runs in these tests, so nothing may even try to play.
        sound = Sound.Silent,
        vibrate = false,
        snoozeMinutes = snoozeMinutes,
        buttonTexts = buttonTexts,
      )
    )
    Thread.sleep((at.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0) + 5)
    return checkNotNull(runtime.engine.items().single().next).occurrence
  }

  private fun visible() =
    shadowOf(notifications).getNotification(AndroidPresenter.tag("plants"), 1)

  private fun types() = runtime.engine.events(100).map { JSONObject(it.json).getString("type") }

  private fun intentOf(pending: PendingIntent) = shadowOf(pending).savedIntent

  @Test
  fun `a trigger shows the notification and a tap on its button completes`() {
    plan()
    deliver(runtime.intents.trigger("plants"))
    val notification = checkNotNull(visible())
    assertEquals("Water the plants", notification.extras.getString("android.title"))
    assertEquals(2, notification.actions.size)

    val done = intentOf(notification.actions[0].actionIntent)
    deliver(done)
    deliver(done)
    assertNull(visible())
    assertEquals(listOf("fired", "completed"), types())
  }

  @Test
  fun `swiping the notification away is only a dismissal`() {
    plan()
    deliver(runtime.intents.trigger("plants"))
    deliver(intentOf(checkNotNull(visible()).deleteIntent))
    assertEquals(listOf("fired", "dismissed"), types())
    assertNotNull(runtime.engine.items().single().next)
  }

  @Test
  fun `a repeated trigger shows nothing new`() {
    plan()
    deliver(runtime.intents.trigger("plants"))
    deliver(runtime.intents.trigger("plants"))
    deliver(runtime.intents.check())
    assertEquals(listOf("fired"), types())
  }

  @Test
  fun `a reboot before the first unlock plans everything again`() {
    plan()
    val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    alarms.scheduledAlarms.toList().forEach {
      context.getSystemService(AlarmManager::class.java).cancel(checkNotNull(it.operation))
    }
    assertTrue(alarms.scheduledAlarms.isEmpty())
    settle()
    forgetProcess()
    runtime = AlarmRuntime.get(context)

    deliver(Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).setPackage(context.packageName))
    assertEquals(listOf("fired"), types())
    assertNotNull(visible())
    val planned =
      alarms.scheduledAlarms.count {
        intentOf(checkNotNull(it.operation)).action == AlarmIntents.ACTION_TRIGGER
      }
    assertEquals(1, planned)
  }

  @Test
  fun `every system event that can lose alarms is received`() {
    val actions =
      listOf(
        Intent.ACTION_LOCKED_BOOT_COMPLETED,
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,
        AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
      )
    for (action in actions) {
      val receivers =
        context.packageManager.queryBroadcastReceivers(
          Intent(action).setPackage(context.packageName),
          PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
        )
      val names = receivers.map { it.activityInfo.name }
      assertEquals(action, listOf(SystemReceiver::class.java.name), names)
    }
  }

  @Test
  fun `all components work before the first unlock and are closed to other apps`() {
    val packages = context.packageManager
    val receivers =
      listOf(
          TriggerReceiver::class.java,
          ActionReceiver::class.java,
          DismissReceiver::class.java,
          SystemReceiver::class.java,
        )
        .map { packages.getReceiverInfo(ComponentName(context, it), 0) }
    val activity = packages.getActivityInfo(ComponentName(context, RingActivity::class.java), 0)
    val service = packages.getServiceInfo(ComponentName(context, RingService::class.java), 0)
    for (component in receivers + activity + service) {
      assertTrue(component.name, component.directBootAware)
      assertFalse(component.name, component.exported)
    }
    val opener = packages.getActivityInfo(ComponentName(context, OpenAppActivity::class.java), 0)
    assertFalse(opener.exported)
  }

  @Test
  fun `an action that opens the app is stored first`() {
    plan()
    deliver(runtime.intents.trigger("plants"))
    val open = checkNotNull(visible()).actions[1].actionIntent
    assertTrue(shadowOf(open).isActivity)
    val activity = Robolectric.buildActivity(OpenAppActivity::class.java, intentOf(open)).create()
    settle()
    assertTrue(activity.get().isFinishing)
    assertEquals(listOf("fired", "action"), types())
  }

  @Test
  fun `an alarm starts the ringing service, and stopping keeps the reminder open`() {
    plan(Level.ALARM)
    deliver(runtime.intents.trigger("plants"))
    val started = shadowOf(context).nextStartedService
    assertEquals(RingService::class.java.name, started.component?.className)

    val service = Robolectric.buildService(RingService::class.java, started).create().startCommand(0, 1)
    settle()
    val shadow = shadowOf(service.get())
    val notification = checkNotNull(shadow.lastForegroundNotification)
    assertNotNull(notification.fullScreenIntent)
    assertFalse(shadow.isForegroundStopped)

    deliver(intentOf(notification.actions[0].actionIntent))
    assertTrue(shadow.isForegroundStopped)
    assertTrue(shadow.isStoppedBySelf)
    assertTrue("stopped" in types())
    assertFalse("completed" in types())
    assertNotNull(visible())
    service.destroy()
  }

  @Test
  fun `the full screen view offers all controls and closes after a completion`() {
    plan(Level.ALARM)
    deliver(runtime.intents.trigger("plants"))
    val view = Robolectric.buildActivity(RingActivity::class.java).setup()
    settle()
    val labels = buttons(view.get().window.decorView).map { it.text.toString() }
    assertEquals("Done", labels.first())
    assertEquals(context.getString(com.persistentalarm.R.string.persistent_alarm_stop), labels.last())

    @Suppress("DEPRECATION") view.get().onBackPressed()
    assertFalse(view.get().isFinishing)

    buttons(view.get().window.decorView).first().performClick()
    settle()
    assertTrue(view.get().isFinishing)
    val completed = JSONObject(runtime.engine.events(100).last { "completed" in it.json }.json)
    assertEquals("full-screen", completed.getString("source"))
    view.destroy()
  }

  @Test
  fun `the full screen view uses the button texts of the app`() {
    plan(Level.ALARM, 10, ButtonTexts("Stopp", "10 Min. schlummern"))
    deliver(runtime.intents.trigger("plants"))
    val view = Robolectric.buildActivity(RingActivity::class.java).setup()
    settle()
    val buttons = buttons(view.get().window.decorView)
    assertEquals(
      listOf("Done", "Open", "10 Min. schlummern", "Stopp"),
      buttons.map { it.text.toString() },
    )
    // A screen reader must not read the text of the library in another language.
    assertNull(buttons.last().contentDescription)
    view.destroy()
  }

  @Test
  fun `an action on the full screen view opens the app after the event is stored`() {
    plan(Level.ALARM)
    deliver(runtime.intents.trigger("plants"))
    val view = Robolectric.buildActivity(RingActivity::class.java).setup()
    settle()
    buttons(view.get().window.decorView).first { it.text.toString() == "Open" }.performClick()
    settle()
    assertTrue("action" in types())
    assertFalse("completed" in types())
    assertTrue(view.get().isFinishing)
    view.destroy()
  }

  private fun buttons(view: android.view.View): List<android.widget.Button> =
    when (view) {
      is android.widget.Button -> listOf(view)
      is android.view.ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
      else -> emptyList()
    }
}
