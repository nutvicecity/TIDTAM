package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** 10-band graphic equalizer (31 Hz – 16 kHz, ±12 dB) applied to everything the player outputs. */
object Eq {
    val freqs = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    const val RANGE = 12

    val presets: List<Pair<String, IntArray>> = listOf(
        "เรียบ (ปิดเอฟเฟกต์)" to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        "เบสหนัก" to intArrayOf(8, 7, 5, 3, 1, 0, 0, 0, 0, 0),
        "เสียงร้องชัด" to intArrayOf(-2, -2, -1, 1, 3, 4, 4, 2, 0, -1),
        "แหลมใส" to intArrayOf(0, 0, 0, 0, 0, 1, 3, 5, 6, 7),
        "ร็อก" to intArrayOf(5, 4, 2, -1, -2, -1, 2, 4, 5, 5),
        "ป๊อป" to intArrayOf(-1, 1, 3, 4, 3, 0, -1, -1, 1, 2),
        "แจ๊ส" to intArrayOf(3, 2, 1, 2, -2, -2, 0, 1, 2, 3),
        "ดนตรีคลาสสิก" to intArrayOf(4, 3, 2, 1, -1, -1, 0, 2, 3, 4),
        "ฮิปฮอป" to intArrayOf(6, 5, 2, 3, -1, -1, 2, -1, 2, 3),
        "ลดเสียงรบกวนต่ำ" to intArrayOf(-8, -6, -3, 0, 0, 0, 0, 0, 0, 0),
    )

    val processor = EqProcessor()
    private const val PREFS = "eq"

    fun load(c: Context) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val g = p.getString("gains", null)?.split(",")?.mapNotNull { it.toIntOrNull() }
        processor.set(p.getBoolean("on", false), if (g != null && g.size == 10) g.toIntArray() else IntArray(10))
    }

    fun save(c: Context) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("on", processor.enabled).putString("gains", processor.gains.joinToString(",")).apply()
    }

    fun show(a: Activity) {
        val dp = a.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val sw = Switch(a).apply { text = "เปิดอีควอไลเซอร์ 10 แบนด์"; isChecked = processor.enabled; textSize = 15f }
        val sliders = ArrayList<EqSlider>(); val vals = ArrayList<TextView>()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(8), px(10), px(8), px(4)) }
        box.addView(sw, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = px(8); rightMargin = px(8) })
        val cols = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(12), 0, 0) }
        fun sync() {
            val g = IntArray(10) { sliders[it].value }
            for (i in 0 until 10) vals[i].text = (if (g[i] > 0) "+" else "") + g[i]
            processor.set(sw.isChecked, g); save(a)
        }
        for (i in 0 until 10) {
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val v = TextView(a).apply { textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.GRAY) }
            val sl = EqSlider(a, RANGE).apply { value = processor.gains[i] }
            val f = TextView(a).apply { text = if (freqs[i] >= 1000) "${freqs[i] / 1000}k" else "${freqs[i]}"; textSize = 11f; gravity = Gravity.CENTER }
            col.addView(v, LinearLayout.LayoutParams(-1, -2)); col.addView(sl, LinearLayout.LayoutParams(-1, px(220))); col.addView(f, LinearLayout.LayoutParams(-1, -2))
            cols.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            sliders += sl; vals += v
            sl.onChange = { if (!sw.isChecked) sw.isChecked = true; sync() }
        }
        box.addView(cols)
        box.addView(TextView(a).apply { text = "ความถี่ (Hz) · ลากขึ้น = เพิ่ม, ลากลง = ลด (dB)"; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.GRAY) })
        sw.setOnCheckedChangeListener { _, _ -> sync() }
        sync()
        AlertDialog.Builder(a).setTitle("อีควอไลเซอร์").setView(ScrollView(a).apply { addView(box) })
            .setNeutralButton("พรีเซ็ต") { _, _ ->
                AlertDialog.Builder(a).setTitle("เลือกพรีเซ็ต").setItems(presets.map { it.first }.toTypedArray()) { _, i ->
                    // Keep the on/off switch as it is: only the switch turns the equalizer off.
                    processor.set(processor.enabled, presets[i].second.copyOf()); save(a)
                    show(a)
                }.show()
            }
            .setNegativeButton("รีเซ็ต") { _, _ -> processor.set(processor.enabled, IntArray(10)); save(a); show(a) }
            .setPositiveButton("ปิด", null).show()
    }
}

/** Vertical slider: top = +range dB, middle = 0, bottom = -range dB. */
class EqSlider(c: Context, private val range: Int) : View(c) {
    var value = 0
        set(v) { field = v.coerceIn(-range, range); invalidate() }
    var onChange: (() -> Unit)? = null
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#44888888"); strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981"); strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
    private val mid = Paint().apply { color = Color.parseColor("#88888888"); strokeWidth = 1 * d }

    private fun top() = 14 * d
    private fun bottom() = height - 14 * d
    private fun yOf(v: Int) = top() + (range - v) / (2f * range) * (bottom() - top())

    override fun onDraw(cv: Canvas) {
        val x = width / 2f
        cv.drawLine(x, top(), x, bottom(), track)
        cv.drawLine(x - 9 * d, yOf(0), x + 9 * d, yOf(0), mid)
        cv.drawLine(x, yOf(0), x, yOf(value), fill)
        cv.drawCircle(x, yOf(value), 10 * d, thumb)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { parent?.requestDisallowInterceptTouchEvent(false); return true }
        }
        val f = ((e.y - top()) / (bottom() - top())).coerceIn(0f, 1f)
        val v = Math.round(range - f * 2 * range)
        if (v != value) { value = v; onChange?.invoke() }
        return true
    }
}

/** Peaking biquad filters (RBJ cookbook), one set per channel; bands at 0 dB are skipped. 16-bit PCM only. */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {
    @Volatile var enabled = false; private set
    @Volatile var gains = IntArray(10); private set
    @Volatile private var version = 0
    private var built = -1
    private var rate = 44100
    private var ch = 2
    private var preamp = 1.0
    private var active = IntArray(0)
    private var b0 = DoubleArray(10); private var b1 = DoubleArray(10); private var b2 = DoubleArray(10)
    private var a1 = DoubleArray(10); private var a2 = DoubleArray(10)
    private var st = Array(0) { DoubleArray(4) }   // [channel*10+band] -> x1,x2,y1,y2

    fun set(on: Boolean, g: IntArray) { gains = g; enabled = on; version++ }

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(f)
        rate = f.sampleRate; ch = f.channelCount; built = -1
        return f
    }

    override fun onReset() { built = -1 }

    private fun rebuild() {
        val g = gains
        val list = ArrayList<Int>()
        for (i in 0 until 10) {
            if (g[i] == 0 || Eq.freqs[i] >= rate / 2.2) continue
            val w0 = 2 * PI * Eq.freqs[i] / rate
            val aa = 10.0.pow(g[i] / 40.0)
            val alpha = sin(w0) / (2 * 1.41)           // Q ≈ 1.41 (about one octave wide)
            val cw = cos(w0)
            val a0 = 1 + alpha / aa
            b0[i] = (1 + alpha * aa) / a0; b1[i] = -2 * cw / a0; b2[i] = (1 - alpha * aa) / a0
            a1[i] = -2 * cw / a0; a2[i] = (1 - alpha / aa) / a0
            list += i
        }
        active = list.toIntArray()
        preamp = 10.0.pow(-(0.6 * max(0, g.max())) / 20.0)  // headroom against clipping when boosting
        st = Array(ch * 10) { DoubleArray(4) }
        built = version
    }

    override fun queueInput(input: ByteBuffer) {
        val size = input.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size).order(ByteOrder.nativeOrder())
        if (!enabled || gains.all { it == 0 }) { out.put(input); out.flip(); return }
        if (built != version) rebuild()
        val src = input.order(ByteOrder.nativeOrder())
        val frames = size / (2 * ch)
        for (n in 0 until frames) for (c in 0 until ch) {
            var x = src.short.toDouble() * preamp
            for (i in active) {
                val s = st[c * 10 + i]
                val y = b0[i] * x + b1[i] * s[0] + b2[i] * s[1] - a1[i] * s[2] - a2[i] * s[3]
                s[1] = s[0]; s[0] = x; s[3] = s[2]; s[2] = y
                x = y
            }
            out.putShort(x.coerceIn(-32768.0, 32767.0).toInt().toShort())
        }
        out.flip()
    }
}
