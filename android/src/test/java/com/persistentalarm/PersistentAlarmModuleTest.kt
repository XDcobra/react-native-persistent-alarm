package com.persistentalarm

import android.app.NotificationManager
import com.facebook.react.bridge.BridgeReactContext
import com.facebook.react.bridge.Promise
import com.persistentalarm.store.AlarmDatabase
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

/** The JSON contract between the module and JavaScript. */
@RunWith(RobolectricTestRunner::class)
class PersistentAlarmModuleTest {
  private val context = RuntimeEnvironment.getApplication()
  private lateinit var module: PersistentAlarmModule

  private val alarm =
    """
    {"id":"wake-up","title":"Wake up","snoozeMinutes":5,
     "schedule":{"type":"dates","time":"08:00","dates":["2090-01-01","2090-01-03"]}}
    """
  private val reminder =
    """
    {"id":"plants","schedule":{"type":"weekly","time":"08:00","days":["mon"]},
     "stages":[{"afterMinutes":0,"title":"Water the plants","level":"quiet"}],
     "actions":[{"id":"done","title":"Done","completes":true}]}
    """

  @Before
  fun start() {
    forgetProcess()
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
    module = PersistentAlarmModule(BridgeReactContext(context))
  }

  @After
  fun stop() {
    AlarmDatabase.get(context).close()
    forgetProcess()
  }

  private fun forgetProcess() {
    listOf(AlarmRuntime::class.java, AlarmDatabase::class.java).forEach { type ->
      type.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }
  }

  private class Answer(val value: Any?, val errorCode: String?, val errorMessage: String?)

  private fun ask(call: (Promise) -> Unit): Answer {
    val done = CountDownLatch(1)
    var answer: Answer? = null
    // The promise of React Native needs native code to reject.
    val promise =
      Proxy.newProxyInstance(Promise::class.java.classLoader, arrayOf(Promise::class.java)) {
        _,
        method,
        arguments ->
        val texts = arguments.orEmpty().map { it as? String }
        answer =
          if (method.name == "resolve") Answer(arguments?.firstOrNull(), null, null)
          else Answer(null, texts.getOrNull(0), texts.getOrNull(1))
        done.countDown()
        null
      } as Promise
    call(promise)
    assertTrue(done.await(30, TimeUnit.SECONDS))
    return checkNotNull(answer)
  }

  private fun json(call: (Promise) -> Unit) = JSONObject(checkNotNull(ask(call).value) as String)

  private fun list(call: (Promise) -> Unit) = JSONArray(checkNotNull(ask(call).value) as String)

  @Test
  fun `the result of an alarm says what to expect`() {
    val result = json { module.scheduleAlarm(alarm, it) }
    assertEquals("wake-up", result.getString("id"))
    assertEquals("exact", result.getString("precision"))
    assertTrue(result.getBoolean("breaksThroughSilent"))
    assertEquals("2090-01-03T08:00", result.getString("scheduledUntil"))
    assertEquals("2090-01-01T08:00", result.getString("nextOccurrence"))
    assertTrue(result.getLong("nextTriggerAt") > System.currentTimeMillis())
  }

  @Test
  fun `without exact alarms the result does not promise anything`() {
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    val result = json { module.scheduleAlarm(alarm, it) }
    assertEquals("inexact", result.getString("precision"))
    assertFalse(result.getBoolean("breaksThroughSilent"))
    val warnings = result.getJSONArray("warnings")
    val ids = (0 until warnings.length()).map { warnings.getJSONObject(it).getString("id") }
    assertTrue("exact-alarms" in ids)
  }

  @Test
  fun `a quiet reminder is no alarm and has no end`() {
    val result = json { module.scheduleReminder(reminder, it) }
    assertFalse(result.getBoolean("breaksThroughSilent"))
    assertTrue(result.isNull("scheduledUntil"))
  }

  @Test
  fun `planned items come back with their options`() {
    ask { module.scheduleAlarm(alarm, it) }
    ask { module.scheduleReminder(reminder, it) }
    val items = list { module.getScheduled(it) }
    assertEquals(2, items.length())
    val plants = items.getJSONObject(0)
    assertEquals("plants", plants.getString("id"))
    assertEquals("reminder", plants.getString("type"))
    assertEquals("quiet", plants.getString("nextLevel"))
    assertTrue(plants.isNull("openOccurrence"))
    assertEquals(
      "Water the plants",
      plants.getJSONObject("options").getJSONArray("stages").getJSONObject(0).getString("title"),
    )
    ask { module.cancel("plants", it) }
    assertEquals(1, list { module.getScheduled(it) }.length())
  }

  @Test
  fun `events are delivered until they are acknowledged`() {
    ask { module.scheduleAlarm(alarm, it) }
    assertNull(ask { module.complete("wake-up", "2090-01-01T08:00", it) }.errorCode)
    assertNull(ask { module.complete("wake-up", "2090-01-01T08:00", it) }.errorCode)
    val events = list { module.getEvents(100.0, it) }
    assertEquals(1, events.length())
    val event = events.getJSONObject(0)
    assertEquals("completed", event.getString("type"))
    assertEquals("app", event.getString("source"))
    assertEquals(1, list { module.getEvents(100.0, it) }.length())
    ask { module.acknowledgeEvents(JSONArray(listOf(event.getString("eventId"))).toString(), it) }
    assertEquals(0, list { module.getEvents(100.0, it) }.length())
  }

  @Test
  fun `errors have stable codes`() {
    val invalid = ask { module.scheduleAlarm("{}", it) }
    assertEquals("E_INVALID_ARGUMENT", invalid.errorCode)
    assertTrue(checkNotNull(invalid.errorMessage).contains("is required"))
    assertEquals("E_INVALID_ARGUMENT", ask { module.scheduleAlarm("nonsense", it) }.errorCode)
    assertEquals("E_INVALID_ARGUMENT", ask { module.acknowledgeEvents("nonsense", it) }.errorCode)
    assertEquals("E_INVALID_ARGUMENT", ask { module.snooze("wake-up", 1.5, it) }.errorCode)
    assertEquals("E_INVALID_ARGUMENT", ask { module.openSettings("nowhere", it) }.errorCode)
    assertEquals(
      "E_UNKNOWN_ID",
      ask { module.complete("wake-up", "2090-01-01T08:00", it) }.errorCode,
    )
    val past = alarm.replace("2090", "2020")
    assertEquals("E_NO_FUTURE_OCCURRENCE", ask { module.scheduleAlarm(past, it) }.errorCode)
    assertEquals("E_NO_ACTIVITY", ask { module.requestNotificationPermission(it) }.errorCode)
  }

  @Test
  fun `a test is planned within the requested time`() {
    val before = System.currentTimeMillis()
    val result = json { module.runTest("""{"inSeconds":10,"level":"loud"}""", it) }
    assertEquals("__test", result.getString("id"))
    val wait = result.getLong("nextTriggerAt") - before
    assertTrue("$wait", wait in 9_000..11_500)
    assertEquals(
      "E_INVALID_ARGUMENT",
      ask { module.runTest("""{"inSeconds":10,"level":"extreme"}""", it) }.errorCode,
    )
  }

  private fun plannedTest() =
    list { module.getScheduled(it) }.getJSONObject(0).getJSONObject("options")

  @Test
  fun `a test has the texts of the phone or those of the app`() {
    ask { module.runTest("""{"inSeconds":10,"level":"alarm"}""", it) }
    val stage = plannedTest().getJSONArray("stages").getJSONObject(0)
    assertEquals("Test", stage.getString("title"))
    assertEquals("This is how it looks and sounds.", stage.getString("body"))
    assertEquals("Done", plannedTest().getJSONArray("actions").getJSONObject(0).getString("title"))

    val own = """{"inSeconds":10,"level":"alarm","title":"Probe","doneText":"Ok","sound":"silent"}"""
    ask { module.runTest(own, it) }
    assertEquals(
      "Probe",
      plannedTest().getJSONArray("stages").getJSONObject(0).getString("title"),
    )
    assertEquals("Ok", plannedTest().getJSONArray("actions").getJSONObject(0).getString("title"))
    assertEquals("silent", plannedTest().getString("sound"))
  }

  @Test
  fun `a planned test can be cancelled`() {
    ask { module.runTest("""{"inSeconds":10,"level":"alarm"}""", it) }
    assertEquals(1, list { module.getScheduled(it) }.length())
    assertNull(ask { module.cancel("__test", it) }.errorCode)
    assertEquals(0, list { module.getScheduled(it) }.length())
    assertNull(ask { module.cancel("__test", it) }.errorCode)
  }

  @Test
  fun `the permission for alarms follows the setting of the phone`() {
    assertEquals("granted", ask { module.requestAlarmPermission(it) }.value)
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    assertEquals("blocked", ask { module.requestAlarmPermission(it) }.value)
  }

  @Test
  fun `the reliability report is a list`() {
    val report = list { module.getReliability(it) }
    assertEquals("notifications", report.getJSONObject(0).getString("id"))
    assertEquals("ok", report.getJSONObject(0).getString("status"))
  }
}
