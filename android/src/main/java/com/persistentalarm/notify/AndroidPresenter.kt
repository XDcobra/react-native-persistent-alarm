package com.persistentalarm.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.persistentalarm.core.Level
import com.persistentalarm.engine.AlertContent
import com.persistentalarm.engine.Presenter
import com.persistentalarm.engine.TriggerRegistrar
import com.persistentalarm.ring.OverOtherApps
import com.persistentalarm.ring.RingService
import com.persistentalarm.ring.RingSession
import com.persistentalarm.schedule.AlarmIntents

/** Shows notifications and rings with the means of Android. */
internal class AndroidPresenter(
  private val context: Context,
  private val intents: AlarmIntents,
  private val notifications: AlertNotifications,
  private val channels: Channels,
  private val registrar: TriggerRegistrar,
) : Presenter {
  private val manager = context.getSystemService(NotificationManager::class.java)

  override fun show(content: AlertContent, silent: Boolean, missed: Boolean): String? {
    val style =
      when {
        missed -> AlertStyle.MISSED
        silent -> AlertStyle.SILENT
        else -> AlertStyle.NORMAL
      }
    val simplified = post(content, style)
    return when {
      simplified -> "notification-simplified"
      silent || missed -> null
      else -> channels.problem(AlertNotifications.channelOf(content, style))
    }
  }

  override fun cancel(id: String) = manager.cancel(tag(id), ITEM_NOTIFICATION_ID)

  override fun visibleIds(): Set<String>? =
    try {
      manager.activeNotifications
        .filter { it.id == ITEM_NOTIFICATION_ID }
        .mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(TAG_PREFIX) }?.removePrefix(TAG_PREFIX) }
        .toSet()
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not read the visible notifications", error)
      null
    }

  override fun ringProblem(level: Level): String? = channels.problem(ChannelKind.of(level))

  override fun startRing(content: AlertContent, limitMillis: Long): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      // Checked before the start, because Android expects a started service to go through with it.
      if (!registrar.exactAllowed()) return "exact-alarms-not-allowed"
      val permission = Manifest.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED
      if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
        return "foreground-service-not-allowed"
      }
    }
    val state = RingSession.State(content, limitMillis, backup = false)
    val running = RingService.showInRunningService(state)
    return try {
      if (!running) context.startForegroundService(Intent(context, RingService::class.java))
      openFullScreen(content.level)
      null
    } catch (error: RuntimeException) {
      // ForegroundServiceStartNotAllowedException, SecurityException and friends
      Log.w(TAG, "The ringing service could not start", error)
      RingSession.clear()
      "foreground-service-not-allowed"
    }
  }

  override fun startBackup(content: AlertContent) {
    RingSession.set(RingSession.State(content, Long.MAX_VALUE, backup = true))
    try {
      post(content, AlertStyle.BACKUP)
      openFullScreen(content.level)
    } catch (error: RuntimeException) {
      RingSession.clear()
      throw error
    }
  }

  override fun ringingSeq(): Long? = RingSession.current?.content?.seq

  override fun stopRing() {
    val state = RingSession.current
    RingSession.clear()
    if (state?.backup == true) cancel(state.content.id)
    RingService.settle()
  }

  /**
   * The notification opens the full screen view of an alarm by itself, but only on a locked phone.
   *
   * With the permission to display over other apps the view opens here in any other case. Without a
   * notification there is nothing to tap, so then it is worth a try for every level: Android allows
   * it while the app is visible, and up to Android 9 at any time. Otherwise this does nothing.
   */
  private fun openFullScreen(level: Level) {
    val overOtherApps =
      level == Level.ALARM && OverOtherApps.allowed(context) && !OverOtherApps.inCall(context)
    if (!overOtherApps && ringProblem(level) == null) return
    try {
      context.startActivity(intents.fullScreen())
    } catch (error: RuntimeException) {
      Log.w(TAG, "The full screen view could not open", error)
    }
  }

  /** Returns true when only a simplified version could be shown. Throws when nothing could. */
  @SuppressLint("NotificationPermission", "MissingPermission") // Reported through Channels.problem.
  private fun post(content: AlertContent, style: AlertStyle): Boolean {
    try {
      manager.notify(tag(content.id), ITEM_NOTIFICATION_ID, notifications.build(content, style))
      return false
    } catch (error: RuntimeException) {
      Log.w(TAG, "The notification was refused, trying a simpler one", error)
    }
    val simple = notifications.buildSimple(content, style)
    if (style == AlertStyle.BACKUP) simple.flags = simple.flags or Notification.FLAG_INSISTENT
    manager.notify(tag(content.id), ITEM_NOTIFICATION_ID, simple)
    return true
  }

  companion object {
    private const val TAG = "PersistentAlarm"
    private const val TAG_PREFIX = "persistent-alarm:"
    private const val ITEM_NOTIFICATION_ID = 1

    fun tag(id: String) = TAG_PREFIX + id
  }
}
