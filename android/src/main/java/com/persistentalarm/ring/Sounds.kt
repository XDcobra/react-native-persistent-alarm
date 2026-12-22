package com.persistentalarm.ring

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.persistentalarm.core.Sound

internal object Sounds {
  /** The address of a custom sound, or null when the app has no raw resource with that name. */
  @SuppressLint("DiscouragedApi") // The name comes from JavaScript.
  fun resolve(context: Context, sound: Sound.Custom): Uri? {
    if (sound.value.contains("://")) return Uri.parse(sound.value)
    val name = sound.value.substringBeforeLast('.')
    val id = context.resources.getIdentifier(name, "raw", context.packageName)
    if (id == 0) return null
    return Uri.Builder()
      .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
      .authority(context.packageName)
      .appendPath(id.toString())
      .build()
  }
}
