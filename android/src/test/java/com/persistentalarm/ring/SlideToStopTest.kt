package com.persistentalarm.ring

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
class SlideToStopTest {
  init {
    RuntimeEnvironment.getApplication().applicationInfo.flags =
      RuntimeEnvironment.getApplication().applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
  }

  private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
  private var stops = 0
  private lateinit var slide: SlideToStop
  private lateinit var fingers: Fingers

  /** The handle starts at 6 and is 76 wide, so it can go 300 pixels to the end. */
  private val way = 300f

  @Before
  fun show() {
    // Frames come when the clock gets there, not as fast as possible.
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
    show(View.LAYOUT_DIRECTION_LTR)
  }

  @After
  fun animate() = setAnimations(true)

  private fun show(direction: Int) {
    val parent = FrameLayout(activity)
    parent.layoutDirection = direction
    slide =
      SlideToStop(
        activity,
        "Slide to stop",
        ColorDrawable(Color.DKGRAY),
        Color.WHITE,
        Color.WHITE,
        Color.BLACK,
      ) {
        stops += 1
      }
    parent.addView(slide, FrameLayout.LayoutParams(388, FrameLayout.LayoutParams.WRAP_CONTENT))
    activity.setContentView(parent)
    fingers = Fingers { slide.dispatchTouchEvent(it) }
    settle()
    assertEquals(way, (slide.width - handle.width - 12).toFloat())
  }

  private val handle: View
    get() = slide.all<ImageView>().single()

  private val label: View
    get() = slide.all<TextView>().single()

  private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

  private fun settle() = pass(1000)

  /** Holds the finger still before letting go, so it is no swipe. */
  private fun slowly(from: Float, to: Float) {
    fingers.down(Finger(0, from))
    fingers.move(Finger(0, to))
    repeat(8) { fingers.move(Finger(0, to)) }
    fingers.up(Finger(0, to))
  }

  private fun assertAtStart() {
    settle()
    assertEquals(0f, handle.translationX)
    assertEquals(1f, label.alpha)
  }

  @Test
  fun `the handle follows the finger and the label fades`() {
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 130f))
    assertEquals(90f, handle.translationX)
    assertEquals(0.5f, label.alpha, 0.01f)
    fingers.move(Finger(0, 900f))
    assertEquals(way, handle.translationX)
    assertEquals(0f, label.alpha)
    fingers.move(Finger(0, -50f))
    assertEquals(0f, handle.translationX)
    assertEquals(0, stops)
  }

  @Test
  fun `letting go too early brings the handle back`() {
    slowly(40f, 40f + way * 0.58f)
    pass(32)
    assertTrue(handle.translationX > 0f)
    pass(SlideToStop.RETURN_MILLIS)
    assertEquals(0f, handle.translationX)
    assertEquals(1f, label.alpha)
    assertEquals(0, stops)
  }

  @Test
  fun `letting go late enough stops once`() {
    slowly(40f, 40f + way * 0.62f)
    assertEquals(1, stops)
    settle()
    assertEquals(way, handle.translationX)
    fingers.slide(40f, 40f + way)
    slide.performClick()
    assertEquals(1, stops)
  }

  @Test
  fun `a quick swipe may be shorter, but not tiny`() {
    fingers = Fingers(stepMillis = 8) { slide.dispatchTouchEvent(it) }
    fingers.slide(40f, 40f + way * 0.1f, steps = 2)
    assertAtStart()
    assertEquals(0, stops)
    fingers.slide(40f, 40f + way * 0.4f, steps = 4)
    assertEquals(1, stops)
  }

  @Test
  fun `a quick swipe back does not stop`() {
    fingers.down(Finger(0, 40f))
    repeat(8) { fingers.move(Finger(0, 200f)) }
    fingers.move(Finger(0, 170f))
    fingers.move(Finger(0, 140f))
    fingers.up(Finger(0, 110f))
    assertAtStart()
    assertEquals(0, stops)
  }

  @Test
  fun `a tap only shows how it works`() {
    fingers.down(Finger(0, 300f))
    fingers.up(Finger(0, 300f))
    var farthest = 0f
    repeat(40) {
      pass(FRAME)
      farthest = maxOf(farthest, handle.translationX)
    }
    assertEquals(SlideToStop.HINT.toFloat(), farthest, 2f)
    assertAtStart()
    assertEquals(0, stops)
  }

  @Test
  fun `a gesture that the system takes away never stops`() {
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 40f + way))
    fingers.cancel(Finger(0, 40f + way))
    assertAtStart()

    // The palm of a hand, as Android 13 and newer reports it.
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 40f + way))
    fingers.up(Finger(0, 40f + way), flags = MotionEvent.FLAG_CANCELED)
    assertAtStart()
    assertEquals(0, stops)
  }

  @Test
  fun `only the first finger counts`() {
    val still = Finger(0, 40f)
    fingers.down(still)
    fingers.down(still, Finger(1, 60f), lifted = 1)
    fingers.move(still, Finger(1, 380f))
    assertEquals(0f, handle.translationX)
    fingers.up(still, Finger(1, 380f), lifted = 1)
    assertEquals(0, stops)

    // The finger that slides goes up while another one stays.
    fingers.down(still, Finger(2, 60f), lifted = 1)
    fingers.move(Finger(0, 140f), Finger(2, 60f))
    assertEquals(100f, handle.translationX)
    fingers.up(Finger(0, 140f), Finger(2, 60f), lifted = 0)
    fingers.move(Finger(2, 380f))
    fingers.up(Finger(2, 380f))
    assertAtStart()
    assertEquals(0, stops)

    fingers.slide(40f, 40f + way)
    assertEquals(1, stops)
  }

  @Test
  fun `a view that is taken away during a slide does not stop`() {
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 40f + way))
    activity.setContentView(FrameLayout(activity))
    fingers.up(Finger(0, 40f + way))
    settle()
    assertEquals(0, stops)
  }

  @Test
  fun `a screen reader and a keyboard stop with their click`() {
    val info = slide.createAccessibilityNodeInfo()
    assertEquals(Button::class.java.name, info.className)
    assertEquals("Slide to stop", info.contentDescription)
    assertTrue(info.isClickable)
    assertEquals(0, info.childCount)
    assertTrue(slide.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    assertEquals(1, stops)

    slide.reset()
    assertAtStart()
    assertTrue(slide.requestFocusFromTouch())
    slide.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
    slide.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    settle()
    assertEquals(2, stops)
  }

  @Test
  fun `it slides to the left where text is read from right to left`() {
    show(View.LAYOUT_DIRECTION_RTL)
    val start = slide.width - 40f
    assertTrue(handle.left > slide.width / 2)
    fingers.slide(start, start + way)
    assertAtStart()
    assertEquals(0, stops)
    fingers.down(Finger(0, start))
    fingers.move(Finger(0, start - 90f))
    assertEquals(-90f, handle.translationX)
    fingers.move(Finger(0, start - way))
    fingers.up(Finger(0, start - way))
    assertEquals(1, stops)
    settle()
    assertEquals(-way, handle.translationX)
  }

  @Test
  fun `it works again when the alarm could not be stopped`() {
    fingers.slide(40f, 40f + way)
    slide.reset()
    assertAtStart()
    fingers.slide(40f, 40f + way)
    assertEquals(2, stops)
  }

  @Test
  fun `without animations nothing moves on its own`() {
    setAnimations(false)
    fingers.down(Finger(0, 40f))
    fingers.up(Finger(0, 40f))
    assertEquals(0f, handle.translationX)
    fingers.down(Finger(0, 40f))
    fingers.move(Finger(0, 130f))
    assertEquals(90f, handle.translationX)
    repeat(8) { fingers.move(Finger(0, 130f)) }
    fingers.up(Finger(0, 130f))
    assertEquals(0f, handle.translationX)
    assertEquals(0, stops)
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun `a long text makes the track higher and a long word gets smaller`() {
    val text = label as TextView
    val normal = text.textSize
    assertEquals(88, slide.height)

    text.text = "Slide this handle all the way over to the other side of the screen to stop"
    repeat(5) { pass(FRAME) }
    assertEquals(normal, text.textSize)
    assertEquals(3, text.lineCount)
    assertTrue(slide.height > 88)
    assertEquals((slide.height - handle.height) / 2, handle.top)

    text.text = "Benachrichtigungsweckerausschalten"
    repeat(5) { pass(FRAME) }
    assertTrue(text.textSize < normal)
    assertEquals(1, text.lineCount)
    assertEquals(88, slide.height)
  }

  private companion object {
    const val FRAME = 16L
  }
}
