package com.persistentalarm.ring

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextClock
import android.widget.TextView
import com.persistentalarm.R
import com.persistentalarm.core.Action
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.Theme
import com.persistentalarm.engine.AlertContent
import kotlin.math.min

/** What the user can do on the full screen view. */
internal interface RingReactions {
  fun act(action: Action)

  fun snooze(minutes: Int)

  fun stop()

  /** Leaves the question without an answer. */
  fun leave()
}

/**
 * Builds what [RingActivity] shows: the ringing item, and the question after it was stopped.
 *
 * [reveal] is what may be seen at the moment. A phone that is not locked shows everything.
 */
internal class RingScreens(
  private val context: Context,
  private val content: AlertContent,
  private val reveal: LockScreen,
  private val reactions: RingReactions,
) {
  private val colors = content.theme ?: DEFAULT_THEME
  private val resources = context.resources

  class Ringing(val view: PulseLayout, val slide: SlideToStop?)

  val ringingTitle: String
    get() =
      if (reveal == LockScreen.HIDDEN) {
        context.getString(R.string.persistent_alarm_ringing)
      } else {
        content.title
      }

  /** The body names what the alarm is about, so it is what the actions answer. */
  val questionTitle: String
    get() = content.body?.takeIf { reveal == LockScreen.FULL } ?: content.title

  fun ringing(): Ringing {
    val asksLater = asksAfterStop(content, reveal)
    val slides = content.ringScreen.slideToStop
    val column = column()

    column.addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))
    val time =
      TextClock(context).apply {
        setTextColor(colors.text)
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(40, 96, 2, TypedValue.COMPLEX_UNIT_DIP)
      }
    column.addView(time, LinearLayout.LayoutParams(MATCH_PARENT, dp(120)))
    column.addView(heading(ringingTitle, 28f), row(top = 16))
    if (content.body != null && reveal == LockScreen.FULL && !asksLater) {
      column.addView(text(content.body, 18f, colors.text), row(top = 8))
    }
    column.addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))

    val actions = if (reveal == LockScreen.HIDDEN || asksLater) emptyList() else content.actions
    // Only one button stands out, and with a slide to stop that is snooze.
    val snoozeLeads = slides && content.snoozeMinutes != null
    actions.forEachIndexed { index, action ->
      val button =
        if (action.completes && !snoozeLeads) {
          button(action.title, colors.accent, readableOn(colors.accent), null)
        } else {
          button(action.title, colors.background, colors.text, colors.text)
        }
      button.setOnClickListener { reactions.act(action) }
      column.addView(button, row(top = if (index == 0) 32 else 12))
    }

    // A wide gap and a line keep "stop the sound" apart from "this is done".
    if (actions.isNotEmpty()) {
      val line = View(context).apply { setBackgroundColor(withAlpha(colors.text, 0x40)) }
      column.addView(line, row(top = 32, height = dp(1).coerceAtLeast(1)))
    }
    val slide = if (slides) slideToStop() else null
    val stop = slide ?: stopButton()
    if (content.buttonTexts.stop == null) {
      stop.contentDescription = context.getString(R.string.persistent_alarm_stop_description)
    }

    val window = resources.configuration
    val flat = window.screenHeightDp < LOW_WINDOW && window.screenWidthDp >= WIDE_WINDOW
    val snooze = content.snoozeMinutes?.let { snoozeButton(it, leads = snoozeLeads) }
    val scroll = scroll(column)
    // Stop is always in reach, no matter how small the screen or how large the text is.
    val page = page()
    page.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    if (snooze != null && snoozeLeads && flat) {
      // One below the other, snooze would be out of sight and only stop would be left.
      page.addView(sideBySide(snooze, stop), row(top = 16))
    } else {
      if (snooze != null) column.addView(snooze, row(top = 32))
      page.addView(stop, row(top = if (snooze == null) 32 else if (slides) 16 else 12))
    }
    val shortSide = min(window.screenWidthDp, window.screenHeightDp)
    val view = PulseLayout(context, colors.accent, dp(min(250, shortSide * 64 / 100)), dp(2))
    view.setBackgroundColor(colors.background)
    view.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    view.follow(time, scroll)
    return Ringing(view, slide)
  }

  /** Asks what became of an item that no longer rings. With [moves] the parts come in from below. */
  fun question(moves: Boolean): View {
    val parts = mutableListOf<View>()
    val column = column()
    column.addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))

    val off =
      text(context.getString(R.string.persistent_alarm_stopped), 18f, withAlpha(colors.text, 0xCC))
        .apply {
          setCompoundDrawablesRelativeWithIntrinsicBounds(
            R.drawable.persistent_alarm_check,
            0,
            0,
            0,
          )
          compoundDrawablePadding = dp(8)
          compoundDrawableTintList = ColorStateList.valueOf(withAlpha(colors.text, 0xCC))
        }
    column.addView(off, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    parts += off

    val title = questionTitle
    val size = if (title.length <= 60) 34f else if (title.length <= 160) 26f else 20f
    val heading = heading(title, size)
    column.addView(heading, row(top = 24))
    parts += heading
    column.addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))

    val shownAt = SystemClock.uptimeMillis()
    // Somebody who taps several times to end the noise must not answer by accident.
    fun answer(react: () -> Unit) =
      View.OnClickListener { if (SystemClock.uptimeMillis() - shownAt >= DEAF_MILLIS) react() }
    content.actions.forEachIndexed { index, action ->
      val fill = if (action.completes) colors.accent else quietFill
      val textColor = if (action.completes) readableOn(colors.accent) else colors.text
      val button = button(action.title, fill, textColor, null, large = true, radius = ROUND)
      button.setOnClickListener(answer { reactions.act(action) })
      column.addView(button, row(top = if (index == 0) 32 else 16))
      parts += button
    }
    val later =
      button(
        content.buttonTexts.later ?: context.getString(R.string.persistent_alarm_later),
        Color.TRANSPARENT,
        colors.text,
        null,
      )
    later.setOnClickListener(answer { reactions.leave() })
    column.addView(later, row(top = 16))
    parts += later

    val page = page()
    page.setBackgroundColor(colors.background)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      // Tells a screen reader that the alarm is off and that this is something new.
      page.accessibilityPaneTitle = off.text
    }
    page.addView(scroll(column), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    if (moves) Motion.rise(parts, dp(16).toFloat())
    return page
  }

  private fun snoozeButton(minutes: Int, leads: Boolean): Button {
    val label =
      content.buttonTexts.snooze
        ?: resources.getQuantityString(R.plurals.persistent_alarm_snooze_minutes, minutes, minutes)
    val button =
      if (leads) {
        button(label, colors.accent, readableOn(colors.accent), null, large = true, radius = ROUND)
      } else {
        button(label, colors.background, colors.text, colors.text)
      }
    button.setOnClickListener { reactions.snooze(minutes) }
    return button
  }

  private fun stopButton() =
    button(
        content.buttonTexts.stop ?: context.getString(R.string.persistent_alarm_stop),
        quietFill,
        colors.text,
        null,
        large = true,
      )
      .apply { setOnClickListener { reactions.stop() } }

  private fun slideToStop() =
    SlideToStop(
      context,
      text =
        content.buttonTexts.stop ?: context.getString(R.string.persistent_alarm_slide_to_stop),
      track = surface(quietFill, colors.text, null, dp(ROUND)),
      textColor = colors.text,
      handleColor = colors.text,
      iconColor = colors.background,
      onStop = reactions::stop,
    )

  // Parts

  private fun column() =
    LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
    }

  private fun sideBySide(first: View, second: View) =
    LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      isBaselineAligned = false
      addView(first, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
      addView(
        second,
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(16) },
      )
    }

  private fun scroll(column: View) =
    ScrollView(context).apply {
      isFillViewport = true
      isVerticalFadingEdgeEnabled = true
      addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

  /** Keeps its content clear of the edges, the system bars and the camera. */
  private fun page() =
    LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setOnApplyWindowInsetsListener { view, insets ->
        val side = dp(24)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          val bars =
            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
          view.setPadding(side + bars.left, side + bars.top, side + bars.right, side + bars.bottom)
        } else {
          @Suppress("DEPRECATION")
          view.setPadding(
            side + insets.systemWindowInsetLeft,
            side + insets.systemWindowInsetTop,
            side + insets.systemWindowInsetRight,
            side + insets.systemWindowInsetBottom,
          )
        }
        insets
      }
    }

  private fun heading(value: String, size: Float) =
    text(value, size, colors.text).apply {
      typeface = MEDIUM
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }

  private fun text(value: String, size: Float, color: Int) =
    TextView(context).apply {
      text = value
      textSize = size
      setTextColor(color)
      gravity = Gravity.CENTER
    }

  private fun button(
    label: String,
    fill: Int,
    textColor: Int,
    border: Int?,
    large: Boolean = false,
    radius: Int = if (large) 28 else 20,
  ) =
    Button(context, null, 0).apply {
      text = label
      textSize = if (large) 24f else 20f
      isAllCaps = false
      gravity = Gravity.CENTER
      setTextColor(textColor)
      typeface = MEDIUM
      minimumHeight = dp(if (large) 88 else 64)
      setPadding(dp(24), dp(12), dp(24), dp(12))
      stateListAnimator = null
      background = surface(fill, textColor, border, dp(radius))
      isClickable = true
      isFocusable = true
    }

  private fun surface(fill: Int, touch: Int, border: Int?, radius: Int): Drawable {
    val shape =
      GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(fill)
        if (border != null) setStroke(dp(2), withAlpha(border, 0x80))
      }
    val mask =
      GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(Color.WHITE)
      }
    return RippleDrawable(ColorStateList.valueOf(withAlpha(touch, 0x33)), shape, mask)
  }

  /** Looks like a weak tint of the text color, but hides the rings behind it. */
  private val quietFill: Int
    get() = blend(colors.text, colors.background, 0x2E)

  private fun row(top: Int, height: Int = WRAP_CONTENT) =
    LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = dp(top) }

  private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)

  companion object {
    /** How long the buttons of the question do nothing after it appeared. */
    const val DEAF_MILLIS = 400L

    /** Radius of everything that is as round as the track. */
    private const val ROUND = SlideToStop.HANDLE / 2 + SlideToStop.MARGIN

    /** A window this low and this wide has no room for two large buttons, but for two in a row. */
    private const val LOW_WINDOW = 480
    private const val WIDE_WINDOW = 520

    val DEFAULT_THEME =
      Theme(
        background = Color.rgb(0x11, 0x14, 0x1A),
        text = Color.rgb(0xF5, 0xF6, 0xF8),
        accent = Color.rgb(0x8F, 0xD3, 0xB6),
      )

    val MEDIUM: Typeface
      get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /** Whether the actions of [content] wait until it was stopped. */
    fun asksAfterStop(content: AlertContent, reveal: LockScreen) =
      content.ringScreen.actionsAfterStop &&
        content.actions.isNotEmpty() &&
        reveal != LockScreen.HIDDEN

    private fun withAlpha(color: Int, alpha: Int) = (color and 0xFFFFFF) or (alpha shl 24)

    private fun blend(over: Int, under: Int, alpha: Int): Int {
      fun mix(top: Int, bottom: Int) = (top * alpha + bottom * (0xFF - alpha)) / 0xFF
      return Color.rgb(
        mix(Color.red(over), Color.red(under)),
        mix(Color.green(over), Color.green(under)),
        mix(Color.blue(over), Color.blue(under)),
      )
    }

    /** Black or white, whichever has more contrast on [color]. */
    private fun readableOn(color: Int) =
      if (Color.luminance(color) > 0.179f) Color.BLACK else Color.WHITE
  }
}
