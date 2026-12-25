package com.persistentalarm.ring

import android.animation.ValueAnimator
import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** One finger on the glass. Several of them can touch at the same time. */
internal data class Finger(val id: Int, val x: Float, val y: Float = 40f)

/** Sends touches to [send] the way Android does, [stepMillis] apart. */
internal class Fingers(
  private val stepMillis: Long = 50,
  private val send: (MotionEvent) -> Unit,
) {
  private var downAt = 0L

  fun down(vararg fingers: Finger, lifted: Int = 0, flags: Int = 0) =
    touch(MotionEvent.ACTION_DOWN, fingers, lifted, flags)

  fun move(vararg fingers: Finger) = touch(MotionEvent.ACTION_MOVE, fingers)

  fun up(vararg fingers: Finger, lifted: Int = 0, flags: Int = 0) =
    touch(MotionEvent.ACTION_UP, fingers, lifted, flags)

  fun cancel(vararg fingers: Finger) = touch(MotionEvent.ACTION_CANCEL, fingers)

  /** Slides from [from] to [to] and lets go there. */
  fun slide(from: Float, to: Float, steps: Int = 6) {
    down(Finger(0, from))
    for (step in 1..steps) move(Finger(0, from + (to - from) * step / steps))
    up(Finger(0, to))
  }

  private fun touch(kind: Int, fingers: Array<out Finger>, changed: Int = 0, flags: Int = 0) {
    SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + stepMillis)
    val now = SystemClock.uptimeMillis()
    if (kind == MotionEvent.ACTION_DOWN && fingers.size == 1) downAt = now
    val single = kind == MotionEvent.ACTION_DOWN || kind == MotionEvent.ACTION_UP
    val action =
      when {
        fingers.size == 1 || !single -> kind
        kind == MotionEvent.ACTION_DOWN ->
          MotionEvent.ACTION_POINTER_DOWN or (changed shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        else -> MotionEvent.ACTION_POINTER_UP or (changed shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
      }
    val properties =
      Array(fingers.size) { index ->
        MotionEvent.PointerProperties().apply {
          id = fingers[index].id
          toolType = MotionEvent.TOOL_TYPE_FINGER
        }
      }
    val coordinates =
      Array(fingers.size) { index ->
        MotionEvent.PointerCoords().apply {
          x = fingers[index].x
          y = fingers[index].y
          pressure = 1f
          size = 1f
        }
      }
    val event =
      MotionEvent.obtain(
        downAt, now, action, fingers.size, properties, coordinates, 0, 0, 1f, 1f, 0, 0, 0, flags,
      )
    send(event)
    event.recycle()
  }
}

/** All views of the type [T] below this one, in their order on the screen. */
internal inline fun <reified T : View> View.all(): List<T> = tree().filterIsInstance<T>()

internal fun View.tree(): List<View> =
  listOf(this) + ((this as? ViewGroup)?.let { group ->
    (0 until group.childCount).flatMap { group.getChildAt(it).tree() }
  } ?: emptyList())

/** What the user can switch off in the settings of the phone. Android has no public call for it. */
internal fun setAnimations(on: Boolean) {
  ReflectionHelpers.callStaticMethod<Any?>(
    ValueAnimator::class.java,
    "setDurationScale",
    ClassParameter.from(Float::class.javaPrimitiveType, if (on) 1f else 0f),
  )
}

/** Tells the window whether it can be seen. In these tests it otherwise believes that it is hidden. */
internal fun Activity.setWindowVisible(visible: Boolean) {
  val root = checkNotNull(ReflectionHelpers.callInstanceMethod<Any?>(window.decorView, "getViewRootImpl"))
  ReflectionHelpers.callInstanceMethod<Any?>(
    root,
    "handleAppVisibility",
    ClassParameter.from(Boolean::class.javaPrimitiveType, visible),
  )
}
