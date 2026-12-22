package com.persistentalarm.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.provider.Settings
import com.persistentalarm.R
import com.persistentalarm.core.Level

/**
 * The notification channels. The ids never change, because Android ties the settings of the user to
 * them. A channel is created when it is needed for the first time.
 */
internal enum class ChannelKind(val id: String, val nameId: Int, val importance: Int) {
  QUIET(
    "persistent_alarm_quiet",
    R.string.persistent_alarm_channel_quiet,
    NotificationManager.IMPORTANCE_LOW,
  ),
  NORMAL(
    "persistent_alarm_normal",
    R.string.persistent_alarm_channel_normal,
    NotificationManager.IMPORTANCE_DEFAULT,
  ),
  LOUD(
    "persistent_alarm_loud",
    R.string.persistent_alarm_channel_loud,
    NotificationManager.IMPORTANCE_HIGH,
  ),
  ALARM(
    "persistent_alarm_alarm",
    R.string.persistent_alarm_channel_alarm,
    NotificationManager.IMPORTANCE_HIGH,
  ),

  /** Plays the alarm sound itself. Only used when the ringing service cannot run. */
  BACKUP(
    "persistent_alarm_backup",
    R.string.persistent_alarm_channel_backup,
    NotificationManager.IMPORTANCE_HIGH,
  ),

  /** The same for an item with the sound `silent`: it only vibrates. */
  BACKUP_VIBRATION(
    "persistent_alarm_backup_vibration",
    R.string.persistent_alarm_channel_backup_vibration,
    NotificationManager.IMPORTANCE_HIGH,
  );

  companion object {
    fun of(level: Level): ChannelKind =
      when (level) {
        Level.QUIET -> QUIET
        Level.NORMAL -> NORMAL
        Level.LOUD -> LOUD
        Level.ALARM -> ALARM
      }
  }
}

internal class Channels(private val context: Context) {
  private val manager = context.getSystemService(NotificationManager::class.java)

  /** Creates the channel or updates its name after a language change. Keeps the user's settings. */
  fun ensure(kind: ChannelKind): String {
    val channel = NotificationChannel(kind.id, context.getString(kind.nameId), kind.importance)
    when (kind) {
      ChannelKind.NORMAL -> Unit
      // The ringing service plays sound and vibration for the loud levels.
      ChannelKind.QUIET,
      ChannelKind.LOUD,
      ChannelKind.ALARM -> {
        channel.setSound(null, null)
        channel.enableVibration(false)
      }
      ChannelKind.BACKUP -> {
        channel.setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, ALARM_AUDIO)
        channel.vibrationPattern = VIBRATION_PATTERN
        channel.enableVibration(true)
      }
      ChannelKind.BACKUP_VIBRATION -> {
        channel.setSound(null, null)
        channel.vibrationPattern = VIBRATION_PATTERN
        channel.enableVibration(true)
      }
    }
    manager.createNotificationChannel(channel)
    return kind.id
  }

  fun notificationsEnabled(): Boolean = manager.areNotificationsEnabled()

  /** True when the user switched the channel off. A channel that does not exist yet is fine. */
  fun isBlocked(kind: ChannelKind): Boolean =
    manager.getNotificationChannel(kind.id)?.importance == NotificationManager.IMPORTANCE_NONE

  /** True when the user lowered the importance, so the level no longer alerts as intended. */
  fun isWeakened(kind: ChannelKind): Boolean {
    val channel = manager.getNotificationChannel(kind.id) ?: return false
    return channel.importance < kind.importance
  }

  /** Why notifications of this kind do not reach the user, or null when they do. */
  fun problem(kind: ChannelKind): String? =
    when {
      !notificationsEnabled() -> "notifications-disabled"
      isBlocked(kind) -> "channel-blocked"
      else -> null
    }

  companion object {
    val VIBRATION_PATTERN = longArrayOf(0, 800, 700)

    val ALARM_AUDIO: AudioAttributes =
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
  }
}
