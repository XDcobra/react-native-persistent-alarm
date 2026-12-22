package com.persistentalarm.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.util.Log
import com.persistentalarm.core.Level
import com.persistentalarm.core.TriggerMethod
import com.persistentalarm.core.TriggerPolicy
import com.persistentalarm.engine.RegistrationRequest
import com.persistentalarm.engine.RegistrationResult
import com.persistentalarm.engine.TriggerRegistrar
import java.time.Instant

/** Registers triggers with [AlarmManager]. Every item has at most one, the next one. */
internal class AlarmScheduler(context: Context, private val intents: AlarmIntents) :
  TriggerRegistrar {
  private data class Registered(val at: Instant, val method: TriggerMethod)

  private val alarmManager = context.getSystemService(AlarmManager::class.java)

  /** What this process registered, to skip needless calls. A null value means "nothing planned". */
  private val registered = HashMap<String, Registered?>()
  private var registeredCheck: Instant? = null

  override fun exactAllowed(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

  /** Has to be called when a trigger arrives, because it is no longer registered then. */
  @Synchronized
  fun delivered(id: String?) {
    if (id == null) registeredCheck = null else registered.remove(id)
  }

  @Synchronized
  override fun sync(
    requests: List<RegistrationRequest>,
    lastFiredAt: Instant?,
    checkAt: Instant?,
  ): RegistrationResult {
    var exact = exactAllowed()
    var failure: String? = null
    val planned = requests.filter { it.at != null }.sortedBy { it.at }
    // Android accepts at most 500 alarms per app. The later ones move up as soon as one has fired.
    val near = planned.take(MAX_REGISTERED)
    val nearIds = near.map { it.id }.toSet()

    (registered.keys + requests.map { it.id }).filter { it !in nearIds }.forEach { id ->
      if (!registered.containsKey(id) || registered[id] != null) remove(id)
      registered[id] = null
    }

    var previousAt = lastFiredAt
    for (request in near) {
      val at = request.at ?: continue
      val level = request.level ?: Level.NORMAL
      try {
        exact = register(request.id, at, level, previousAt, exact)
      } catch (error: RuntimeException) {
        Log.e(TAG, "The system refused a trigger", error)
        failure = error.javaClass.simpleName
        registered.remove(request.id)
      }
      previousAt = at
    }
    // Forget removed items, so the map does not grow forever.
    registered.keys.retainAll(requests.map { it.id }.toSet())

    try {
      registerCheck(checkAt)
    } catch (error: RuntimeException) {
      Log.e(TAG, "The system refused the check", error)
      failure = failure ?: error.javaClass.simpleName
      registeredCheck = null
    }
    return RegistrationResult(exact, failure)
  }

  @Synchronized
  override fun remove(id: String) {
    registered.remove(id)
    intents.existing(intents.trigger(id))?.let {
      alarmManager.cancel(it)
      it.cancel()
    }
  }

  /** Returns whether exact alarms are still allowed, because that can change at any time. */
  private fun register(
    id: String,
    at: Instant,
    level: Level,
    previousAt: Instant?,
    exact: Boolean,
  ): Boolean {
    val method = TriggerPolicy.choose(level, at, previousAt, exact)
    if (registered[id] == Registered(at, method)) return exact
    val operation = intents.triggerPending(id)
    try {
      set(method, at, operation)
      registered[id] = Registered(at, method)
      return exact
    } catch (error: SecurityException) {
      Log.w(TAG, "Exact alarms are not allowed, using an inexact one", error)
      set(TriggerMethod.INEXACT_WHILE_IDLE, at, operation)
      registered[id] = Registered(at, TriggerMethod.INEXACT_WHILE_IDLE)
      return false
    }
  }

  private fun set(method: TriggerMethod, at: Instant, operation: PendingIntent) {
    val millis = at.toEpochMilli()
    when (method) {
      TriggerMethod.ALARM_CLOCK ->
        alarmManager.setAlarmClock(
          AlarmManager.AlarmClockInfo(millis, intents.launchPending()),
          operation,
        )
      TriggerMethod.EXACT_WHILE_IDLE ->
        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, operation)
      TriggerMethod.INEXACT_WHILE_IDLE ->
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, operation)
    }
  }

  /**
   * The check is always inexact. When the user takes away the permission for exact alarms, Android
   * deletes the exact ones without a message, but keeps this one.
   */
  private fun registerCheck(at: Instant?) {
    if (at == registeredCheck && at != null) return
    if (at == null) {
      intents.existing(intents.check())?.let { alarmManager.cancel(it) }
    } else {
      set(TriggerMethod.INEXACT_WHILE_IDLE, at, intents.checkPending())
    }
    registeredCheck = at
  }

  private companion object {
    const val TAG = "PersistentAlarm"
    const val MAX_REGISTERED = 400
  }
}
