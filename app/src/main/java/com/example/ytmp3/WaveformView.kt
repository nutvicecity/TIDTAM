package com.example.ytmp3

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/** Draws an audio waveform with a draggable start and end handle and a play position line. */
class WaveformView(context: Context) : View(context) {

    var peaks = FloatArray(0)
        set(v) { field = v; invalidate() }
    var duration = 0.0
    var start = 0.0
    var end = 0.0
    var playhead = -1.0
        set(v) { field = v; invalidate() }
    var onChange: (() -> Unit)? = null

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3.dp.toFloat() / 2 }
    private var dragging = 0 // 0 none, 1 start, 2 end

    private fun xOf(t: Double): Float = if (duration <= 0) 0f else (t / duration * width).toFloat()
    private fun tOf(x: Float): Double = if (width <= 0) 0.0 else (x / width).toDouble().coerceIn(0.0, 1.0) * duration

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val n = peaks.size
        if (n == 0 || duration <= 0) return
        val step = w / n
        bar.strokeWidth = max(1f, step - 1f)
        val xs = xOf(start)
        val xe = xOf(end)
        for (i in 0 until n) {
            val x = i * step + step / 2
            val half = max(2f, peaks[i] * h * 0.45f)
            bar.color = if (x in xs..xe) 0xFFFF6B87.toInt() else 0xFF4A4A5C.toInt()
            c.drawLine(x, h / 2 - half, x, h / 2 + half, bar)
        }
        line.color = 0xFFFFFFFF.toInt()
        c.drawLine(xs, 0f, xs, h, line)
        c.drawLine(xe, 0f, xe, h, line)
        c.drawCircle(xs, 8.dp.toFloat(), 7.dp.toFloat(), line)
        c.drawCircle(xe, h - 8.dp, 7.dp.toFloat(), line)
        if (playhead in 0.0..duration) {
            line.color = 0xFF4ADE80.toInt()
            c.drawLine(xOf(playhead), 0f, xOf(playhead), h, line)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val ds = abs(e.x - xOf(start))
                val de = abs(e.x - xOf(end))
                dragging = if (ds <= de) 1 else 2
                move(e.x)
            }
            MotionEvent.ACTION_MOVE -> move(e.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = 0
        }
        return true
    }

    private fun move(x: Float) {
        val t = tOf(x)
        if (dragging == 1) start = t.coerceIn(0.0, max(0.0, end - 0.1))
        else if (dragging == 2) end = t.coerceIn(start + 0.1, max(start + 0.1, duration))
        invalidate()
        onChange?.invoke()
    }
}
