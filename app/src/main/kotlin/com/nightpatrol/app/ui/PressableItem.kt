package com.nightpatrol.app.ui

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Android counterpart of the HarmonyOS `PressableItem`, using the same numbers:
 *   scale 0.975 with a subtle squeeze toward the finger, 160 ms ease-out,
 *   corner radius 12dp, radial glow of radius 74dp peaking at 38%/52% alpha.
 *
 * Dragging outside cancels both the highlight and the click.
 */
object PressableItem {

    private const val BASE_SCALE = 0.95f
    private const val SQUEEZE = 0.010f
    private const val DURATION = 160L
    private const val RADIUS_DP = 12f
    private const val GLOW_RADIUS_DP = 74f

    private fun hot(dark: Boolean): Int =
        if (dark) Color.argb((255 * 0.35f).toInt(), 120, 180, 255)
        else Color.argb((255 * 0.45f).toInt(), 64, 140, 255)

    private fun mid(dark: Boolean): Int =
        if (dark) Color.argb((255 * 0.15f).toInt(), 120, 180, 255)
        else Color.argb((255 * 0.20f).toInt(), 64, 140, 255)

    /** Radial glow centred on the finger, clipped to the view's rounded rect. */
    private fun radialGlow(view: View, dark: Boolean, fractionX: Float, fractionY: Float): GradientDrawable {
        val d = view.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = RADIUS_DP * d
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = GLOW_RADIUS_DP * d
            colors = intArrayOf(hot(dark), mid(dark), Color.TRANSPARENT)
            setGradientCenter(
                fractionX.coerceIn(0f, 1f),
                fractionY.coerceIn(0f, 1f),
            )
        }
    }

    fun attach(view: View, dark: Boolean, onClick: () -> Unit) {
        val original: Drawable? = view.background
        var pressed = false
        var cancelled = false

        view.setOnClickListener { onClick() }

        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    cancelled = false
                    applyPressed(v, dark, e.x, e.y)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (pressed) {
                        val outside = e.x < 0f || e.y < 0f || e.x > v.width || e.y > v.height
                        if (outside && !cancelled) {
                            cancelled = true
                            reset(v, original)
                        } else if (!outside) {
                            if (cancelled) cancelled = false
                            applyPressed(v, dark, e.x, e.y)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val fire = pressed && !cancelled
                    pressed = false
                    cancelled = false
                    reset(v, original)
                    if (fire) v.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    cancelled = false
                    reset(v, original)
                    true
                }

                else -> false
            }
        }
    }

    private fun applyPressed(view: View, dark: Boolean, x: Float, y: Float) {
        val w = view.width.coerceAtLeast(1)
        val h = view.height.coerceAtLeast(1)
        val nx = (x / w) - 0.5f
        val ny = (y / h) - 0.5f
        val sx = BASE_SCALE - Math.abs(nx) * SQUEEZE
        val sy = BASE_SCALE - Math.abs(ny) * SQUEEZE

        view.animate()
            .scaleX(sx).scaleY(sy)
            .setDuration(DURATION)
            .setInterpolator(DecelerateInterpolator())
            .start()

        val fx = (x / w).coerceIn(0f, 1f)
        val fy = (y / h).coerceIn(0f, 1f)
        view.background = radialGlow(view, dark, fx, fy)
    }

    private fun reset(view: View, original: Drawable?) {
        view.animate()
            .scaleX(1f).scaleY(1f)
            .setDuration(DURATION)
            .setInterpolator(DecelerateInterpolator())
            .start()
        view.background = original
    }
}
