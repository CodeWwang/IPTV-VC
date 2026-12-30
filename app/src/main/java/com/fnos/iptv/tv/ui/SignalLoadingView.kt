package com.fnos.iptv.tv.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/** Delayed, non-interactive indicator for feed loading and player buffering. */
class SignalLoadingView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private val art = SignalArt()
    private var requested = false
    private var phase = 0f
    private var reveal = 1f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { animation ->
            phase = animation.animatedFraction
            reveal = (animation.currentPlayTime / 135f).coerceIn(0f, 1f)
            if (alpha != reveal) alpha = reveal
            invalidate()
        }
    }

    private val show = Runnable {
        if (requested && isAttachedToWindow) {
            visibility = VISIBLE
            updateMotion()
        }
    }

    fun setLoading(loading: Boolean) {
        if (requested == loading) return
        requested = loading
        removeCallbacks(show)
        if (!loading) {
            visibility = INVISIBLE
            clock.cancel()
        } else if (isAttachedToWindow) {
            postDelayed(show, 160L)
        }
    }

    private fun updateMotion() {
        if (!requested || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE || !hasWindowFocus()) {
            clock.cancel()
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
            clock.cancel()
            phase = 0f
            reveal = 1f
            alpha = 1f
            invalidate()
        } else if (!clock.isStarted) {
            clock.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (requested) postDelayed(show, 160L)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (isAttachedToWindow) updateMotion()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) updateMotion()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateMotion()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(show)
        clock.cancel()
        visibility = INVISIBLE
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = minOf(width, height) / 112f * (.90f + .10f * reveal)
        canvas.save()
        canvas.translate(width * .5f, height * .5f)
        canvas.scale(scale, scale)
        art.draw(canvas, phase)
        canvas.restore()
    }
}
