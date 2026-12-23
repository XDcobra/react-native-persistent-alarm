package com.persistentalarm.reliability

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.persistentalarm.notify.ChannelKind
import com.persistentalarm.notify.Channels

internal enum class SettingsTarget(val json: String, val channel: ChannelKind? = null) {
  NOTIFICATIONS("notifications"),
  CHANNEL_QUIET("channel-quiet", ChannelKind.QUIET),
  CHANNEL_NORMAL("channel-normal", ChannelKind.NORMAL),
  CHANNEL_LOUD("channel-loud", ChannelKind.LOUD),
  CHANNEL_ALARM("channel-alarm", ChannelKind.ALARM),
  CHANNEL_BACKUP("channel-backup", ChannelKind.BACKUP),
  CHANNEL_BACKUP_VIBRATION("channel-backup-vibration", ChannelKind.BACKUP_VIBRATION),
  EXACT_ALARMS("exact-alarms"),
  FULL_SCREEN_INTENT("full-screen-intent"),
  DISPLAY_OVER_OTHER_APPS("display-over-other-apps"),
  BATTERY_OPTIMIZATION("battery-optimization"),
  VENDOR_SLEEP_LIST("vendor-sleep-list"),
  SOUND("sound"),
  APP_DETAILS("app-details");

  companion object {
    fun fromJson(value: String): SettingsTarget? = entries.firstOrNull { it.json == value }

    fun of(kind: ChannelKind): SettingsTarget = entries.first { it.channel == kind }
  }
}

/** Opens the most specific settings page that exists on this phone. */
internal class SettingsOpener(private val context: Context, private val channels: Channels) {

  /** Returns false when not even the general settings could be opened. Never throws. */
  fun open(target: SettingsTarget, start: (Intent) -> Unit = { context.startActivity(it) }): Boolean {
    val candidates =
      pages(target) + appDetails() + Intent(Settings.ACTION_SETTINGS)
    return candidates.any { intent ->
      try {
        start(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
      } catch (error: ActivityNotFoundException) {
        Log.i(TAG, "This phone has no page for $intent", error)
        false
      } catch (error: SecurityException) {
        Log.i(TAG, "This phone does not let apps open $intent", error)
        false
      }
    }
  }

  @SuppressLint("BatteryLife") // Only used when the app itself declares the permission.
  private fun pages(target: SettingsTarget): List<Intent> {
    target.channel?.let { channel ->
      channels.ensure(channel)
      return listOf(
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
          .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
          .putExtra(Settings.EXTRA_CHANNEL_ID, channel.id),
        notifications(),
      )
    }
    return when (target) {
      SettingsTarget.EXACT_ALARMS ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, appUri()))
        } else {
          emptyList()
        }
      SettingsTarget.FULL_SCREEN_INTENT ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
          listOf(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, appUri()))
        } else {
          listOf(notifications())
        }
      // From Android 11 on this page is the list of all apps.
      SettingsTarget.DISPLAY_OVER_OTHER_APPS ->
        listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri()))
      SettingsTarget.BATTERY_OPTIMIZATION -> {
        val mayAsk =
          context.checkSelfPermission(Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val dialog = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri())
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (mayAsk) listOf(dialog, list) else listOf(list)
      }
      SettingsTarget.VENDOR_SLEEP_LIST ->
        VendorSettings.current()?.pages.orEmpty().map { Intent().setComponent(it) }
      SettingsTarget.SOUND -> listOf(Intent(Settings.ACTION_SOUND_SETTINGS))
      SettingsTarget.APP_DETAILS -> emptyList()
      else -> listOf(notifications())
    }
  }

  private fun notifications() =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

  private fun appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri())

  private fun appUri(): Uri = Uri.fromParts("package", context.packageName, null)

  private companion object {
    const val TAG = "PersistentAlarm"
  }
}

/**
 * Vendors with their own battery management. The pages are not documented and differ between
 * versions, so each one is only an attempt. [SettingsOpener] falls back to the page of the app.
 */
internal enum class VendorSettings(
  private val manufacturers: Set<String>,
  val pages: List<ComponentName>,
) {
  SAMSUNG(
    setOf("samsung"),
    listOf(
      ComponentName(
        "com.samsung.android.lool",
        "com.samsung.android.sm.battery.ui.BatteryActivity",
      ),
      ComponentName(
        "com.samsung.android.lool",
        "com.samsung.android.sm.ui.battery.BatteryActivity",
      ),
    ),
  ),
  XIAOMI(
    setOf("xiaomi", "redmi", "poco"),
    listOf(
      ComponentName(
        "com.miui.securitycenter",
        "com.miui.permcenter.autostart.AutoStartManagementActivity",
      )
    ),
  ),
  HUAWEI(
    setOf("huawei", "honor"),
    listOf(
      ComponentName(
        "com.huawei.systemmanager",
        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
      ),
      ComponentName(
        "com.huawei.systemmanager",
        "com.huawei.systemmanager.optimize.process.ProtectActivity",
      ),
    ),
  ),
  ONEPLUS(
    setOf("oneplus"),
    listOf(
      ComponentName(
        "com.oneplus.security",
        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
      )
    ),
  ),
  OPPO(
    setOf("oppo", "realme"),
    listOf(
      ComponentName(
        "com.coloros.safecenter",
        "com.coloros.safecenter.permission.startup.StartupAppListActivity",
      ),
      ComponentName(
        "com.oppo.safe",
        "com.oppo.safe.permission.startup.StartupAppListActivity",
      ),
    ),
  ),
  VIVO(
    setOf("vivo", "iqoo"),
    listOf(
      ComponentName(
        "com.vivo.permissionmanager",
        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
      ),
      ComponentName(
        "com.iqoo.secure",
        "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
      ),
    ),
  ),

  /** Known for ending background apps, but without a page that is worth trying. */
  OTHER(
    setOf("meizu", "asus", "tecno", "infinix", "itel", "lenovo", "wiko", "blackview", "ulefone"),
    emptyList(),
  );

  companion object {
    fun current(manufacturer: String = Build.MANUFACTURER): VendorSettings? =
      entries.firstOrNull { manufacturer.lowercase() in it.manufacturers }
  }
}
