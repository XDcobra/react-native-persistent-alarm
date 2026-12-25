package com.persistentalarm.ring

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView

/**
 * Lets two thin rings spread behind its content, around the view given to [follow].
 *
 * The rings lie behind everything and take no room, so they neither cover the time nor move it. Only
 * scale, opacity and position change. They run while the layout is visible and until [stop].
 */
@SuppressLint("ViewConstructor") // Only created in code.
internal class PulseLayout(context: Context, color: Int, size: Int, stroke: Int) :
  FrameLayout(context) {
  private val rings =
    List(2) {
      View(context).apply {
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(stroke, color)
          }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Spares a buffer of its own for every frame in which the ring is translucent.
        forceHasOverlappingRendering(false)
        alpha = 0f
      }
    }
  private var animators = emptyList<ObjectAnimator>()
  private var center: View? = null
  private val bounds = Rect()
  private var over = false

  init {
    rings.forEach { addView(it, LayoutParams(size, size)) }
  }

  /** Keeps the rings around [view], which lies somewhere in [scroll]. */
  fun follow(view: View, scroll: ScrollView) {
    center = view
    scroll.setOnScrollChangeListener { _, _, _, _, _ -> place() }
  }

  /** Ends the rings for good. */
  fun stop() {
    over = true
    cancel()
    rings.forEach { it.visibility = INVISIBLE }
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    super.onLayout(changed, left, top, right, bottom)
    place()
  }

  private fun place() {
    val view = center ?: return
    bounds.set(0, 0, view.width, view.height)
    offsetDescendantRectToMyCoords(view, bounds)
    rings.forEach {
      it.translationX = bounds.exactCenterX() - it.width / 2f - it.left
      it.translationY = bounds.exactCenterY() - it.height / 2f - it.top
    }
  }

  override fun onVisibilityAggregated(isVisible: Boolean) {
    super.onVisibilityAggregated(isVisible)
    if (isVisible) start() else cancel()
  }

  override fun onDetachedFromWindow() {
    cancel()
    super.onDetachedFromWindow()
  }

  private fun start() {
    if (over || animators.isNotEmpty()) return
    if (!Motion.allowed) {
      rings.forEachIndexed { index, ring ->
        ring.scaleX = STILL_SCALES[index]
        ring.scaleY = STILL_SCALES[index]
        ring.alpha = STILL_ALPHAS[index]
      }
      return
    }
    animators = rings.mapIndexed { index, ring ->
      ring.alpha = 0f
      ObjectAnimator.ofPropertyValuesHolder(
          ring,
          PropertyValuesHolder.ofFloat(SCALE_X, FROM_SCALE, TO_SCALE),
          PropertyValuesHolder.ofFloat(SCALE_Y, FROM_SCALE, TO_SCALE),
          PropertyValuesHolder.ofFloat(ALPHA, FROM_ALPHA, 0f),
        )
        .apply {
          duration = PERIOD_MILLIS
          startDelay = index * PERIOD_MILLIS / rings.size
          repeatCount = ValueAnimator.INFINITE
          interpolator = EASE_OUT
          start()
        }
    }
  }

  private fun cancel() {
    animators.forEach { it.cancel() }
    animators = emptyList()
  }

  private companion object {
    const val PERIOD_MILLIS = 2000L
    const val FROM_SCALE = 0.92f
    const val TO_SCALE = 1.55f
    const val FROM_ALPHA = 0.75f
    val EASE_OUT = PathInterpolator(0f, 0f, 0.58f, 1f)

    // Without animations: two still rings, the outer one weaker.
    val STILL_SCALES = listOf(1f, 1.27f)
    val STILL_ALPHAS = listOf(0.4f, 0.2f)
  }
}
