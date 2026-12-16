package com.example.ytmp3

import android.app.Activity
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.TextView

/**
 * Window background: dark gradient, red/magenta glows, a faint dot grid and a
 * neon perspective "floor" grid at the bottom for a 3D tech look.
 */
class TechBackground : Drawable() {

    private val base = Paint()
    private val glowA = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowB = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.2f.dpf; style = Paint.Style.STROKE }
    private val horizon = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f.dpf }

    override fun onBoundsChange(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        base.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0xFF0B0B14.toInt(), 0xFF0D0912.toInt(), 0xFF120810.toInt()), null, Shader.TileMode.CLAMP)
        glowA.shader = RadialGradient(w * 0.95f, h * 0.05f, w * 0.85f, 0x55E53935, 0x00E53935, Shader.TileMode.CLAMP)
        glowB.shader = RadialGradient(w * 0.0f, h * 0.55f, w * 0.75f, 0x33FF2D75, 0x00FF2D75, Shader.TileMode.CLAMP)
        val top = h * HORIZON
        grid.shader = LinearGradient(0f, top, 0f, h, 0x00E53935, 0x66FF4D6D, Shader.TileMode.CLAMP)
        horizon.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0x00FF2D75, 0x99FF4D6D.toInt(), 0x00FF2D75), null, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        canvas.drawRect(0f, 0f, w, h, base)
        canvas.drawRect(0f, 0f, w, h, glowA)
        canvas.drawRect(0f, 0f, w, h, glowB)

        // Dot grid in the upper part.
        val step = 22f.dpf
        val r = 0.9f.dpf
        var y = step / 2
        val top = h * HORIZON
        while (y < top) {
            var x = step / 2
            while (x < w) { canvas.drawCircle(x, y, r, dot); x += step }
            y += step
        }

        // Perspective floor: lines converge to a vanishing point on the horizon.
        val vx = w / 2
        val spread = w * 3f
        val n = 16
        for (i in 0..n) {
            val bx = -spread / 2 + vx + spread * i / n
            canvas.drawLine(vx, top, bx, h, grid)
        }
        // Horizontal lines get closer together towards the horizon.
        var d = 1f
        while (true) {
            val ly = top + (h - top) / d
            if (ly - top < 2f.dpf) break
            canvas.drawLine(0f, ly, w, ly, grid)
            d *= 1.35f
        }
        canvas.drawLine(0f, top, w, top, horizon)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object {
        private const val HORIZON = 0.72f
    }
}

private val Float.dpf get() = this * android.content.res.Resources.getSystem().displayMetrics.density

/** Gives the activity the tech background. */
fun Activity.applyTechBackground() {
    window.setBackgroundDrawable(TechBackground())
}

/** Red → pink → orange gradient text, used for titles. */
fun TextView.neonText() {
    post {
        val w = paint.measureText(text.toString()).coerceAtLeast(1f)
        paint.shader = LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(0xFFFF8A65.toInt(), 0xFFFF4D6D.toInt(), 0xFFE53935.toInt()), null, Shader.TileMode.CLAMP
        )
        setShadowLayer(12f.dpf, 0f, 0f, 0x99FF2D55.toInt())
        invalidate()
    }
}
