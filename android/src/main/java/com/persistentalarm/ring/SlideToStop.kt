package com.persistentalarm.ring

import android.animation.Keyframe
import android.animation.PropertyValuesHolder
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.persistentalarm.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A track with a round handle that has to be slid to the other side to stop the alarm. It goes to the
 * left where text is read from right to left.
 *
 * Only a finger has to slide. For a screen reader, a switch or a keyboard this is a button, and their
 * click stops the alarm.
 */
@SuppressLint("ViewConstructor") // Only created in code.
internal class SlideToStop(
  context: Context,
  text: String,
  track: Drawable,
  textColor: Int,
  handleColor: Int,
  iconColor: Int,
  private val onStop: () -> Unit,
) : FrameLayout(context) {
  private val density = resources.displayMetrics.density
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private val label =
    TextView(context).apply {
      this.text = text
      typeface = RingScreens.MEDIUM
      setTextColor(textColor)
      gravity = Gravity.CENTER
      maxLines = 3
      ellipsize = TextUtils.TruncateAt.END
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
  private val handle =
    ImageView(context).apply {
      background =
        GradientDrawable().apply {
          shape = GradientDrawable.OVAL
          setColor(handleColor)
        }
      setImageResource(R.drawable.persistent_alarm_slide)
      imageTintList = ColorStateList.valueOf(iconColor)
      scaleType = ImageView.ScaleType.CENTER
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

  /** How far the handle is from its start, in the direction in which it slides. */
  private var offset = 0f

  private val way: Float
    get() = max(0, width - handle.width - 2 * dp(MARGIN)).toFloat()

  private val progress: Float
    get() = if (way > 0f) offset / way else 0f

  private val direction: Int
    get() = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1

  private var animator: ValueAnimator? = null
  private var velocity: VelocityTracker? = null

  /** The finger that slides, or [NO_POINTER]. */
  private var pointer = NO_POINTER
  private var downX = 0f
  private var downY = 0f
  private var downOffset = 0f
  private var moved = false
  private var stopped = false

  init {
    background = track
    minimumHeight = dp(HANDLE + 2 * MARGIN)
    isClickable = true
    isFocusable = true
    contentDescription = text
    addView(
      label,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
        .apply {
          marginStart = dp(HANDLE + 2 * MARGIN)
          marginEnd = dp(24)
          topMargin = dp(12)
          bottomMargin = dp(12)
        },
    )
    addView(
      handle,
      LayoutParams(dp(HANDLE), dp(HANDLE), Gravity.START or Gravity.CENTER_VERTICAL).apply {
        marginStart = dp(MARGIN)
      },
    )
  }

  private fun moveTo(value: Float) {
    offset = value.coerceIn(0f, way)
    handle.translationX = offset * direction
    label.alpha = 1f - min(1f, progress / THRESHOLD)
  }

  /** Makes the control work again, because the alarm could not be stopped. */
  fun reset() {
    stopped = false
    if (pointer == NO_POINTER) animateTo(0f, RETURN_MILLIS)
  }

  /** The click of a screen reader, a switch or a keyboard. A finger never gets here. */
  override fun performClick(): Boolean {
    super.performClick()
    finish()
    return true
  }

  override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

  @SuppressLint("ClickableViewAccessibility") // A tap must not stop, see performClick.
  override fun onTouchEvent(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> grab(event)
      MotionEvent.ACTION_MOVE -> follow(event)
      MotionEvent.ACTION_UP,
      MotionEvent.ACTION_POINTER_UP ->
        if (event.getPointerId(event.actionIndex) == pointer) {
          // The system takes back a touch that turned out to be the palm.
          val canceled = event.flags and MotionEvent.FLAG_CANCELED != 0
          follow(event)
          if (canceled) letGo() else release()
        }
      MotionEvent.ACTION_CANCEL -> letGo()
    }
    return true
  }

  private fun grab(event: MotionEvent) {
    forgetFinger()
    if (stopped) return
    animator?.cancel()
    pointer = event.getPointerId(0)
    downX = event.x
    downY = event.y
    downOffset = offset
    moved = false
    velocity = VelocityTracker.obtain().apply { addMovement(event) }
  }

  private fun follow(event: MotionEvent) {
    val index = if (pointer == NO_POINTER) -1 else event.findPointerIndex(pointer)
    if (index < 0) return
    velocity?.addMovement(event)
    val x = event.getX(index) - downX
    if (abs(x) > touchSlop || abs(event.getY(index) - downY) > touchSlop) moved = true
    moveTo(downOffset + x * direction)
  }

  private fun release() {
    val speed =
      velocity?.run {
        computeCurrentVelocity(1000)
        getXVelocity(pointer) * direction / density
      } ?: 0f
    val slid = moved
    forgetFinger()
    when {
      !slid -> hint()
      progress >= THRESHOLD || (speed >= FLING_SPEED && progress >= FLING_THRESHOLD) -> finish()
      else -> animateTo(0f, RETURN_MILLIS)
    }
  }

  /** The gesture ended without a decision of the user. */
  private fun letGo() {
    if (pointer == NO_POINTER) return
    forgetFinger()
    animateTo(0f, RETURN_MILLIS)
  }

  private fun forgetFinger() {
    pointer = NO_POINTER
    velocity?.recycle()
    velocity = null
  }

  private fun finish() {
    if (stopped) return
    stopped = true
    forgetFinger()
    animateTo(way, FINISH_MILLIS)
    onStop()
  }

  /** Shows how it works: a little to the side and back. */
  private fun hint() {
    val there = Keyframe.ofFloat(HINT_TURN, dp(HINT).toFloat())
    there.interpolator = DecelerateInterpolator()
    val back = Keyframe.ofFloat(1f, 0f)
    back.interpolator = AccelerateDecelerateInterpolator()
    animate(HINT_MILLIS, LinearInterpolator(), 0f, Keyframe.ofFloat(0f, offset), there, back)
  }

  private fun animateTo(target: Float, millis: Long) =
    animate(millis, Motion.SETTLE, target, Keyframe.ofFloat(0f, offset), Keyframe.ofFloat(1f, target))

  private fun animate(
    millis: Long,
    curve: TimeInterpolator,
    target: Float,
    vararg frames: Keyframe,
  ) {
    animator?.cancel()
    if (!Motion.allowed || !isAttachedToWindow) {
      moveTo(target)
      return
    }
    animator =
      ValueAnimator.ofPropertyValuesHolder(PropertyValuesHolder.ofKeyframe("offset", *frames))
        .apply {
          duration = millis
          interpolator = curve
          addUpdateListener { moveTo(it.animatedValue as Float) }
          start()
        }
  }

  /** Makes the text smaller when its longest word does not fit into one line. */
  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val margins = label.layoutParams as LayoutParams
    val room = MeasureSpec.getSize(widthMeasureSpec) - margins.marginStart - margins.marginEnd
    val full =
      TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE, resources.displayMetrics)
    val paint = TextPaint(label.paint).apply { textSize = full }
    val widest = label.text.split(' ', '\n').maxOf { ceil(paint.measureText(it)) }
    val size = if (room > 0 && widest > room) full * room / widest else full
    if (label.textSize != size) label.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    super.onLayout(changed, left, top, right, bottom)
    if (!changed) return
    // The way may be shorter or longer now.
    moveTo(if (stopped && animator?.isRunning != true) way else offset)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      // The handle starts close to the edge, where the system expects the gesture to go back.
      systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }
  }

  override fun onDetachedFromWindow() {
    forgetFinger()
    animator?.cancel()
    super.onDetachedFromWindow()
  }

  private fun dp(value: Int): Int = Math.round(value * density)

  internal companion object {
    private const val TEXT_SIZE = 20f
    const val HANDLE = 76
    const val MARGIN = 6

    /** Part of the way after which letting go stops the alarm. */
    const val THRESHOLD = 0.6f

    /** A quick swipe may be shorter, but it still has to be one. In dp per second. */
    private const val FLING_SPEED = 800f
    private const val FLING_THRESHOLD = 0.2f

    const val HINT = 28
    private const val HINT_MILLIS = 480L
    private const val HINT_TURN = 0.4f
    const val RETURN_MILLIS = 240L
    private const val FINISH_MILLIS = 160L
    private const val NO_POINTER = -1
  }
}
