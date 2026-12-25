package com.persistentalarm.ring

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.persistentalarm.AlarmRuntime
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
  private var shown: Shown? = null
  private var ringing: RingScreens.Ringing? = null

  /** Keeps the view until the app is open, because only a visible view can ask to unlock. */
  private var openingApp = false
  private var started = false

  private val handler = Handler(Looper.getMainLooper())
  private val noAnswer = Runnable { leaveQuestion() }

  private data class Shown(val content: AlertContent, val locked: Boolean, val asks: Boolean)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    runtime = AlarmRuntime.get(this)
    showOverLockScreen()
    handleBackGesture()
    RingSession.addListener(listener)
    if (RingSession.current == null && RingSession.question == null) {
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

  override fun onStart() {
    super.onStart()
    started = true
  }

  override fun onResume() {
    super.onResume()
    // The phone may have been unlocked in the meantime, which can reveal more.
    if (RingSession.current != null || RingSession.question != null) render()
  }

  /** The screen went off or something else is in front, so nobody is going to answer. */
  override fun onStop() {
    super.onStop()
    started = false
    if (!isChangingConfigurations && !isFinishing && !openingApp) leaveQuestion()
  }

  override fun onDestroy() {
    handler.removeCallbacks(noAnswer)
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

  /** Going back must neither stop the alarm nor hide its controls. It only leaves the question. */
  private fun handleBackGesture() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        OnBackInvokedCallback { leaveQuestion() },
      )
    }
  }

  @SuppressLint("MissingSuperCall", "GestureBackNavigation") // See handleBackGesture.
  @Deprecated("Only called before Android 13")
  override fun onBackPressed() = leaveQuestion()

  private fun render() {
    if (isFinishing || isDestroyed) return
    val rings = RingSession.current?.content
    val content = rings ?: RingSession.question
    if (rings == null) endMotion()
    if (content == null) {
      shown = null
      if (!openingApp) finishAndRemoveTask()
      return
    }
    val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true
    val reveal = if (locked) content.lockScreen else LockScreen.FULL
    if (rings == null && !(started && RingScreens.asksAfterStop(content, reveal))) {
      // Nobody can see it anymore, or the phone was locked and must not show the actions now.
      leaveQuestion()
      return
    }
    val next = Shown(content, locked, asks = rings == null)
    val before = shown
    if (before == next) return
    shown = next

    applyWindowColors(content.theme ?: RingScreens.DEFAULT_THEME)
    val screens = RingScreens(this, content, reveal, reactions(content, reveal))
    if (rings != null) {
      handler.removeCallbacks(noAnswer)
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      title = screens.ringingTitle
      setContentView(screens.ringing().also { ringing = it }.view)
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      waitForAnswer()
      title = screens.questionTitle
      // After a rotation the question is not new.
      setContentView(screens.question(moves = before?.asks == false))
    }
  }

  /** The rings belong to the sound. The view can stay a little longer, for example to unlock. */
  private fun endMotion() {
    ringing?.view?.stop()
    ringing = null
  }

  // The question after the alarm was stopped

  override fun onUserInteraction() {
    super.onUserInteraction()
    if (shown?.asks == true) waitForAnswer()
  }

  /** Starts the time in which the question stays open without a touch. */
  private fun waitForAnswer() {
    handler.removeCallbacks(noAnswer)
    var millis = ANSWER_MILLIS
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      // The user can ask for more time in the accessibility settings of the phone.
      val flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
      getSystemService(AccessibilityManager::class.java)?.let {
        millis = it.getRecommendedTimeoutMillis(millis, flags)
      }
    }
    handler.postDelayed(noAnswer, millis.toLong())
  }

  /** Closes the question and records nothing. Does nothing while it rings. */
  private fun leaveQuestion() {
    val question = RingSession.question ?: return
    RingSession.closeQuestion(question.id, question.occurrence)
  }

  // Reactions

  private fun reactions(content: AlertContent, reveal: LockScreen) =
    object : RingReactions {
      override fun act(action: Action) = this@RingActivity.act(content, action)

      override fun snooze(minutes: Int) = this@RingActivity.snooze(content, minutes)

      override fun stop() =
        this@RingActivity.stop(content, RingScreens.asksAfterStop(content, reveal))

      override fun leave() = leaveQuestion()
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
        // Not after an error, so nobody believes that the answer was stored.
        RingSession.closeQuestion(content.id, content.occurrence)
      } finally {
        if (action.opensApp) runOnUiThread { openApp() }
      }
    }
  }

  private fun snooze(content: AlertContent, minutes: Int) = react { runtime ->
    runtime.engine.snooze(content.id, minutes, EventSource.FULL_SCREEN)
  }

  private fun stop(content: AlertContent, asks: Boolean) = react { runtime ->
    val stop = { runtime.engine.stop(EventSource.FULL_SCREEN, content.id, content.occurrence) }
    try {
      if (asks) RingSession.stopAndAsk(content, stop) else stop()
    } finally {
      // Only there if it still rings, because nothing could be stored.
      runOnUiThread { ringing?.slide?.reset() }
    }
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

  private companion object {
    /** How long the question waits for a touch. */
    const val ANSWER_MILLIS = 60_000
  }
}
