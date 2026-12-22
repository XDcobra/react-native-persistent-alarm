package com.persistentalarm.schedule

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.persistentalarm.ring.OpenAppActivity
import com.persistentalarm.ring.RingActivity

/** What a tap on a notification is about. */
internal data class Tap(
  val id: String,
  val occurrence: String,
  val actionId: String? = null,
  val completes: Boolean = false,
  val snoozeMinutes: Int = 0,
)

/**
 * All intents of the library.
 *
 * Two pending intents are the same for Android when action, data and component match. Every one
 * gets a unique data URI, so items can never overwrite each other as they could with hash codes.
 */
internal class AlarmIntents(private val context: Context) {

  fun trigger(id: String): Intent =
    Intent(context, TriggerReceiver::class.java)
      .setAction(ACTION_TRIGGER)
      .setData(uri("trigger", id))
      .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)

  fun triggerPending(id: String): PendingIntent = broadcast(trigger(id))

  fun check(): Intent =
    Intent(context, TriggerReceiver::class.java)
      .setAction(ACTION_CHECK)
      .setData(uri("check"))
      .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)

  fun checkPending(): PendingIntent = broadcast(check())

  /** Removes a pending intent that may exist from an earlier process. */
  fun existing(intent: Intent): PendingIntent? =
    PendingIntent.getBroadcast(
      context,
      0,
      intent,
      PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    )

  fun act(tap: Tap, opensApp: Boolean): PendingIntent {
    val data = uri("act", tap.id, tap.occurrence, tap.actionId.orEmpty())
    if (!opensApp) {
      return broadcast(tapIntent(ActionReceiver::class.java, ACTION_ACT, data, tap))
    }
    // Since Android 12 a receiver may not open an activity after a tap, so an activity takes the tap.
    val intent =
      tapIntent(OpenAppActivity::class.java, ACTION_ACT, data, tap)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    return PendingIntent.getActivity(context, 0, intent, FLAGS)
  }

  fun snooze(tap: Tap): PendingIntent =
    broadcast(
      tapIntent(
        ActionReceiver::class.java,
        ACTION_SNOOZE,
        uri("snooze", tap.id, tap.occurrence),
        tap,
      )
    )

  fun stop(tap: Tap): PendingIntent =
    broadcast(
      tapIntent(ActionReceiver::class.java, ACTION_STOP, uri("stop", tap.id, tap.occurrence), tap)
    )

  fun dismiss(tap: Tap): PendingIntent =
    broadcast(
      tapIntent(
        DismissReceiver::class.java,
        ACTION_DISMISS,
        uri("dismiss", tap.id, tap.occurrence),
        tap,
      )
    )

  fun fullScreen(): Intent =
    Intent(context, RingActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

  fun fullScreenPending(): PendingIntent = PendingIntent.getActivity(context, 0, fullScreen(), FLAGS)

  /** Opens the app like a tap on its icon. Null when the app has no launcher entry. */
  fun launch(): Intent? = context.packageManager.getLaunchIntentForPackage(context.packageName)

  fun launchPending(): PendingIntent? =
    launch()?.let { PendingIntent.getActivity(context, 0, it, FLAGS) }

  private fun tapIntent(target: Class<*>, action: String, data: Uri, tap: Tap): Intent =
    Intent(context, target)
      .setAction(action)
      .setData(data)
      .putExtra(EXTRA_ID, tap.id)
      .putExtra(EXTRA_OCCURRENCE, tap.occurrence)
      .putExtra(EXTRA_ACTION_ID, tap.actionId)
      .putExtra(EXTRA_COMPLETES, tap.completes)
      .putExtra(EXTRA_SNOOZE_MINUTES, tap.snoozeMinutes)

  private fun broadcast(intent: Intent): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      0,
      intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
      FLAGS,
    )

  private fun uri(kind: String, vararg parts: String): Uri =
    Uri.Builder()
      .scheme("persistent-alarm")
      .authority(kind)
      .apply { parts.forEach { appendPath(it) } }
      .build()

  companion object {
    const val ACTION_TRIGGER = "com.persistentalarm.TRIGGER"
    const val ACTION_CHECK = "com.persistentalarm.CHECK"
    const val ACTION_ACT = "com.persistentalarm.ACT"
    const val ACTION_SNOOZE = "com.persistentalarm.SNOOZE"
    const val ACTION_STOP = "com.persistentalarm.STOP"
    const val ACTION_DISMISS = "com.persistentalarm.DISMISS"

    private const val EXTRA_ID = "id"
    private const val EXTRA_OCCURRENCE = "occurrence"
    private const val EXTRA_ACTION_ID = "actionId"
    private const val EXTRA_COMPLETES = "completes"
    private const val EXTRA_SNOOZE_MINUTES = "snoozeMinutes"

    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun triggerId(intent: Intent): String? = intent.data?.pathSegments?.firstOrNull()

    fun tap(intent: Intent): Tap? {
      return Tap(
        id = intent.getStringExtra(EXTRA_ID) ?: return null,
        occurrence = intent.getStringExtra(EXTRA_OCCURRENCE) ?: return null,
        actionId = intent.getStringExtra(EXTRA_ACTION_ID),
        completes = intent.getBooleanExtra(EXTRA_COMPLETES, false),
        snoozeMinutes = intent.getIntExtra(EXTRA_SNOOZE_MINUTES, 0),
      )
    }
  }
}
