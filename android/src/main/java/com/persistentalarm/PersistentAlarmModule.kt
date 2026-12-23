package com.persistentalarm

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.modules.core.PermissionAwareActivity
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.EventSource
import com.persistentalarm.core.ItemSpec
import com.persistentalarm.core.LocalTimes
import com.persistentalarm.core.OccurrenceCalculator
import com.persistentalarm.core.Sound
import com.persistentalarm.core.SpecException
import com.persistentalarm.core.SpecLimits
import com.persistentalarm.core.SpecParser
import com.persistentalarm.core.TestTexts
import com.persistentalarm.engine.Cause
import com.persistentalarm.engine.EngineException
import com.persistentalarm.engine.ScheduleOutcome
import com.persistentalarm.reliability.ReliabilityChecker
import com.persistentalarm.reliability.SettingsOpener
import com.persistentalarm.reliability.SettingsTarget
import com.persistentalarm.store.StoredItem
import java.time.Instant
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The bridge to JavaScript. Options and results are JSON strings, so both platforms share a format.
 * Nothing in here is needed for an alarm to fire.
 */
class PersistentAlarmModule(reactContext: ReactApplicationContext) :
  NativePersistentAlarmSpec(reactContext) {

  private val runtime = AlarmRuntime.get(reactContext)
  private val reliability = ReliabilityChecker(runtime.context, runtime.channels, runtime.scheduler)
  private val settings = SettingsOpener(runtime.context, runtime.channels)
  private val parser = SpecParser()
  private val liveEvents: (List<AlarmEvent>) -> Unit = { events ->
    events.forEach { emitOnEvent(it.toJson().toString()) }
  }

  override fun initialize() {
    super.initialize()
    runtime.liveEvents = liveEvents
    // After "force stop" nothing is registered anymore until the user opens the app again.
    runtime.execute { runtime.engine.process(Cause.RESTART) }
  }

  override fun invalidate() {
    if (runtime.liveEvents === liveEvents) runtime.liveEvents = null
    super.invalidate()
  }

  override fun scheduleAlarm(options: String, promise: Promise) = schedule(promise) {
    parser.parseAlarm(options)
  }

  override fun scheduleReminder(options: String, promise: Promise) = schedule(promise) {
    parser.parseReminder(options)
  }

  override fun complete(id: String, occurrence: String, promise: Promise) = answer(promise) {
    runtime.engine.complete(id, occurrence, EventSource.APP)
    null
  }

  override fun undoComplete(id: String, occurrence: String, promise: Promise) = answer(promise) {
    runtime.engine.undoComplete(id, occurrence)
    null
  }

  override fun snooze(id: String, minutes: Double, promise: Promise) = answer(promise) {
    val whole = minutes.toInt()
    if (whole.toDouble() != minutes || whole !in 1..SpecLimits.MAX_SNOOZE_MINUTES) {
      throw SpecException(
        "minutes",
        "must be a whole number between 1 and ${SpecLimits.MAX_SNOOZE_MINUTES}",
      )
    }
    runtime.engine.snooze(id, whole, EventSource.APP)
    null
  }

  override fun stopRinging(promise: Promise) = answer(promise) {
    runtime.engine.stop(EventSource.APP)
    null
  }

  override fun cancel(id: String, promise: Promise) = answer(promise) {
    runtime.engine.cancel(id)
    null
  }

  override fun getScheduled(promise: Promise) = answer(promise) {
    val items = runtime.engine.items().filter { it.next != null || it.state.open != null }
    JSONArray(items.map { describe(it) }).toString()
  }

  override fun getEvents(limit: Double, promise: Promise) = answer(promise) {
    val events = runtime.engine.events(limit.toInt().coerceIn(1, MAX_EVENTS))
    JSONArray(events.map { JSONObject(it.json) }).toString()
  }

  override fun acknowledgeEvents(eventIds: String, promise: Promise) = answer(promise) {
    val ids = JSONArray(eventIds)
    runtime.engine.acknowledge(List(ids.length()) { ids.getString(it) })
    null
  }

  override fun getReliability(promise: Promise) = answer(promise) {
    ReliabilityChecker.toJson(reliability.report()).toString()
  }

  override fun openSettings(target: String, promise: Promise) = answer(promise) {
    val known =
      SettingsTarget.fromJson(target)
        ?: throw SpecException("target", "is not a known settings page: \"$target\"")
    if (!settings.open(known)) throw IllegalStateException("No settings page could be opened")
    null
  }

  override fun runTest(options: String, promise: Promise) = schedule(promise) {
    val context: Context = runtime.context
    val texts =
      TestTexts(
        title = context.getString(R.string.persistent_alarm_test_title),
        body = context.getString(R.string.persistent_alarm_test_body),
        action = context.getString(R.string.persistent_alarm_test_action),
      )
    parser.parseTest(options, texts, Instant.now())
  }

  override fun requestNotificationPermission(promise: Promise) {
    val context = runtime.context
    val enabled = { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    val permission = Manifest.permission.POST_NOTIFICATIONS
    if (
      Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    ) {
      // There is nothing to ask for. When notifications are off, only the settings help.
      promise.resolve(if (enabled()) "granted" else "blocked")
      return
    }
    val activity = reactApplicationContext.currentActivity
    if (activity !is PermissionAwareActivity) {
      promise.reject("E_NO_ACTIVITY", "The permission can only be requested while the app is open")
      return
    }
    activity.runOnUiThread {
      try {
        activity.requestPermissions(arrayOf(permission), PERMISSION_REQUEST) { code, _, results ->
          if (code != PERMISSION_REQUEST) return@requestPermissions false
          val granted = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
          val mayAskAgain = activity.shouldShowRequestPermissionRationale(permission)
          promise.resolve(if (granted) "granted" else if (mayAskAgain) "denied" else "blocked")
          true
        }
      } catch (error: RuntimeException) {
        promise.reject("E_INTERNAL", error.message, error)
      }
    }
  }

  /** Android has no dialog for it. The user allows exact alarms in the settings. */
  override fun requestAlarmPermission(promise: Promise) = answer(promise) {
    if (runtime.scheduler.exactAllowed()) "granted" else "blocked"
  }

  private fun schedule(promise: Promise, read: () -> ItemSpec) = answer(promise) {
    val outcome = runtime.engine.schedule(read())
    if (outcome.failure != null) {
      throw IllegalStateException("Android refused the alarm: ${outcome.failure}")
    }
    describe(outcome).toString()
  }

  private fun describe(outcome: ScheduleOutcome): JSONObject {
    val spec = outcome.spec
    val rings = spec.stages.any { it.level.rings }
    val last = OccurrenceCalculator.last(spec.schedule)
    return JSONObject()
      .put("id", spec.id)
      .put("precision", if (outcome.exact) "exact" else "inexact")
      .put("breaksThroughSilent", rings && outcome.exact && spec.sound != Sound.Silent)
      .put("scheduledUntil", last?.let { LocalTimes.formatKey(it) } ?: JSONObject.NULL)
      .put("nextOccurrence", outcome.next?.occurrence ?: JSONObject.NULL)
      .put("nextTriggerAt", outcome.next?.at?.toEpochMilli() ?: JSONObject.NULL)
      .put("warnings", ReliabilityChecker.toJson(reliability.warnings(spec)))
  }

  private fun describe(item: StoredItem): JSONObject {
    val open = item.state.open
    return JSONObject()
      .put("id", item.spec.id)
      .put("type", item.spec.kind.json)
      .put("nextOccurrence", item.next?.occurrence ?: JSONObject.NULL)
      .put("nextTriggerAt", item.next?.at?.toEpochMilli() ?: JSONObject.NULL)
      .put("nextLevel", item.next?.level?.json ?: JSONObject.NULL)
      .put("precision", if (runtime.scheduler.exactAllowed()) "exact" else "inexact")
      .put("openOccurrence", open?.key ?: JSONObject.NULL)
      .put("snoozedUntil", open?.snoozedUntil?.toEpochMilli() ?: JSONObject.NULL)
      .put("options", SpecParser.write(item.spec))
  }

  /** Runs [work] on the thread of the library and turns errors into readable rejections. */
  private fun answer(promise: Promise, work: () -> String?) {
    runtime.execute {
      try {
        promise.resolve(work())
      } catch (error: SpecException) {
        promise.reject("E_INVALID_ARGUMENT", error.message, error)
      } catch (error: JSONException) {
        promise.reject("E_INVALID_ARGUMENT", error.message, error)
      } catch (error: EngineException) {
        promise.reject(error.code, error.message, error)
      } catch (error: Exception) {
        promise.reject("E_INTERNAL", error.message, error)
      }
    }
  }

  companion object {
    const val NAME = NativePersistentAlarmSpec.NAME
    private const val MAX_EVENTS = 500
    private const val PERMISSION_REQUEST = 0x5041
  }
}
