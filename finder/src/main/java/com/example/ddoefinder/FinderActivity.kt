package com.example.ddoefinder

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The finder app no longer does anything: no location, no network, no permissions.
 * The screen only says so and offers a shortcut to this app's settings page, where it can be uninstalled.
 * Look: Frost Glass (frosted translucent pills and slabs on a pale grey page, one soft-blue accent); follows the system dark mode.
 */
class FinderActivity : Activity() {

    private val dark by lazy { (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES }
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    // Frost Glass tokens (light / dark)
    private val page get() = if (dark) 0xFF15171B.toInt() else 0xFFE8E9EC.toInt()
    private val glass get() = if (dark) 0x0FFFFFFF else 0x61FFFFFF               // .06 / .38
    private val frost get() = if (dark) 0x1CFFFFFF else 0x9EFFFFFF.toInt()               // .11 / .62
    private val rimLine get() = if (dark) 0x1AFFFFFF else 0x59A0A8B4             // hairline
    private val rimHi get() = if (dark) 0x29FFFFFF else 0xF2FFFFFF.toInt()       // top highlight
    private val ink get() = if (dark) 0xFFECEEF2.toInt() else 0xFF121418.toInt()
    private val ink2 get() = if (dark) 0xFFB4BAC4.toInt() else 0xFF4F5662.toInt()
    private val accent get() = if (dark) 0xFF8AB0F0.toInt() else 0xFF6E93D6.toInt()
    private val accentInk get() = if (dark) 0xFFBFD3F7.toInt() else 0xFF2F5BA8.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = page
        window.navigationBarColor = page

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(26.dp, 34.dp, 26.dp, 26.dp)
            background = slab(glass, 30, shadow = 14)
        }
        card.addView(iconBubble(), LinearLayout.LayoutParams(84.dp, 84.dp))
        card.addView(TextView(this).apply {
            text = "ระบบตามหาเครื่องถูกยกเลิกแล้ว"
            textSize = 24f; setTextColor(ink); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24.dp })
        card.addView(TextView(this).apply {
            text = "แอปนี้ไม่เก็บและไม่ส่งตำแหน่งอีกต่อไป และไม่ขอสิทธิ์ใด ๆ\nถอนการติดตั้งแอปนี้ได้เลย"
            textSize = 16f; setTextColor(ink2); gravity = Gravity.CENTER; setLineSpacing(0f, 1.35f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12.dp })
        card.addView(pill("ถอนการติดตั้งแอปนี้", primary = true) { openAppSettings() },
            LinearLayout.LayoutParams(-1, 56.dp).apply { topMargin = 30.dp })
        card.addView(pill("ปิด", primary = false) { finish() },
            LinearLayout.LayoutParams(-1, 56.dp).apply { topMargin = 14.dp })

        val column = FrameLayout(this).apply {
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(column, FrameLayout.LayoutParams(-1, -1)) }
        setContentView(FrameLayout(this).apply {
            background = Backdrop(dark, page)
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
        })
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    // ---------- Frost Glass pieces ----------

    /** Translucent slab: fill + faint outer hairline + bright inner rim (the "thick glass edge"). */
    private fun slab(fill: Int, radiusDp: Int, fillTop: Int = fill, shadow: Int = 0): Drawable {
        val r = radiusDp.dp.toFloat()
        val body = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(fillTop, fill)).apply {
            cornerRadius = r; setStroke(1.dp, rimLine)
        }
        val rim = GradientDrawable().apply { cornerRadius = r - 1.dp; setStroke((1.5f * resources.displayMetrics.density).toInt(), rimHi); setColor(Color.TRANSPARENT) }
        val lower = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(if (dark) 0x14000000 else 0x0F283246, Color.TRANSPARENT)).apply { cornerRadius = r }
        // Soft drop shadow made of thin rings *outside* the glass (a real elevation shadow would show through the translucent fill).
        val rings = (1..shadow / 2).map { i ->
            GradientDrawable().apply {
                cornerRadius = r + i * 2.dp; setColor(Color.TRANSPARENT)
                val a = ((if (dark) 0x30 else 0x1A) * (1f - i / (shadow / 2 + 1f))).toInt()
                setStroke(2.dp, (a shl 24) or (if (dark) 0x000000 else 0x1E2840))
            }
        }
        val layers = rings.reversed() + listOf(body, lower, rim)
        return LayerDrawable(layers.toTypedArray()).apply {
            val n = rings.size
            for (k in 0 until n) { val i = n - k; setLayerInset(k, -(i * 2).dp, -(i * 2 - shadow / 3).dp, -(i * 2).dp, -(i * 2 + shadow / 3).dp) }
            setLayerInset(n + 2, 1.dp, 1.dp, 1.dp, 1.dp)
        }
    }

    private fun iconBubble(): View {
        val v = View(this)
        val outer = slab(frost, 42, shadow = 8)
        val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(3.dp, accent); setColor(Color.TRANSPARENT) }
        val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent) }
        v.background = LayerDrawable(arrayOf(outer, ring, dot)).apply {
            setLayerInset(1, 24.dp, 24.dp, 24.dp, 24.dp)
            setLayerInset(2, 37.dp, 37.dp, 37.dp, 37.dp)
        }
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return v
    }

    /** Full pill, 56dp: primary = soft-blue glass, secondary = frosted white. Press = 1dp down. */
    private fun pill(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = label
        textSize = 16f; gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (primary) (if (dark) 0xFF0F1B33.toInt() else 0xFF0F2347.toInt()) else ink)
        background = if (primary) slab(
            if (dark) 0xB38AB0F0.toInt() else 0xB3749ADA.toInt(),
            28, if (dark) 0xC7A9C6F7.toInt() else 0xC7A0BEEE.toInt(), shadow = 8
        ) else slab(frost, 28, shadow = 8)
        isClickable = true; isFocusable = true
        setPadding(20.dp, 0, 20.dp, 0)
        setOnClickListener { onClick() }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.translationY = 1.dp.toFloat()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.translationY = 0f
            }
            false
        }
    }

    /** Pale page with a soft white glow at the top and a few blurred colour fields, so the glass has something to sit on. */
    private class Backdrop(private val dark: Boolean, private val base: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
            c.drawColor(base)
            fun glow(cx: Float, cy: Float, r: Float, color: Int) {
                p.shader = RadialGradient(cx, cy, r, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r, p)
            }
            glow(w * 0.5f, 0f, h * 0.55f, if (dark) 0x33FFFFFF else 0xCCFFFFFF.toInt())
            glow(w * 0.12f, h * 0.30f, w * 0.75f, if (dark) 0x403B6FD4 else 0x667EA6EC)   // blue field
            glow(w * 0.95f, h * 0.62f, w * 0.70f, if (dark) 0x33B06AD8 else 0x55C9A4EE)   // lilac field
            glow(w * 0.30f, h * 0.95f, w * 0.75f, if (dark) 0x2E37B5A8 else 0x4D8FDCCB)   // mint field
            p.shader = null
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
    }
}
