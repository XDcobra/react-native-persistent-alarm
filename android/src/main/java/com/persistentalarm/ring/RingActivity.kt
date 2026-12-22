package com.persistentalarm.ring

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextClock
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.R
import com.persistentalarm.core.Action
import com.persistentalarm.core.EventSource
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.Theme
import com.persistentalarm.engine.AlertContent
import com.persistentalarm.engine.Cause

/**
 * The full screen view of a ringing item. It also works over the lock screen and before the first
 * unlock after a reboot, so it uses neither React nor any other library.
 */
class RingActivity : Activity() {
  private lateinit var runtime: AlarmRuntime
  private val listener: () -> Unit = { runOnUiThread { render() } }
  private var shown: Pair<AlertContent, Boolean>? = null

  /** Keeps the view until the app is open, because only a visible view can ask to unlock. */
  private var openingApp = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    runtime = AlarmRuntime.get(this)
    showOverLockScreen()
    ignoreBackGesture()
    RingSession.addListener(listener)
    if (RingSession.current == null) {
      // The process is new. The ringing continues if it is not over yet.
      runtime.execute {
        try {
          runtime.engine.process(Cause.RESTART)
        } finally {
          runOnUiThread { render() }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    // The phone may have been unlocked in the meantime, which can reveal more.
    if (RingSession.current != null) render()
  }

  override fun onDestroy() {
    RingSession.removeListener(listener)
    super.onDestroy()
  }

  private fun showOverLockScreen() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
      )
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  }

  /** Going back must neither stop the alarm nor hide its controls. */
  private fun ignoreBackGesture() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        OnBackInvokedCallback {},
      )
    }
  }

  @SuppressLint("MissingSuperCall", "GestureBackNavigation") // See ignoreBackGesture.
  @Deprecated("Only called before Android 13")
  override fun onBackPressed() = Unit

  private fun render() {
    if (isFinishing || isDestroyed) return
    val content = RingSession.current?.content
    if (content == null) {
      if (!openingApp) finishAndRemoveTask()
      return
    }
    val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true
    if (shown == content to locked) return
    shown = content to locked

    val colors = content.theme ?: DEFAULT_THEME
    applyWindowColors(colors)
    setContentView(buildLayout(content, colors, if (locked) content.lockScreen else LockScreen.FULL))
  }

  private fun buildLayout(content: AlertContent, colors: Theme, reveal: LockScreen): View {
    val title =
      if (reveal == LockScreen.HIDDEN) getString(R.string.persistent_alarm_ringing) else content.title
    setTitle(title)
    val column =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
      }

    column.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
    column.addView(
      TextClock(this).apply {
        setTextColor(colors.text)
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(40, 96, 2, TypedValue.COMPLEX_UNIT_DIP)
      },
      LinearLayout.LayoutParams(MATCH_PARENT, dp(120)),
    )
    column.addView(
      text(title, 28f, colors.text, bold = true).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
      },
      row(top = 16),
    )
    if (content.body != null && reveal == LockScreen.FULL) {
      column.addView(text(content.body, 18f, colors.text, bold = false), row(top = 8))
    }
    column.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))

    val actions = if (reveal == LockScreen.HIDDEN) emptyList() else content.actions
    actions.forEachIndexed { index, action ->
      val button =
        if (action.completes) {
          button(action.title, colors.accent, readableOn(colors.accent), null)
        } else {
          button(action.title, Color.TRANSPARENT, colors.text, colors.text)
        }
      button.setOnClickListener { act(content, action) }
      column.addView(button, row(top = if (index == 0) 32 else 12))
    }

    // A wide gap and a line keep "stop the sound" apart from "this is done".
    if (actions.isNotEmpty()) {
      val line = View(this).apply { setBackgroundColor(withAlpha(colors.text, 0x40)) }
      column.addView(line, row(top = 32, height = dp(1).coerceAtLeast(1)))
    }
    content.snoozeMinutes?.let { minutes ->
      val label =
        content.buttonTexts.snooze
          ?: resources.getQuantityString(R.plurals.persistent_alarm_snooze_minutes, minutes, minutes)
      val button = button(label, Color.TRANSPARENT, colors.text, colors.text)
      button.setOnClickListener { snooze(content, minutes) }
      column.addView(button, row(top = 32))
    }
    val stop =
      button(
        content.buttonTexts.stop ?: getString(R.string.persistent_alarm_stop),
        withAlpha(colors.text, 0x2E),
        colors.text,
        null,
        large = true,
      )
    if (content.buttonTexts.stop == null) {
      stop.contentDescription = getString(R.string.persistent_alarm_stop_description)
    }
    stop.setOnClickListener { stop(content) }

    val scroll =
      ScrollView(this).apply {
        isFillViewport = true
        isVerticalFadingEdgeEnabled = true
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
      }
    // Stop is always in reach, no matter how small the screen or how large the text is.
    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(colors.background)
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(stop, row(top = if (content.snoozeMinutes != null) 12 else 32))
      }
    root.setOnApplyWindowInsetsListener { view, insets ->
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
    return root
  }

  private fun act(content: AlertContent, action: Action) {
    if (action.opensApp) openingApp = true
    react { runtime ->
      try {
        runtime.engine.act(
          content.id,
          content.occurrence,
          action.id,
          action.completes,
          EventSource.FULL_SCREEN,
        )
      } finally {
        if (action.opensApp) runOnUiThread { openApp() }
      }
    }
  }

  private fun snooze(content: AlertContent, minutes: Int) = react { runtime ->
    runtime.engine.snooze(content.id, minutes, EventSource.FULL_SCREEN)
  }

  private fun stop(content: AlertContent) = react { runtime ->
    runtime.engine.stop(EventSource.FULL_SCREEN, content.id, content.occurrence)
  }

  /** The view closes through [RingSession] once the reaction is stored. */
  private fun react(reaction: (AlarmRuntime) -> Unit) {
    val runtime = runtime
    runtime.execute { reaction(runtime) }
  }

  /** Opens the app, after unlocking if necessary. */
  private fun openApp() {
    val keyguard = getSystemService(KeyguardManager::class.java)
    if (isDestroyed || keyguard == null || !keyguard.isKeyguardLocked) {
      launchApp()
      return
    }
    keyguard.requestDismissKeyguard(
      this,
      object : KeyguardManager.KeyguardDismissCallback() {
        override fun onDismissSucceeded() = launchApp()

        // The app then waits behind the lock screen.
        override fun onDismissError() = launchApp()

        override fun onDismissCancelled() {
          openingApp = false
          render()
        }
      },
    )
  }

  private fun launchApp() {
    try {
      runtime.intents.launch()?.let { startActivity(it) }
    } catch (error: RuntimeException) {
      Log.w("PersistentAlarm", "Could not open the app", error)
    }
    openingApp = false
    render()
  }

  // Look

  private fun applyWindowColors(colors: Theme) {
    window.setBackgroundDrawable(GradientDrawable().apply { setColor(colors.background) })
    val lightBackground = Color.luminance(colors.background) > 0.5f
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      // Always the case from Android 15 on.
      @Suppress("DEPRECATION") window.setDecorFitsSystemWindows(false)
      val light =
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
          WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
      window.insetsController?.setSystemBarsAppearance(if (lightBackground) light else 0, light)
    } else {
      @Suppress("DEPRECATION")
      window.decorView.systemUiVisibility =
        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
          View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
          View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
          if (lightBackground) {
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
          } else {
            0
          }
    }
  }

  private fun text(value: String, size: Float, color: Int, bold: Boolean) =
    TextView(this).apply {
      text = value
      textSize = size
      setTextColor(color)
      gravity = Gravity.CENTER
      if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

  private fun button(label: String, fill: Int, textColor: Int, border: Int?, large: Boolean = false) =
    Button(this, null, 0).apply {
      text = label
      textSize = if (large) 24f else 20f
      isAllCaps = false
      gravity = Gravity.CENTER
      setTextColor(textColor)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      minimumHeight = dp(if (large) 88 else 64)
      setPadding(dp(24), dp(12), dp(24), dp(12))
      stateListAnimator = null
      val radius = dp(if (large) 28 else 20).toFloat()
      val shape =
        GradientDrawable().apply {
          cornerRadius = radius
          setColor(fill)
          if (border != null) setStroke(dp(2), withAlpha(border, 0x80))
        }
      val mask =
        GradientDrawable().apply {
          cornerRadius = radius
          setColor(Color.WHITE)
        }
      background = RippleDrawable(ColorStateList.valueOf(withAlpha(textColor, 0x33)), shape, mask)
      isClickable = true
      isFocusable = true
    }

  private fun row(top: Int, height: Int = WRAP_CONTENT) =
    LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = dp(top) }

  private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)

  private companion object {
    val DEFAULT_THEME =
      Theme(
        background = Color.rgb(0x11, 0x14, 0x1A),
        text = Color.rgb(0xF5, 0xF6, 0xF8),
        accent = Color.rgb(0x8F, 0xD3, 0xB6),
      )

    fun withAlpha(color: Int, alpha: Int) = (color and 0xFFFFFF) or (alpha shl 24)

    /** Black or white, whichever has more contrast on [color]. */
    fun readableOn(color: Int) =
      if (Color.luminance(color) > 0.179f) Color.BLACK else Color.WHITE
  }
}
