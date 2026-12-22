package com.persistentalarm.ring

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.core.EventSource
import com.persistentalarm.schedule.AlarmIntents

/**
 * Takes the tap on an action with `opensApp`, stores it and then opens the app. Android does not
 * allow a receiver to open an activity after a tap on a notification.
 */
class OpenAppActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val tap = AlarmIntents.tap(intent)
    val actionId = tap?.actionId
    if (tap == null || actionId == null || savedInstanceState != null) {
      finish()
      return
    }
    val runtime = AlarmRuntime.get(this)
    runtime.execute {
      try {
        runtime.engine.act(
          tap.id,
          tap.occurrence,
          actionId,
          tap.completes,
          EventSource.NOTIFICATION,
        )
      } finally {
        runOnUiThread {
          try {
            runtime.intents.launch()?.let { startActivity(it) }
          } catch (error: RuntimeException) {
            Log.w("PersistentAlarm", "Could not open the app", error)
          }
          finish()
        }
      }
    }
  }
}
