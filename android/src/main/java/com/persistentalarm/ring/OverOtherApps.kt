package com.persistentalarm.ring

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings

/**
 * The permission "Display over other apps".
 *
 * On a phone in use Android shows a ringing alarm only as a notification, which some vendors shrink
 * to an icon. With this permission the full screen view opens there as well. It is up to the app to
 * declare it.
 */
internal object OverOtherApps {

  fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)

  /** Whether the user can allow it at all. */
  fun available(context: Context): Boolean =
    allowed(context) || (declared(context) && !missingOnThisPhone(context))

  /** A call must stay in reach, also one that is just coming in. */
  fun inCall(context: Context): Boolean =
    context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL

  private fun declared(context: Context): Boolean =
    context.packageManager
      .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
      .requestedPermissions
      .orEmpty()
      .contains(Manifest.permission.SYSTEM_ALERT_WINDOW)

  /** Phones with little memory do not have this permission from Android 10 on. */
  private fun missingOnThisPhone(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
      context.getSystemService(ActivityManager::class.java).isLowRamDevice
}
