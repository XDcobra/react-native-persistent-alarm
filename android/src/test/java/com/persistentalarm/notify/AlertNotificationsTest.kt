package com.persistentalarm.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.media.AudioManager
import com.persistentalarm.core.Action
import com.persistentalarm.core.ButtonTexts
import com.persistentalarm.core.ItemKind
import com.persistentalarm.core.Level
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.Sound
import com.persistentalarm.engine.AlertContent
import com.persistentalarm.engine.RegistrationRequest
import com.persistentalarm.engine.RegistrationResult
import com.persistentalarm.engine.TriggerRegistrar
import com.persistentalarm.ring.RingActivity
import com.persistentalarm.ring.RingSession
import com.persistentalarm.schedule.AlarmIntents
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
class AlertNotificationsTest {
  private val context = RuntimeEnvironment.getApplication()
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val channels = Channels(context)
  private val intents = AlarmIntents(context)
  private val notifications = AlertNotifications(context, intents, channels)
  private var exactAllowed = false
  private val registrar =
    object : TriggerRegistrar {
      override fun exactAllowed() = exactAllowed

      override fun sync(
        requests: List<RegistrationRequest>,
        lastFiredAt: Instant?,
        checkAt: Instant?,
      ) = RegistrationResult(false)

      override fun remove(id: String) = Unit
    }
  private val presenter = AndroidPresenter(context, intents, notifications, channels, registrar)

  @After
  fun clear() {
    RingSession.clear()
    ShadowSettings.setCanDrawOverlays(false)
  }

  private fun content(level: Level = Level.ALARM, lockScreen: LockScreen = LockScreen.FULL) =
    AlertContent(
      seq = 1,
      id = "plants",
      occurrence = "2026-12-22T08:00",
      kind = ItemKind.REMINDER,
      title = "Water the plants",
      body = "The big one needs two cans",
      level = level,
      plannedAt = Instant.parse("2026-12-22T07:00:00Z"),
      actions =
        listOf(Action("later", "Later"), Action("skip", "Skip"), Action("done", "Done", true)),
      snoozeMinutes = 5,
      lockScreen = lockScreen,
      theme = null,
      sound = Sound.Default,
      vibrate = true,
    )

  private fun titles(notification: Notification) = notification.actions.map { it.title.toString() }

  @Test
  fun `the action that completes always has a button`() {
    assertEquals(listOf("Later", "Skip", "Done"), titles(notifications.build(content(), AlertStyle.NORMAL)))
    assertEquals(listOf("Stop", "Done", "Later"), titles(notifications.build(content(), AlertStyle.RINGING)))
    assertEquals(listOf("Done"), titles(notifications.build(content(), AlertStyle.MISSED)))
  }

  @Test
  fun `the app can name the buttons for stopping and snoozing`() {
    val named =
      content().copy(actions = emptyList(), buttonTexts = ButtonTexts("Stopp", "Schlummern"))
    assertEquals(listOf("Stopp", "Schlummern"), titles(notifications.build(named, AlertStyle.RINGING)))
    val one = named.copy(buttonTexts = ButtonTexts(snooze = "Schlummern"))
    assertEquals(listOf("Stop", "Schlummern"), titles(notifications.build(one, AlertStyle.RINGING)))
  }

  @Test
  fun `only a ringing alarm opens the full screen view`() {
    assertNotNull(notifications.build(content(), AlertStyle.RINGING).fullScreenIntent)
    assertNotNull(notifications.build(content(), AlertStyle.BACKUP).fullScreenIntent)
    assertNull(notifications.build(content(Level.LOUD), AlertStyle.RINGING).fullScreenIntent)
    assertNull(notifications.build(content(), AlertStyle.NORMAL).fullScreenIntent)
  }

  @Test
  fun `the lock screen shows only what the options allow`() {
    val full = notifications.build(content(), AlertStyle.NORMAL)
    assertEquals(Notification.VISIBILITY_PUBLIC, full.visibility)

    val title = notifications.build(content(lockScreen = LockScreen.TITLE_ONLY), AlertStyle.NORMAL)
    assertEquals(Notification.VISIBILITY_PRIVATE, title.visibility)
    assertEquals("Water the plants", title.publicVersion.extras.getString("android.title"))
    assertNull(title.publicVersion.extras.getString("android.text"))

    val hidden = notifications.build(content(lockScreen = LockScreen.HIDDEN), AlertStyle.NORMAL)
    assertEquals(Notification.VISIBILITY_SECRET, hidden.visibility)

    val ringing = notifications.build(content(lockScreen = LockScreen.HIDDEN), AlertStyle.RINGING)
    assertEquals(Notification.VISIBILITY_PRIVATE, ringing.visibility)
    assertNotEquals("Water the plants", ringing.publicVersion.extras.getString("android.title"))
  }

  @Test
  fun `the channels are silent except for normal and backup`() {
    ChannelKind.entries.forEach { channels.ensure(it) }
    val silent = ChannelKind.entries.filter { manager.getNotificationChannel(it.id).sound == null }
    assertEquals(
      listOf(
        ChannelKind.QUIET,
        ChannelKind.LOUD,
        ChannelKind.ALARM,
        ChannelKind.BACKUP_VIBRATION,
      ),
      silent,
    )
  }

  @Test
  fun `a silent item makes no sound on any level`() {
    for (level in Level.entries) {
      val silent = content(level).copy(sound = Sound.Silent)
      val style = if (level.rings) AlertStyle.RINGING else AlertStyle.NORMAL
      val shown = notifications.build(silent, style)
      assertNull("$level", manager.getNotificationChannel(shown.channelId).sound)
    }
    val normal = notifications.build(content(Level.NORMAL), AlertStyle.NORMAL)
    assertEquals(ChannelKind.NORMAL.id, normal.channelId)
  }

  @Test
  fun `the backup of a silent item makes no sound`() {
    val silent = content().copy(sound = Sound.Silent)
    val vibrating = notifications.build(silent, AlertStyle.BACKUP)
    assertEquals(ChannelKind.BACKUP_VIBRATION.id, vibrating.channelId)
    val still = notifications.build(silent.copy(vibrate = false), AlertStyle.BACKUP)
    assertEquals(ChannelKind.ALARM.id, still.channelId)
    assertNull(manager.getNotificationChannel(still.channelId).sound)
    assertFalse(manager.getNotificationChannel(still.channelId).shouldVibrate())
    assertEquals(ChannelKind.BACKUP.id, notifications.build(content(), AlertStyle.BACKUP).channelId)
  }

  @Test
  fun `the backup insists and can be stopped`() {
    presenter.startBackup(content())
    val shown = shadowOf(manager).getNotification(AndroidPresenter.tag("plants"), 1)
    assertTrue(shown.flags and Notification.FLAG_INSISTENT != 0)
    assertEquals(1L, presenter.ringingSeq())
    presenter.stopRing()
    assertNull(presenter.ringingSeq())
    assertNull(shadowOf(manager).getNotification(AndroidPresenter.tag("plants"), 1))
  }

  @Test
  fun `blocked notifications and channels are a problem`() {
    shadowOf(manager).setNotificationsEnabled(false)
    assertEquals("notifications-disabled", presenter.show(content(Level.NORMAL), false, false))
    shadowOf(manager).setNotificationsEnabled(true)
    assertNull(presenter.show(content(Level.NORMAL), false, false))
    channels.ensure(ChannelKind.LOUD)
    manager.getNotificationChannel(ChannelKind.LOUD.id).importance =
      NotificationManager.IMPORTANCE_NONE
    assertEquals("channel-blocked", presenter.ringProblem(Level.LOUD))
  }

  private fun allowRinging() {
    exactAllowed = true
    shadowOf(context).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED)
  }

  /** The class name of the view that opened by itself. */
  private fun opened(): String? = shadowOf(context).nextStartedActivity?.component?.className

  @Test
  fun `an alarm opens over other apps only when the user allows it`() {
    allowRinging()
    assertNull(presenter.startRing(content(), 1000))
    assertNull(opened())

    ShadowSettings.setCanDrawOverlays(true)
    assertNull(presenter.startRing(content(), 1000))
    assertEquals(RingActivity::class.java.name, opened())
    presenter.startBackup(content())
    assertEquals(RingActivity::class.java.name, opened())

    presenter.startRing(content(Level.LOUD), 1000)
    presenter.show(content(Level.NORMAL), silent = false, missed = false)
    assertNull(opened())
  }

  @Test
  fun `an alarm does not cover a call`() {
    allowRinging()
    ShadowSettings.setCanDrawOverlays(true)
    val audio = context.getSystemService(AudioManager::class.java)
    for (mode in
      listOf(
        AudioManager.MODE_RINGTONE,
        AudioManager.MODE_IN_CALL,
        AudioManager.MODE_IN_COMMUNICATION,
      )) {
      audio.mode = mode
      presenter.startRing(content(), 1000)
      assertNull(opened())
    }
    audio.mode = AudioManager.MODE_NORMAL
    presenter.startRing(content(), 1000)
    assertNotNull(opened())
  }

  @Test
  @Config(sdk = [34])
  fun `the service does not even start without the permission it needs`() {
    assertEquals("exact-alarms-not-allowed", presenter.startRing(content(), 1000))
    assertNull(shadowOf(context).nextStartedService)
  }
}
