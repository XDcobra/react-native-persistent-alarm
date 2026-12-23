package com.persistentalarm.reliability

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.persistentalarm.core.ItemSpec
import com.persistentalarm.core.Level
import com.persistentalarm.core.Sound
import com.persistentalarm.engine.TriggerRegistrar
import com.persistentalarm.notify.ChannelKind
import com.persistentalarm.notify.Channels
import com.persistentalarm.ring.OverOtherApps
import com.persistentalarm.ring.Sounds
import org.json.JSONArray
import org.json.JSONObject

internal enum class IssueStatus(val json: String) {
  OK("ok"),
  PROBLEM("problem"),

  /** Android does not tell. */
  UNKNOWN("unknown"),
}

internal data class ReliabilityIssue(
  val id: String,
  val status: IssueStatus,
  val settings: SettingsTarget? = null,
) {
  fun toJson(): JSONObject =
    JSONObject().put("id", id).put("status", status.json).putOpt("settings", settings?.json)
}

/** Checks everything that can keep an alarm from being on time and noticed. */
internal class ReliabilityChecker(
  private val context: Context,
  private val channels: Channels,
  private val registrar: TriggerRegistrar,
) {

  fun report(): List<ReliabilityIssue> =
    listOf(notifications()) +
      ChannelKind.entries.map { channel(it) } +
      listOfNotNull(
        exactAlarms(),
        fullScreenIntent(),
        overOtherApps(),
        batteryOptimization(),
        vendorSleepList(),
        backgroundRestricted(),
        alarmVolume(),
      )

  /** The problems that affect one item. Reported right after scheduling it. */
  fun warnings(spec: ItemSpec): List<ReliabilityIssue> {
    val levels = spec.stages.map { it.level }.toSet()
    val rings = levels.any { it.rings }
    val issues =
      listOf(notifications(), exactAlarms(), backgroundRestricted()) +
        levels.map { channel(ChannelKind.of(it)) } +
        listOfNotNull(
          if (Level.ALARM in levels) fullScreenIntent() else null,
          if (Level.ALARM in levels) overOtherApps() else null,
          if (rings && spec.sound != Sound.Silent) alarmVolume() else null,
          if (rings) sound(spec.sound) else null,
        )
    return issues.filter { it.status == IssueStatus.PROBLEM }
  }

  private fun notifications() =
    issue("notifications", channels.notificationsEnabled(), SettingsTarget.NOTIFICATIONS)

  private fun channel(kind: ChannelKind) =
    issue(
      SettingsTarget.of(kind).json,
      !channels.isBlocked(kind) && !channels.isWeakened(kind),
      SettingsTarget.of(kind),
    )

  private fun exactAlarms() =
    issue("exact-alarms", registrar.exactAllowed(), SettingsTarget.EXACT_ALARMS)

  private fun fullScreenIntent(): ReliabilityIssue {
    val allowed =
      when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
          context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        // From Android 10 on it is enough that the app declares the permission.
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
          context.checkSelfPermission(Manifest.permission.USE_FULL_SCREEN_INTENT) ==
            PackageManager.PERMISSION_GRANTED
        else -> true
      }
    return issue("full-screen-intent", allowed, SettingsTarget.FULL_SCREEN_INTENT)
  }

  /** Null when the user could not allow it, because the app does not ask for it. */
  private fun overOtherApps(): ReliabilityIssue? =
    if (OverOtherApps.available(context)) {
      issue(
        "display-over-other-apps",
        OverOtherApps.allowed(context),
        SettingsTarget.DISPLAY_OVER_OTHER_APPS,
      )
    } else {
      null
    }

  private fun batteryOptimization(): ReliabilityIssue {
    val power = context.getSystemService(PowerManager::class.java)
    return issue(
      "battery-optimization",
      power.isIgnoringBatteryOptimizations(context.packageName),
      SettingsTarget.BATTERY_OPTIMIZATION,
    )
  }

  /** Some vendors put apps to sleep on their own terms. No app can read that list. */
  private fun vendorSleepList(): ReliabilityIssue =
    if (VendorSettings.current() == null) {
      ReliabilityIssue("vendor-sleep-list", IssueStatus.OK)
    } else {
      ReliabilityIssue(
        "vendor-sleep-list",
        IssueStatus.UNKNOWN,
        SettingsTarget.VENDOR_SLEEP_LIST,
      )
    }

  private fun backgroundRestricted(): ReliabilityIssue {
    val restricted =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
    return issue("background-restricted", !restricted, SettingsTarget.APP_DETAILS)
  }

  private fun alarmVolume(): ReliabilityIssue {
    val audio = context.getSystemService(AudioManager::class.java)
    return issue(
      "alarm-volume",
      audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0,
      SettingsTarget.SOUND,
    )
  }

  private fun sound(sound: Sound) =
    ReliabilityIssue(
      "sound",
      if (sound is Sound.Custom && Sounds.resolve(context, sound) == null) IssueStatus.PROBLEM
      else IssueStatus.OK,
    )

  private fun issue(id: String, ok: Boolean, settings: SettingsTarget) =
    ReliabilityIssue(id, if (ok) IssueStatus.OK else IssueStatus.PROBLEM, settings)

  companion object {
    fun toJson(issues: List<ReliabilityIssue>) = JSONArray(issues.map { it.toJson() })
  }
}
