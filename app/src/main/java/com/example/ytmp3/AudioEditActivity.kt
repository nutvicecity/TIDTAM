package com.example.ytmp3

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Cut MP3 / WAV files: pick a file, drag the handles on the waveform, listen, then keep the
 * selected part or remove it. Cutting is lossless (no re-encoding) via [AudioCut].
 */
class AudioEditActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var wave: WaveformView
    private lateinit var fileLabel: TextView
    private lateinit var timeLabel: TextView
    private lateinit var status: TextView
    private lateinit var keepBtn: TextView
    private lateinit var removeBtn: TextView
    private lateinit var playBtn: TextView
    private lateinit var saveBtn: TextView

    private var source: File? = null
    private var sourceName = "audio"
    private var info: AudioCut.Info? = null
    private var removeMode = false
    private var player: MediaPlayer? = null
    private var previewing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 16.dp, 16.dp, 24.dp)
        }
        setContentView(ScrollView(this).apply { addView(content) })
        applyTechBackground()
        build()
        if (savedInstanceState == null) pickFile()
    }

    override fun onDestroy() {
        stopPreview()
        player?.release(); player = null
        worker.shutdownNow()
        File(cacheDir, "edit").deleteRecursively()
        super.onDestroy()
    }

    // ---- UI -------------------------------------------------------------------------------

    private fun label(text: String, size: Float = 14f, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, primary: Boolean = false, weight: Float = 0f, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        setBackgroundResource(if (primary) R.drawable.bg_primary else R.drawable.bg_secondary)
        setPadding(10.dp, 11.dp, 10.dp, 11.dp)
        layoutParams = if (weight > 0) LinearLayout.LayoutParams(0, -2, weight).apply { marginEnd = 6.dp; topMargin = 8.dp }
        else LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp }
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it) }
    }

    private fun build() {
        content.addView(label("‹ กลับ", 15f, 0xFFB0B0BC.toInt()).apply { setPadding(0, 0, 0, 12.dp); setOnClickListener { finish() } })
        content.addView(label("ตัดต่อไฟล์เสียง", 22f, bold = true))
        content.addView(label("ตัดไฟล์ MP3 / WAV แบบไม่ลดคุณภาพ ลากเส้นขาวที่รูปคลื่นเพื่อเลือกช่วง", 12f, 0xFF9A9AA6.toInt()).apply { setPadding(0, 4.dp, 0, 8.dp) })
        fileLabel = label("ยังไม่ได้เลือกไฟล์", 14f, 0xFFFF8A9E.toInt(), true)
        content.addView(fileLabel)
        content.addView(button("เลือกไฟล์ MP3 / WAV") { pickFile() })

        wave = WaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 150.dp).apply { topMargin = 14.dp }
            setBackgroundResource(R.drawable.bg_glass)
            onChange = { updateLabels(); stopPreview() }
        }
        content.addView(wave)
        timeLabel = label("", 13f, 0xFFFFFFFF.toInt()).apply { setPadding(0, 8.dp, 0, 0) }
        content.addView(timeLabel)

        content.addView(label("ปรับจุดเริ่ม", 12f, 0xFF9A9AA6.toInt()).apply { setPadding(0, 10.dp, 0, 0) })
        content.addView(row(nudge("−1 วิ") { move(true, -1.0) }, nudge("−0.1") { move(true, -0.1) }, nudge("+0.1") { move(true, 0.1) }, nudge("+1 วิ") { move(true, 1.0) }))
        content.addView(label("ปรับจุดจบ", 12f, 0xFF9A9AA6.toInt()).apply { setPadding(0, 6.dp, 0, 0) })
        content.addView(row(nudge("−1 วิ") { move(false, -1.0) }, nudge("−0.1") { move(false, -0.1) }, nudge("+0.1") { move(false, 0.1) }, nudge("+1 วิ") { move(false, 1.0) }))

        keepBtn = button("เก็บช่วงที่เลือก", true, 1f) { setMode(false) }
        removeBtn = button("ตัดช่วงที่เลือกออก", false, 1f) { setMode(true) }
        content.addView(row(keepBtn, removeBtn))

        playBtn = button("▶ ฟังช่วงที่เลือก") { togglePreview() }
        content.addView(playBtn)
        saveBtn = button("บันทึกเป็นไฟล์ใหม่", true) { save() }
        content.addView(saveBtn)
        status = label("", 13f, 0xFFB0B0BC.toInt()).apply { setPadding(0, 10.dp, 0, 0) }
        content.addView(status)
        setEnabledAll(false)
    }

    private fun nudge(text: String, onClick: () -> Unit) = button(text, false, 1f, onClick).apply { textSize = 12f }

    private fun setEnabledAll(on: Boolean) {
        listOf(keepBtn, removeBtn, playBtn, saveBtn).forEach { it.alpha = if (on) 1f else 0.4f }
        wave.isEnabled = on
    }

    private fun setMode(remove: Boolean) {
        removeMode = remove
        keepBtn.setBackgroundResource(if (!remove) R.drawable.bg_primary else R.drawable.bg_secondary)
        removeBtn.setBackgroundResource(if (remove) R.drawable.bg_primary else R.drawable.bg_secondary)
        updateLabels()
    }

    private fun move(startHandle: Boolean, delta: Double) {
        if (info == null) return
        stopPreview()
        if (startHandle) wave.start = (wave.start + delta).coerceIn(0.0, wave.end - 0.1)
        else wave.end = (wave.end + delta).coerceIn(wave.start + 0.1, maxOf(wave.start + 0.1, wave.duration))
        wave.invalidate()
        updateLabels()
    }

    private fun fmt(sec: Double): String {
        val s = sec.coerceAtLeast(0.0)
        val m = (s / 60).toInt()
        return "%d:%04.1f".format(m, s - m * 60)
    }

    private fun resultLength(): Double =
        if (removeMode) wave.duration - (wave.end - wave.start) else wave.end - wave.start

    private fun updateLabels() {
        if (info == null) { timeLabel.text = ""; return }
        timeLabel.text = "เริ่ม ${fmt(wave.start)}  ·  จบ ${fmt(wave.end)}  ·  ช่วงที่เลือก ${fmt(wave.end - wave.start)}\n" +
            (if (removeMode) "ไฟล์ใหม่จะตัดช่วงนี้ออก" else "ไฟล์ใหม่จะเก็บเฉพาะช่วงนี้") + " → ยาว ${fmt(resultLength())}"
    }

    // ---- file picking ---------------------------------------------------------------------

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave"))
        }
        runCatching { startActivityForResult(intent, REQ_PICK) }.onFailure { toast("เปิดตัวเลือกไฟล์ไม่ได้") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        load(uri)
    }

    private fun load(uri: Uri) {
        stopPreview()
        setEnabledAll(false)
        status.setTextColor(0xFFB0B0BC.toInt()); status.text = "กำลังเปิดไฟล์…"
        worker.execute {
            val result = runCatching {
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "audio"
                val dir = File(cacheDir, "edit").apply { deleteRecursively(); mkdirs() }
                val tmp = File(dir, "input.bin")
                contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                val inf = AudioCut.probe(tmp)
                val ext = if (inf.kind == "wav") "wav" else "mp3"
                val file = File(dir, "input.$ext")
                tmp.renameTo(file)
                val bins = 300
                val peaks = (if (inf.kind == "mp3") decodePeaks(file, bins, inf.durationSec) else null)
                    ?: AudioCut.peaks(file, inf, bins)
                Triple(name, file, inf to peaks)
            }
            main.post {
                if (isDestroyed) return@post
                val t = result.getOrNull()
                if (t == null) {
                    status.setTextColor(0xFFFF5370.toInt())
                    status.text = "เปิดไฟล์นี้ไม่ได้ (ต้องเป็น MP3 หรือ WAV แบบ PCM)"
                    return@post
                }
                sourceName = t.first
                source = t.second
                info = t.third.first
                fileLabel.text = t.first
                wave.duration = t.third.first.durationSec
                wave.start = 0.0
                wave.end = wave.duration
                wave.playhead = -1.0
                wave.peaks = t.third.second
                setEnabledAll(true)
                setMode(false)
                status.text = ""
            }
        }
    }

    /** Real waveform of an MP3 by decoding it with the phone's decoder; null when that fails. */
    private fun decodePeaks(file: File, bins: Int, durationSec: Double): FloatArray? {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { extractor.selectTrack(i); format = f; break }
            }
            if (format == null) return null
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val peaks = FloatArray(bins)
            val totalUs = (durationSec * 1_000_000).toLong().coerceAtLeast(1)
            val bi = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = codec.dequeueOutputBuffer(bi, 10_000)
                if (out >= 0) {
                    idle = 0
                    if (bi.size > 0) {
                        val ob = codec.getOutputBuffer(out)!!
                        ob.position(bi.offset); ob.limit(bi.offset + bi.size)
                        val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                        var peak = 0
                        while (sb.hasRemaining()) { val v = abs(sb.get().toInt()); if (v > peak) peak = v }
                        val bin = ((bi.presentationTimeUs * bins) / totalUs).toInt().coerceIn(0, bins - 1)
                        if (peak > peaks[bin]) peaks[bin] = peak.toFloat()
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone && ++idle > 300) break
            }
            val max = peaks.maxOrNull() ?: 0f
            if (max <= 0f) return null
            for (i in peaks.indices) peaks[i] /= max
            return peaks
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    // ---- preview --------------------------------------------------------------------------

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!previewing) return
            val pos = p.currentPosition / 1000.0
            wave.playhead = pos
            if (pos >= wave.end || !p.isPlaying) { stopPreview(); return }
            main.postDelayed(this, 40)
        }
    }

    private fun togglePreview() {
        if (info == null) return
        if (previewing) { stopPreview(); return }
        val f = source ?: return
        try {
            val p = player ?: MediaPlayer().also { player = it }
            p.reset()
            p.setDataSource(f.absolutePath)
            p.prepare()
            p.seekTo((wave.start * 1000).toInt())
            p.start()
            previewing = true
            playBtn.text = "■ หยุดฟัง"
            main.post(tick)
        } catch (_: Exception) {
            toast("เล่นตัวอย่างไม่ได้")
        }
    }

    private fun stopPreview() {
        previewing = false
        main.removeCallbacks(tick)
        runCatching { if (player?.isPlaying == true) player?.pause() }
        if (this::wave.isInitialized) wave.playhead = -1.0
        if (this::playBtn.isInitialized) playBtn.text = "▶ ฟังช่วงที่เลือก"
    }

    // ---- save -----------------------------------------------------------------------------

    private fun save() {
        val f = source ?: return
        val inf = info ?: return
        if (resultLength() < 0.1) { toast("ไฟล์ใหม่สั้นเกินไป"); return }
        stopPreview()
        val ranges = if (removeMode) {
            listOfNotNull(
                if (wave.start > 0.05) doubleArrayOf(0.0, wave.start) else null,
                if (wave.duration - wave.end > 0.05) doubleArrayOf(wave.end, wave.duration + 1) else null,
            ).toTypedArray()
        } else arrayOf(doubleArrayOf(wave.start, wave.end))
        setEnabledAll(false)
        status.setTextColor(0xFFB0B0BC.toInt()); status.text = "กำลังบันทึก…"
        worker.execute {
            val result = runCatching {
                val ext = if (inf.kind == "wav") "wav" else "mp3"
                val out = File(f.parentFile, "output.$ext")
                AudioCut.cut(f, out, ranges)
                val stem = sourceName.substringBeforeLast('.').replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "audio" }
                val mime = if (inf.kind == "wav") "audio/x-wav" else "audio/mpeg"
                val uri = MediaSaver.saveAudio(this, out, "$stem (ตัด).$ext", mime)
                out.delete()
                uri
            }
            main.post {
                if (isDestroyed) return@post
                setEnabledAll(true)
                if (result.isSuccess) {
                    status.setTextColor(0xFF4ADE80.toInt())
                    status.text = "บันทึกแล้ว: Music/YTMP3 · ${sourceName.substringBeforeLast('.')} (ตัด)"
                    val uri = result.getOrNull()
                    if (uri != null) content.addView(button("เปิดไฟล์ที่ตัด") {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (inf.kind == "wav") "audio/x-wav" else "audio/mpeg")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure { toast("ไม่พบแอปที่เปิดไฟล์นี้ได้") }
                    })
                } else {
                    status.setTextColor(0xFFFF5370.toInt())
                    status.text = "บันทึกไม่สำเร็จ: ${result.exceptionOrNull()?.message}"
                }
            }
        }
    }

    private companion object { const val REQ_PICK = 52 }
}
