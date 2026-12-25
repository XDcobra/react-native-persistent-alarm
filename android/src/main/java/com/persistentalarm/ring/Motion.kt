package com.persistentalarm.ring

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator

/** The movements that the parts of the full screen view have in common. */
internal object Motion {
  /** Fast at first and then settling, for everything that answers the user. */
  val SETTLE: TimeInterpolator = PathInterpolator(0.16f, 1f, 0.3f, 1f)

  private const val RISE_MILLIS = 320L
  private const val RISE_STEP_MILLIS = 60L

  /** False when the user switched animations off, and while the phone saves power. */
  val allowed: Boolean
    get() = ValueAnimator.areAnimatorsEnabled()

  /** Lets [parts] come in from [distance] pixels below, one shortly after the other. */
  fun rise(parts: List<View>, distance: Float) {
    if (!allowed) return
    parts.forEachIndexed { index, part ->
      part.alpha = 0f
      part.translationY = distance
      part
        .animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(index * RISE_STEP_MILLIS)
        .setDuration(RISE_MILLIS)
        .setInterpolator(SETTLE)
    }
  }
}
