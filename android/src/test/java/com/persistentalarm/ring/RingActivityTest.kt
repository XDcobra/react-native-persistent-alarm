package com.persistentalarm.ring

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextClock
import android.widget.TextView
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.PersistentAlarm
import com.persistentalarm.core.Action
import com.persistentalarm.core.AlarmSpec
import com.persistentalarm.core.ButtonTexts
import com.persistentalarm.core.EventSource
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.OccurrenceStatus
import com.persistentalarm.core.RingScreen
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.Sound
import com.persistentalarm.core.TimeZonePolicy
import com.persistentalarm.engine.Cause
import com.persistentalarm.store.AlarmDatabase
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowChoreographer

/** The full screen view together with the real engine, database and notifications. */
@RunWith(RobolectricTestRunner::class)
class RingActivityTest {
  private val context: Application = RuntimeEnvironment.getApplication()
  private val keyguard = shadowOf(context.getSystemService(KeyguardManager::class.java))
  private lateinit var runtime: AlarmRuntime
  private lateinit var view: ActivityController<RingActivity>
  private val occurrences = mutableMapOf<String, String>()

  @Before
  fun start() {
    forgetProcess()
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(context).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED)
    runtime = AlarmRuntime.get(context)
    // The first access creates the database, which takes a moment.
    runtime.engine.items()
  }

  @After
  fun stop() {
    settle()
    if (::view.isInitialized) close()
    AlarmDatabase.get(context).close()
    forgetProcess()
    setAnimations(true)
  }

  /** What is left of a process that was killed: only the database. */
  private fun forgetProcess() {
    listOf(AlarmRuntime::class.java, AlarmDatabase::class.java).forEach { type ->
      type.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }
    RingSession.clear()
    RingSession.question?.let { RingSession.closeQuestion(it.id, it.occurrence) }
  }

  /** Waits for the background thread and the main thread. */
  private fun settle() {
    repeat(3) {
      shadowOf(Looper.getMainLooper()).idle()
      val done = CountDownLatch(1)
      runtime.execute { done.countDown() }
      assertTrue(done.await(30, TimeUnit.SECONDS))
    }
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun pass(duration: Duration) = shadowOf(Looper.getMainLooper()).idleFor(duration)

  /** Adds an alarm that is due now and again tomorrow, and lets it ring. */
  private fun ring(
    id: String = "plants",
    ringScreen: RingScreen = RingScreen(slideToStop = true, actionsAfterStop = true),
    body: String? = "Water the plants",
    actions: List<Action> =
      listOf(
        Action("done", "Done", completes = true),
        Action("skip", "Not today"),
        Action("open", "Open", opensApp = true),
      ),
    snoozeMinutes: Int? = 10,
    lockScreen: LockScreen = LockScreen.FULL,
    buttonTexts: ButtonTexts = ButtonTexts(),
  ) {
    val at = Instant.now().plusMillis(1200).truncatedTo(ChronoUnit.SECONDS)
    val local = LocalDateTime.ofInstant(at, ZoneOffset.UTC)
    runtime.engine.schedule(
      AlarmSpec(
        id = id,
        title = "Alarm $id",
        body = body,
        schedule =
          Schedule.Dates(
            local.toLocalTime(),
            listOf(local.toLocalDate(), local.toLocalDate().plusDays(1)),
          ),
        timeZone = TimeZonePolicy.Fixed(ZoneOffset.UTC),
        // The real ringing service runs in these tests, so nothing may even try to play.
        sound = Sound.Silent,
        vibrate = false,
        snoozeMinutes = snoozeMinutes,
        actions = actions,
        lockScreen = lockScreen,
        buttonTexts = buttonTexts,
        ringScreen = ringScreen,
      )
    )
    occurrences[id] = checkNotNull(next(id))
    Thread.sleep((at.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0) + 5)
    runtime.engine.process(Cause.DELIVERY, id)
    settle()
  }

  private fun open() {
    view = Robolectric.buildActivity(RingActivity::class.java).setup()
    settle()
  }

  private fun close() {
    if (!view.get().isDestroyed) view.destroy()
  }

  private fun ringAndOpen(ringScreen: RingScreen = RingScreen(true, true)) {
    ring(ringScreen = ringScreen)
    open()
  }

  /** Rings, slides to the end and waits until the buttons of the question listen. */
  private fun ringAndAsk() {
    ringAndOpen()
    slideToStop()
    assertAsks()
    pass(Duration.ofSeconds(1))
  }

  private val decor: View
    get() = view.get().window.decorView

  private fun slide() = decor.all<SlideToStop>().singleOrNull()

  private fun slideToStop(part: Float = 1f) {
    val slide = checkNotNull(slide())
    Fingers { slide.dispatchTouchEvent(it) }.slide(40f, 40f + (slide.width - 88) * part)
    settle()
  }

  private fun texts() = decor.all<TextView>().filter { it !is TextClock }.map { it.text.toString() }

  private fun buttons() = decor.all<Button>().map { it.text.toString() }

  private fun button(text: String) = decor.all<Button>().first { it.text.toString() == text }

  private fun tap(text: String) {
    button(text).performClick()
    settle()
  }

  private fun events() = runtime.engine.events(100).map { JSONObject(it.json) }

  private fun types() = events().map { it.getString("type") }

  private fun next(id: String = "plants") =
    runtime.engine.items().single { it.spec.id == id }.next?.occurrence

  private fun status(id: String = "plants") =
    runtime.engine.items().single { it.spec.id == id }.state.occurrences[occurrences[id]]?.status

  private fun keepsScreenOn() =
    view.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

  /** Nothing new can be stored during [work], like on a phone without free space. */
  private fun withFullStorage(work: () -> Unit) {
    val database = AlarmDatabase.get(context).writableDatabase
    database.execSQL(
      "CREATE TRIGGER full BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT, 'full'); END"
    )
    try {
      work()
    } finally {
      database.execSQL("DROP TRIGGER full")
    }
  }

  private fun assertAsks() {
    assertFalse(view.get().isFinishing)
    assertEquals(listOf("Done", "Not today", "Open", "Later"), buttons())
    assertEquals(listOf("Alarm is off", "Water the plants"), texts().take(2))
  }

  private fun assertNothingRecorded() {
    settle()
    assertTrue(view.get().isFinishing)
    assertNull(RingSession.question)
    assertEquals(listOf("fired", "stopped"), types())
    assertEquals(OccurrenceStatus.ENDED, status())
  }

  // While it rings

  @Test
  fun `without the option the buttons stay as they were`() {
    ringAndOpen(RingScreen())
    assertNull(slide())
    assertEquals(
      listOf("Done", "Not today", "Open", "Snooze 10 minutes", "Stop"),
      buttons(),
    )
    assertTrue("Water the plants" in texts())
    tap("Stop")
    assertNothingRecorded()
  }

  @Test
  fun `while it rings there is only silence to choose from`() {
    ringAndOpen()
    assertEquals(listOf("Snooze 10 minutes"), buttons())
    assertEquals(listOf("Alarm plants", "Snooze 10 minutes", "Slide to stop"), texts())
    assertEquals("Stop ringing", slide()?.contentDescription)
    assertTrue(button("Snooze 10 minutes").height >= 88)
    assertTrue(keepsScreenOn())

    slideToStop(0.5f)
    assertEquals(listOf("fired"), types())
    assertNotNull(RingSession.current)
    tap("Snooze 10 minutes")
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "snoozed"), types())
  }

  @Test
  fun `each part of the option works alone`() {
    ringAndOpen(RingScreen(slideToStop = true))
    assertEquals(listOf("Done", "Not today", "Open", "Snooze 10 minutes"), buttons())
    slideToStop()
    assertNothingRecorded()
    close()

    ring(id = "other", ringScreen = RingScreen(actionsAfterStop = true), snoozeMinutes = null)
    open()
    assertNull(slide())
    assertEquals(listOf("Stop"), buttons())
    tap("Stop")
    assertAsks()
  }

  @Test
  fun `without actions there is nothing to ask`() {
    ring(actions = emptyList(), snoozeMinutes = null)
    open()
    assertEquals(listOf("Alarm plants", "Water the plants", "Slide to stop"), texts())
    slideToStop()
    assertNothingRecorded()
  }

  @Test
  fun `the texts of the app are used`() {
    ring(
      ringScreen = RingScreen(true, true, stoppedText = "Wecker ist aus"),
      buttonTexts = ButtonTexts("Aus", "Noch 10 Minuten", "Jetzt nicht"),
    )
    open()
    assertEquals(listOf("Alarm plants", "Noch 10 Minuten", "Aus"), texts())
    // A screen reader must not read the text of the library in another language.
    assertEquals("Aus", slide()?.contentDescription)
    slideToStop()
    assertEquals(listOf("Wecker ist aus", "Water the plants"), texts().take(2))
    assertEquals("Jetzt nicht", buttons().last())
    // A screen reader announces the new view with it.
    assertEquals(
      listOf("Wecker ist aus"),
      decor.tree().mapNotNull { it.accessibilityPaneTitle?.toString() },
    )
  }

  @Test
  fun `the track is in reach on a small screen with large text`() {
    RuntimeEnvironment.setQualifiers("w320dp-h240dp-land")
    RuntimeEnvironment.setFontScale(2f)
    ringAndOpen()
    val slide = checkNotNull(slide())
    val position = IntArray(2).also { slide.getLocationInWindow(it) }
    assertTrue(slide.height >= 88)
    assertTrue(position[1] >= 0)
    assertTrue(position[1] + slide.height <= decor.height)
  }

  @Test
  fun `snooze and stop are side by side on a phone that lies on its side`() {
    RuntimeEnvironment.setQualifiers("w640dp-h320dp-land")
    ringAndOpen()
    val slide = checkNotNull(slide())
    val snooze = decor.all<Button>().single { it.text.startsWith("Snooze") }
    val left = IntArray(2).also { snooze.getLocationInWindow(it) }
    val right = IntArray(2).also { slide.getLocationInWindow(it) }
    assertEquals(left[1] + snooze.height / 2, right[1] + slide.height / 2)
    assertTrue(left[0] + snooze.width < right[0])
    assertTrue(right[1] + slide.height <= decor.height)
    slideToStop()
    assertAsks()
  }

  @Test
  fun `the rings lie behind the time and end with the sound`() {
    ringAndOpen()
    val pulse = decor.all<PulseLayout>().single()
    val time = decor.all<TextClock>().single()
    val rings = (0 until 2).map { pulse.getChildAt(it) }
    val center = IntArray(2).also { time.getLocationInWindow(it) }
    for (ring in rings) {
      assertEquals(center[0] + time.width / 2f, ring.left + ring.translationX + ring.width / 2f, 1f)
      assertEquals(center[1] + time.height / 2f, ring.top + ring.translationY + ring.height / 2f, 1f)
    }
    // Everything else is drawn after them.
    assertTrue(time in pulse.getChildAt(2).tree())
    slideToStop()
    assertTrue(rings.none { it.visibility == View.VISIBLE })
  }

  // The question after it was stopped

  @Test
  fun `the alarm is over before the question comes`() {
    ringAndAsk()
    assertNull(RingSession.current)
    assertEquals(listOf("fired", "stopped"), types())
    assertEquals("full-screen", events().last().getString("source"))
    assertEquals(OccurrenceStatus.ENDED, status())
    assertFalse(keepsScreenOn())
    assertTrue(decor.all<PulseLayout>().isEmpty())
    assertEquals(1f, button("Done").alpha)
    assertEquals(0f, button("Done").translationY)
  }

  @Test
  fun `an action is stored like one of a ringing alarm`() {
    ringAndAsk()
    val tomorrow = next()
    val done = button("Done")
    done.performClick()
    done.performClick()
    settle()
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "stopped", "completed"), types())
    val completed = events().last()
    assertEquals("full-screen", completed.getString("source"))
    assertEquals("done", completed.getString("actionId"))
    assertEquals(occurrences["plants"], completed.getString("occurrence"))
    assertEquals(OccurrenceStatus.COMPLETED, status())
    assertEquals(tomorrow, next())
    assertNotNull(tomorrow)
  }

  @Test
  fun `an action that does not complete is stored once`() {
    ringAndAsk()
    val skip = button("Not today")
    skip.performClick()
    skip.performClick()
    settle()
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "stopped", "action"), types())
    assertEquals("skip", events().last().getString("actionId"))
    assertEquals(OccurrenceStatus.ENDED, status())
  }

  @Test
  fun `an action that opens the app unlocks first`() {
    keyguard.setKeyguardLocked(true)
    ringAndAsk()
    tap("Open")
    assertEquals(listOf("fired", "stopped", "action"), types())
    assertFalse(view.get().isFinishing)
    keyguard.setKeyguardLocked(false)
    settle()
    assertTrue(view.get().isFinishing)
  }

  @Test
  fun `a screen reader stops with a click and gets the question`() {
    ringAndOpen()
    slide()?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
    settle()
    assertAsks()
    assertEquals("Water the plants", view.get().title)
    assertTrue(decor.tree().any { it.accessibilityPaneTitle == "Alarm is off" })
  }

  @Test
  fun `later records nothing`() {
    ringAndAsk()
    tap("Later")
    assertNothingRecorded()
  }

  @Test
  fun `going back leaves the question but not the alarm`() {
    ringAndOpen()
    @Suppress("DEPRECATION") view.get().onBackPressed()
    settle()
    assertFalse(view.get().isFinishing)
    assertNotNull(RingSession.current)
    slideToStop()
    @Suppress("DEPRECATION") view.get().onBackPressed()
    assertNothingRecorded()
  }

  @Test
  fun `taps right after the stop answer nothing`() {
    // Otherwise the clock runs ahead to the end of the animations.
    setAnimations(false)
    ringAndOpen()
    setAnimations(false)
    slideToStop()
    button("Done").performClick()
    button("Later").performClick()
    settle()
    assertAsks()
    assertEquals(listOf("fired", "stopped"), types())
    pass(Duration.ofMillis(RingScreens.DEAF_MILLIS))
    tap("Done")
    assertEquals(listOf("fired", "stopped", "completed"), types())
  }

  @Test
  fun `a minute without a touch closes the question`() {
    ringAndAsk()
    pass(Duration.ofSeconds(50))
    Fingers { view.get().dispatchTouchEvent(it) }.slide(5f, 6f)
    pass(Duration.ofSeconds(50))
    assertFalse(view.get().isFinishing)
    pass(Duration.ofSeconds(11))
    assertNothingRecorded()
  }

  @Test
  fun `the question closes when the screen turns off`() {
    ringAndAsk()
    view.pause().stop()
    assertNothingRecorded()
  }

  @Test
  fun `a screen that turns off during the stop gets no question`() {
    ringAndOpen()
    checkNotNull(slide()).performClick()
    view.pause().stop()
    assertNothingRecorded()
  }

  @Test
  fun `a rotation keeps the question and the alarm`() {
    ringAndOpen()
    val slide = checkNotNull(slide())
    val fingers = Fingers { slide.dispatchTouchEvent(it) }
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 40f + slide.width))
    view.recreate()
    fingers.up(Finger(0, 40f + slide.width))
    settle()
    assertEquals(listOf("fired"), types())
    assertEquals(0f, checkNotNull(slide()).getChildAt(1).translationX)

    slideToStop()
    view.recreate()
    settle()
    assertAsks()
    assertEquals(1f, button("Done").alpha)
    pass(Duration.ofSeconds(1))
    tap("Done")
    assertEquals(listOf("fired", "stopped", "completed"), types())
  }

  @Test
  fun `another alarm takes the screen at once`() {
    ringAndAsk()
    ring(id = "other")
    assertEquals("Alarm other", texts().first())
    assertNotNull(slide())
    assertTrue(keepsScreenOn())
    // The question of the first alarm is gone and does not come back.
    pass(Duration.ofMinutes(2))
    assertFalse(view.get().isFinishing)
    tap("Snooze 10 minutes")
    assertTrue(view.get().isFinishing)
    assertFalse("completed" in types())
  }

  @Test
  fun `an alarm that waited for its turn rings instead of the question`() {
    ring(id = "first")
    ring(id = "second")
    open()
    assertEquals("Alarm first", texts().first())
    slideToStop()
    assertEquals("Alarm second", texts().first())
    slideToStop()
    assertAsks()
    assertEquals("second", RingSession.question?.id)
  }

  @Test
  fun `the same item can ring again`() {
    ringAndAsk()
    val content = checkNotNull(RingSession.question)
    RingSession.set(RingSession.State(content.copy(seq = content.seq + 1), 1000, backup = false))
    settle()
    assertNull(RingSession.question)
    assertNotNull(slide())
    RingSession.clear()
    settle()
    assertTrue(view.get().isFinishing)
  }

  @Test
  fun `a completion elsewhere closes the question and counts once`() {
    ringAndAsk()
    val done = button("Done")
    assertTrue(PersistentAlarm.complete(context, "plants", checkNotNull(occurrences["plants"])))
    done.performClick()
    settle()
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "stopped", "completed"), types())
    assertEquals("app", events().last().getString("source"))
  }

  @Test
  fun `stopping on the notification or in the app asks nothing`() {
    for ((id, source) in listOf("one" to EventSource.NOTIFICATION, "two" to EventSource.APP)) {
      ring(id = id)
      open()
      runtime.engine.stop(source, id, occurrences[id])
      settle()
      assertTrue(view.get().isFinishing)
      assertNull(RingSession.question)
      close()
    }
  }

  @Test
  fun `a second stop does not take the question away`() {
    ringAndOpen(RingScreen(actionsAfterStop = true))
    val stop = button("Stop")
    stop.performClick()
    stop.performClick()
    settle()
    assertAsks()
    assertEquals(listOf("fired", "stopped"), types())
  }

  @Test
  fun `an answer that cannot be stored leaves the question open`() {
    ringAndAsk()
    withFullStorage {
      tap("Done")
      tap("Not today")
      assertAsks()
      assertEquals(listOf("fired", "stopped"), types())
      assertEquals(OccurrenceStatus.ENDED, status())
    }
    tap("Done")
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "stopped", "completed"), types())
  }

  @Test
  fun `a stop that cannot be stored keeps ringing and asks nothing`() {
    ringAndOpen()
    withFullStorage {
      slideToStop()
      assertNotNull(RingSession.current)
      assertNull(RingSession.question)
      assertEquals(listOf("fired"), types())
    }
    pass(Duration.ofSeconds(1))
    slideToStop()
    assertAsks()
  }

  @Test
  fun `a process that dies before the answer leaves a stopped alarm`() {
    ringAndAsk()
    view.pause()
    AlarmDatabase.get(context).close()
    forgetProcess()
    runtime = AlarmRuntime.get(context)
    open()
    assertTrue(view.get().isFinishing)
    assertEquals(listOf("fired", "stopped"), types())
    assertEquals(OccurrenceStatus.ENDED, status())
  }

  // The lock screen

  @Test
  fun `a locked phone with hidden content does not ask`() {
    keyguard.setKeyguardLocked(true)
    ring(lockScreen = LockScreen.HIDDEN)
    open()
    assertEquals(listOf("Ringing", "Snooze 10 minutes", "Slide to stop"), texts())
    slideToStop()
    assertNothingRecorded()
  }

  @Test
  fun `the question reveals no more than the title when only that is allowed`() {
    keyguard.setKeyguardLocked(true)
    ring(lockScreen = LockScreen.TITLE_ONLY)
    open()
    slideToStop()
    assertEquals(listOf("Alarm is off", "Alarm plants"), texts().take(2))
    assertFalse("Water the plants" in texts())
    assertEquals("Alarm plants", view.get().title)
  }

  @Test
  fun `a question disappears when the phone locks and nothing may be shown`() {
    ring(lockScreen = LockScreen.HIDDEN)
    open()
    slideToStop()
    assertAsks()
    keyguard.setKeyguardLocked(true)
    view.pause().resume()
    assertNothingRecorded()
  }

  @Test
  fun `without a body the title is the question`() {
    ring(body = null)
    open()
    slideToStop()
    assertEquals(listOf("Alarm is off", "Alarm plants"), texts().take(2))
  }

  // Motion

  private fun rings() = decor.all<PulseLayout>().single().let { listOf(it.getChildAt(0), it.getChildAt(1)) }

  /** Lets frames come when the clock gets there, not as fast as possible. */
  private fun pauseFrames() {
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(10))
  }

  private fun frames(millis: Int) = repeat(millis / 20) { pass(Duration.ofMillis(20)) }

  @Test
  fun `the rings move while the view is visible and end with the sound`() {
    pauseFrames()
    ringAndOpen()
    val rings = rings()
    // Nobody can see it yet.
    frames(500)
    assertTrue(rings.all { it.alpha == 0f })

    view.get().setWindowVisible(true)
    frames(900)
    assertTrue(rings[0].scaleX in 1.1f..1.4f)
    assertTrue(rings[0].alpha in 0.2f..0.6f)
    assertEquals("the second one comes half a period later", 0f, rings[1].alpha)
    frames(400)
    assertTrue(rings[1].alpha > rings[0].alpha)
    assertTrue(rings[1].scaleX < rings[0].scaleX)

    view.get().setWindowVisible(false)
    frames(40)
    val hidden = rings.map { it.scaleX }
    frames(300)
    assertEquals(hidden, rings.map { it.scaleX })

    view.get().setWindowVisible(true)
    frames(400)
    checkNotNull(slide()).performClick()
    settle()
    assertTrue(rings.none { it.visibility == View.VISIBLE })
  }

  @Test
  fun `the question comes in from below, one part after the other`() {
    pauseFrames()
    ringAndOpen()
    checkNotNull(slide()).performClick()
    settle()
    frames(200)
    val first = decor.all<TextView>().first { it.text.toString() == "Alarm is off" }
    val last = button("Later")
    assertTrue(first.alpha > last.alpha)
    assertTrue(first.translationY < last.translationY)
    assertEquals(0f, last.alpha)
    frames(1000)
    assertTrue(decor.tree().all { it.alpha == 1f && it.translationY == 0f })
  }

  @Test
  fun `without animations nothing moves`() {
    ringAndOpen()
    setAnimations(false)
    val rings = rings()
    view.get().setWindowVisible(true)
    settle()
    val still = rings.map { listOf(it.scaleX, it.scaleY, it.alpha) }
    assertTrue(rings.all { it.alpha > 0f })
    pass(Duration.ofMillis(700))
    assertEquals(still, rings.map { listOf(it.scaleX, it.scaleY, it.alpha) })
    slideToStop()
    assertAsks()
    assertTrue(decor.tree().all { it.alpha == 1f && it.translationY == 0f })
  }
}
