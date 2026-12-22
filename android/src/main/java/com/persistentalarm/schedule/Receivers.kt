package com.persistentalarm.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.core.EventSource
import com.persistentalarm.engine.Cause
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "PersistentAlarm"

/** Android reports a receiver that takes longer than ten seconds as not responding. */
private const val RECEIVER_LIMIT_MILLIS = 8_000L

/**
 * Runs [work] on the background thread of the library.
 *
 * The broadcast is finished when the work is done, or after [RECEIVER_LIMIT_MILLIS] at the latest.
 * Work that takes longer continues under the wake lock of [AlarmRuntime.execute].
 */
private fun BroadcastReceiver.runInBackground(context: Context, work: (AlarmRuntime) -> Unit) {
  val runtime = AlarmRuntime.get(context)
  val result: BroadcastReceiver.PendingResult? = goAsync()
  val finished = AtomicBoolean()
  val finish = Runnable { if (finished.compareAndSet(false, true)) result?.finish() }
  val handler = Handler(Looper.getMainLooper())
  handler.postDelayed(finish, RECEIVER_LIMIT_MILLIS)
  runtime.execute {
    try {
      work(runtime)
    } finally {
      handler.removeCallbacks(finish)
      finish.run()
    }
  }
}

/** Receives the triggers from AlarmManager. */
class TriggerReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id =
      when (intent.action) {
        AlarmIntents.ACTION_TRIGGER -> AlarmIntents.triggerId(intent) ?: return
        AlarmIntents.ACTION_CHECK -> null
        else -> return
      }
    runInBackground(context) { runtime ->
      runtime.scheduler.delivered(id)
      // The trigger only says "look again". The stored state decides what is due, so a trigger of a
      // replaced, removed or completed item does nothing.
      runtime.engine.process(Cause.DELIVERY, id)
    }
  }
}

/** Receives taps on the buttons of a notification. Works without opening the app. */
class ActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val tap = AlarmIntents.tap(intent) ?: return
    val action = intent.action
    runInBackground(context) { runtime ->
      val engine = runtime.engine
      when (action) {
        AlarmIntents.ACTION_ACT ->
          tap.actionId?.let {
            engine.act(tap.id, tap.occurrence, it, tap.completes, EventSource.NOTIFICATION)
          }
        AlarmIntents.ACTION_SNOOZE ->
          if (tap.snoozeMinutes > 0) {
            engine.snooze(tap.id, tap.snoozeMinutes, EventSource.NOTIFICATION)
          }
        AlarmIntents.ACTION_STOP -> engine.stop(EventSource.NOTIFICATION, tap.id, tap.occurrence)
      }
    }
  }
}

/** Notices that a notification was swiped away. */
class DismissReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val tap = AlarmIntents.tap(intent) ?: return
    if (intent.action != AlarmIntents.ACTION_DISMISS) return
    runInBackground(context) { it.engine.dismissed(tap.id, tap.occurrence) }
  }
}

/** Plans everything again after events that make Android forget or move alarms. */
class SystemReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action !in ACTIONS) return
    Log.i(TAG, "Planning again after ${intent.action}")
    runInBackground(context) { it.engine.process(Cause.RESTART) }
  }

  private companion object {
    val ACTIONS =
      setOf(
        Intent.ACTION_LOCKED_BOOT_COMPLETED,
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,
        // AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED, added in API 31
        "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
      )
  }
}
