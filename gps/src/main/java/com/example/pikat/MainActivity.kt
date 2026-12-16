package com.example.pikat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import org.json.JSONObject

class MainActivity : Activity() {

    private val bg = Color.parseColor("#08120F")
    private val panel = Color.parseColor("#10201B")
    private val line = Color.parseColor("#1F3A31")
    private val ac = Color.parseColor("#10B981")
    private val mut = Color.parseColor("#8FB0A2")
    private val colors = linkedMapOf("green" to "#10B981", "blue" to "#3B82F6", "red" to "#EF4444", "orange" to "#F97316", "purple" to "#A855F7", "gray" to "#9CA3AF")

    private lateinit var db: Db
    private lateinit var status: TextView
    private lateinit var recBtn: Button
    private lateinit var tagsBox: LinearLayout
    private lateinit var tripsBox: LinearLayout
    private lateinit var watchBtn: Button
    private lateinit var findBtn: Button
    private lateinit var fencesBox: LinearLayout
    private lateinit var eventsBox: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private var pending: (() -> Unit)? = null
    private val tick = object : Runnable { override fun run() { refresh(); ui.postDelayed(this, 3000) } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        db = Db.get(this)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        build()
        if (!prefs().getBoolean("consent", false)) consent()
        Updater.checkAndPrompt(this)
    }

    override fun onResume() {
        super.onResume()
        // a trip the system ended while the app was closed: make sure it's closed properly
        val active = prefs().getString("active_trip", null)
        if (active != null && !TrackService.recording) {
            db.endTrip(active, System.currentTimeMillis()); prefs().edit().remove("active_trip").apply()
            toast("การบันทึกเส้นทางก่อนหน้าถูกระบบปิดไว้ — ปิดเส้นทางให้แล้ว")
        }
        tick.run()
        Thread { Sync.run(this); ui.post { refresh() } }.start()
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private fun prefs() = getSharedPreferences("pikat", MODE_PRIVATE)

    private fun consent() {
        AlertDialog.Builder(this).setCancelable(false).setTitle("ก่อนใช้งาน")
            .setMessage("แอปนี้บันทึกพิกัดของ “เครื่องนี้” ตอนที่คุณกดปักหมุดหรือกดเริ่มบันทึกเส้นทางเท่านั้น\n\n" +
                "• ระหว่างบันทึกจะมีแจ้งเตือนค้างไว้ พร้อมปุ่มหยุด\n• ไม่เริ่มเองเมื่อเปิดเครื่อง และไม่บันทึกตอนไม่ได้กดเริ่ม\n" +
                "• ข้อมูลถูกส่งไปที่เซิร์ฟเวอร์ของคุณเองเพื่อดูบนเว็บ\n\nใช้กับเครื่องของตัวเอง หรือเครื่องของคนที่รู้และยินยอมเท่านั้น")
            .setPositiveButton("เข้าใจและยินยอม") { _, _ -> prefs().edit().putBoolean("consent", true).apply() }
            .setNegativeButton("ออก") { _, _ -> finish() }.show()
    }

    // ---------- UI ----------
    private fun btn(text: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 15f
        setTextColor(if (primary) Color.parseColor("#04130D") else Color.WHITE)
        background = rounded(if (primary) ac else Color.parseColor("#17302A"), 12, if (primary) ac else line)
        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        setOnClickListener { onClick() }
    }

    private fun lp(top: Int = 8) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = top.dp }

    private fun label(text: String) = TextView(this).apply {
        this.text = text; setTextColor(mut); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        setPadding(2.dp, 18.dp, 0, 4.dp)
    }

    private fun build() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 28.dp, 16.dp, 28.dp) }
        root.addView(TextView(this).apply { text = "📍 Noad"; textSize = 26f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
        root.addView(TextView(this).apply { text = "ปักหมุด · บันทึกเส้นทาง · ดูบนเว็บ"; setTextColor(mut) })

        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; background = rounded(panel, 14, line); setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        }
        root.addView(status, lp(14))
        root.addView(btn("📌  ปักหมุดตรงนี้", true) { needLocation { tagHere() } }, lp(12))
        recBtn = btn("▶  เริ่มบันทึกเส้นทาง") { toggleRecord() }
        root.addView(recBtn, lp())

        root.addView(label("ตามหาเครื่อง"))
        findBtn = btn("🔎  เปิดระบบตามหาเครื่อง") { toggleFind() }
        root.addView(findBtn)
        root.addView(TextView(this).apply {
            text = "เครื่องนี้จะส่งตำแหน่งล่าสุดและแบตเตอรี่ทุก ~2 นาที ดูและสั่งให้ส่งเสียงเรียกได้จากเว็บ (แท็บ “เครื่อง”) ขณะเปิดจะมีแจ้งเตือนค้างไว้เสมอ"
            setTextColor(mut); textSize = 12f; setPadding(4.dp, 6.dp, 4.dp, 0)
        })

        root.addView(label("พื้นที่ (Geofence)"))
        watchBtn = btn("🛡  เริ่มเฝ้าพื้นที่") { toggleWatch() }
        root.addView(watchBtn)
        root.addView(btn("➕  สร้างพื้นที่ที่ตำแหน่งนี้") { needLocation { fenceHere() } }, lp())
        fencesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(fencesBox, lp(4))
        eventsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(eventsBox)

        root.addView(label("เว็บติดตาม"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(btn("🌐 เปิดเว็บ") { webLink(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 6.dp })
        row.addView(btn("🔗 คัดลอกลิงก์") { webLink(true) }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 6.dp })
        root.addView(row)
        root.addView(btn("🚫 ยกเลิกลิงก์เว็บที่เคยสร้างทั้งหมด") {
            Thread { val ok = Net.post("webtoken/revoke", JSONObject()) != null; runOnUiThread { toast(if (ok) "ยกเลิกแล้ว" else "ไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต") } }.start()
        }, lp())

        root.addView(label("หมุดล่าสุด"))
        tagsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(tagsBox)
        root.addView(label("เส้นทาง"))
        tripsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(tripsBox)

        root.addView(label("อื่น ๆ"))
        root.addView(btn("🔄 ซิงค์กับเซิร์ฟเวอร์ตอนนี้") {
            toast("กำลังซิงค์…"); Thread { val ok = Sync.run(this); runOnUiThread { toast(if (ok) "ซิงค์ครบแล้ว" else "ยังซิงค์ไม่ครบ (ไม่มีเน็ต?)"); refresh() } }.start()
        })
        root.addView(btn("⬆ ตรวจอัปเดตแอป") { Updater.checkAndPrompt(this, true) }, lp())
        root.addView(btn("🗑 ลบข้อมูลทั้งหมด (เครื่อง + เซิร์ฟเวอร์)") { wipe() }, lp())
        root.addView(TextView(this).apply {
            text = "เวอร์ชัน ${BuildConfig.VERSION_NAME} · ใช้กับเครื่องของตัวเองหรือเครื่องที่เจ้าของยินยอมเท่านั้น"; setTextColor(mut); textSize = 12f; gravity = Gravity.CENTER
            setPadding(0, 18.dp, 0, 0)
        })
        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(root) })
    }

    private fun refresh() {
        val rec = TrackService.recording
        val finding = TrackService.finding
        val watching = TrackService.running && !rec && !finding
        findBtn.text = if (finding) "■  ปิดระบบตามหาเครื่อง" else "🔎  เปิดระบบตามหาเครื่อง"
        findBtn.background = rounded(if (finding) Color.parseColor("#7F1D1D") else Color.parseColor("#17302A"), 12, if (finding) Color.parseColor("#EF4444") else line)
        watchBtn.text = if (watching) "■  หยุดเฝ้าพื้นที่" else "🛡  เริ่มเฝ้าพื้นที่"
        watchBtn.background = rounded(if (watching) Color.parseColor("#7F1D1D") else Color.parseColor("#17302A"), 12, if (watching) Color.parseColor("#EF4444") else line)
        recBtn.text = if (rec) "■  หยุดบันทึกเส้นทาง" else "▶  เริ่มบันทึกเส้นทาง"
        recBtn.background = rounded(if (rec) Color.parseColor("#7F1D1D") else Color.parseColor("#17302A"), 12, if (rec) Color.parseColor("#EF4444") else line)
        val active = prefs().getString("active_trip", null)?.let { db.trip(it) }
        val unsynced = db.tagsToSync().size + db.tripsToSync().size + db.fencesToSync().size + db.eventsToSync().size
        status.text = (if (rec && active != null) "🔴 กำลังบันทึก: ${active.name}\n${fmtDist(active.distance)} · ${active.points} จุด\n" else "⚪ ไม่ได้บันทึกเส้นทาง\n") +
            (if (finding) "🔎 ตามหาเครื่องเปิดอยู่" + FindClient.lastPing(this).let { if (it > 0) " · ส่งล่าสุด " + fmtTime(it) else "" } + "\n" else "") +
            (if (watching) "🛡 กำลังเฝ้าพื้นที่\n" else if (rec) "🛡 เฝ้าพื้นที่ไปพร้อมการบันทึก\n" else "") +
            (if (unsynced == 0) "☁ ซิงค์ครบแล้ว" else "☁ รอซิงค์ $unsynced รายการ") +
            (if (Geo.hasFix(this)) "" else "\n⚠ ยังไม่ได้อนุญาตตำแหน่ง")

        fencesBox.removeAllViews()
        val fences = db.fences()
        if (fences.isEmpty()) fencesBox.addView(note("ยังไม่มีพื้นที่ — กด “สร้างพื้นที่ที่ตำแหน่งนี้”"))
        for (f in fences) fencesBox.addView(item((if (f.active) "◎ " else "⏸ ") + f.name.ifBlank { "พื้นที่" } + (if (f.synced) "" else "  ⏳"),
            "รัศมี ${fmtDist(f.radius)} · " + (if (f.onEnter && f.onExit) "แจ้งเข้า+ออก" else if (f.onEnter) "แจ้งเมื่อเข้า" else if (f.onExit) "แจ้งเมื่อออก" else "ไม่แจ้งเตือน") +
                (when (f.inside) { 1 -> " · อยู่ในพื้นที่"; 0 -> " · อยู่นอกพื้นที่"; else -> "" })) { fenceMenu(f) }, lp(6))
        eventsBox.removeAllViews()
        val evs = db.fenceEvents(5)
        if (evs.isNotEmpty()) {
            eventsBox.addView(label("เข้า-ออกล่าสุด"))
            for (e in evs) eventsBox.addView(note((if (e.kind == "enter") "➡ เข้า " else "⬅ ออก ") + e.name.ifBlank { "พื้นที่" } + " · " + fmtTime(e.t)))
        }

        tagsBox.removeAllViews()
        val tags = db.tags(15)
        if (tags.isEmpty()) tagsBox.addView(note("ยังไม่มีหมุด — กด “ปักหมุดตรงนี้”"))
        for (t in tags) tagsBox.addView(item("📌 " + t.name.ifBlank { "หมุด" } + (if (t.synced) "" else "  ⏳"),
            "${fmtTime(t.t)} · ${"%.5f".format(t.lat)}, ${"%.5f".format(t.lng)}") { tagMenu(t) }, lp(6))
        tripsBox.removeAllViews()
        val trips = db.trips(15)
        if (trips.isEmpty()) tripsBox.addView(note("ยังไม่มีเส้นทาง"))
        for (t in trips) tripsBox.addView(item("🛣 " + t.name + (if (t.stSynced && t.enSynced) "" else "  ⏳"),
            "${fmtTime(t.started)} · ${fmtDist(t.distance)} · ${t.points} จุด" + (if (t.ended == null) " · กำลังบันทึก" else "")) { tripMenu(t) }, lp(6))
    }

    private fun note(s: String) = TextView(this).apply { text = s; setTextColor(mut); setPadding(4.dp, 4.dp, 4.dp, 4.dp) }

    private fun item(title: String, sub: String, click: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(panel, 12, line); setPadding(14.dp, 10.dp, 14.dp, 10.dp)
        addView(TextView(context).apply { text = title; setTextColor(Color.WHITE); textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        addView(TextView(context).apply { text = sub; setTextColor(mut); textSize = 12f })
        setOnClickListener { click() }
    }

    // ---------- permissions ----------
    private fun needLocation(then: () -> Unit) {
        if (Geo.hasFix(this)) { askNotif(); then(); return }
        pending = then
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(p.toTypedArray(), 1)
    }

    private fun askNotif() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != 1) return
        val run = pending; pending = null
        if (Geo.hasFix(this)) run?.invoke() else toast("ต้องอนุญาตตำแหน่งก่อนจึงจะใช้งานได้")
        refresh()
    }

    // ---------- actions ----------
    private fun tagHere() {
        toast("กำลังหาตำแหน่ง…")
        Geo.fix(this, 12_000) { loc ->
            if (loc == null) { toast("หาตำแหน่งไม่ได้ ลองออกที่โล่งหรือเปิด GPS"); return@fix }
            tagDialog(loc.latitude, loc.longitude, loc.accuracy)
        }
    }

    private fun tagDialog(lat: Double, lng: Double, acc: Float) {
        var color = "green"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.dp, 8.dp, 20.dp, 0) }
        val name = EditText(this).apply { hint = "ชื่อหมุด เช่น บ้าน, ร้านอาหาร"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val note = EditText(this).apply { hint = "บันทึกเพิ่มเติม (ไม่บังคับ)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        box.addView(TextView(this).apply { text = "%.6f, %.6f  (±%d ม.)".format(lat, lng, acc.toInt()); setTextColor(Color.DKGRAY) })
        box.addView(name); box.addView(note)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 12.dp, 0, 0) }
        val dots = mutableMapOf<String, View>()
        fun paint() { for ((k, v) in dots) v.background = rounded(Color.parseColor(colors[k]!!), 16, if (k == color) Color.BLACK else 0).also { (it as android.graphics.drawable.GradientDrawable).setStroke(if (k == color) 3.dp else 0, Color.BLACK) } }
        for (k in colors.keys) {
            val v = View(this); dots[k] = v
            v.setOnClickListener { color = k; paint() }
            row.addView(v, LinearLayout.LayoutParams(32.dp, 32.dp).apply { rightMargin = 10.dp })
        }
        paint(); box.addView(row)
        AlertDialog.Builder(this).setTitle("ปักหมุด").setView(box)
            .setPositiveButton("บันทึก") { _, _ ->
                db.addTag(Tag(newId(), System.currentTimeMillis(), lat, lng, acc, name.text.toString().trim(), note.text.toString().trim(), color, false, false))
                refresh(); toast("บันทึกหมุดแล้ว")
                Thread { Sync.run(this); ui.post { refresh() } }.start()
            }.setNegativeButton("ยกเลิก", null).show()
    }

    private fun toggleRecord() {
        if (TrackService.recording) { TrackService.stop(this); toast("กำลังหยุด…"); ui.postDelayed({ refresh() }, 800); return }
        if (TrackService.running) { toast("หยุดเฝ้าพื้นที่ก่อน แล้วค่อยเริ่มบันทึกเส้นทาง (ระหว่างบันทึกจะเฝ้าพื้นที่ให้อยู่แล้ว)"); return }
        needLocation {
            val name = EditText(this).apply { hint = "ชื่อเส้นทาง (เว้นว่างได้)"; inputType = InputType.TYPE_CLASS_TEXT }
            val box = LinearLayout(this).apply { setPadding(20.dp, 8.dp, 20.dp, 0); addView(name, LinearLayout.LayoutParams(-1, -2)) }
            AlertDialog.Builder(this).setTitle("เริ่มบันทึกเส้นทาง")
                .setMessage("จะมีแจ้งเตือนค้างไว้ระหว่างบันทึก กด “หยุดบันทึก” ได้ทุกเมื่อ")
                .setView(box)
                .setPositiveButton("เริ่ม") { _, _ -> TrackService.start(this, name.text.toString().trim()); ui.postDelayed({ refresh() }, 800) }
                .setNegativeButton("ยกเลิก", null).show()
        }
    }

    private fun toggleFind() {
        if (TrackService.finding) { TrackService.stop(this); toast("กำลังปิด…"); ui.postDelayed({ refresh() }, 800); return }
        if (TrackService.running) { toast("หยุดการบันทึกหรือเฝ้าพื้นที่ก่อน แล้วค่อยเปิดระบบตามหาเครื่อง"); return }
        needLocation {
            AlertDialog.Builder(this).setTitle("เปิดระบบตามหาเครื่อง")
                .setMessage("เครื่องนี้จะ:\n• ส่งตำแหน่งล่าสุดและแบตเตอรี่ไปที่เซิร์ฟเวอร์ของคุณทุก ~2 นาที\n• ส่งเสียงดังเมื่อเจ้าของกด “ส่งเสียงเรียก” บนเว็บ\n• เฝ้าพื้นที่ (geofence) ให้ด้วย\n\nมีแจ้งเตือนค้างไว้ตลอด กด “ปิดระบบ” ได้ทุกเมื่อ ไม่เริ่มเองหลังรีบูต ใช้กับเครื่องของตัวเองหรือเครื่องที่เจ้าของยินยอมเท่านั้น")
                .setPositiveButton("เปิด") { _, _ -> TrackService.find(this); ui.postDelayed({ refresh() }, 800) }
                .setNegativeButton("ยกเลิก", null).show()
        }
    }

    // ---------- geofences ----------
    private fun toggleWatch() {
        if (TrackService.running && !TrackService.recording && !TrackService.finding) { TrackService.stop(this); toast("กำลังหยุด…"); ui.postDelayed({ refresh() }, 800); return }
        if (TrackService.finding) { toast("ระบบตามหาเครื่องเปิดอยู่ (เฝ้าพื้นที่ให้ด้วย) — ปิดก่อนถ้าจะเริ่มโหมดอื่น"); return }
        if (TrackService.recording) { toast("กำลังบันทึกเส้นทางอยู่ — เฝ้าพื้นที่ให้ระหว่างบันทึกแล้ว"); return }
        if (db.activeFences().isEmpty()) { toast("สร้างพื้นที่ก่อน"); return }
        needLocation {
            AlertDialog.Builder(this).setTitle("เริ่มเฝ้าพื้นที่")
                .setMessage("จะเปิด GPS และมีแจ้งเตือนค้างไว้ระหว่างเฝ้า กด “หยุดเฝ้า” ได้ทุกเมื่อ ไม่เก็บเส้นทาง จะบันทึกเฉพาะเหตุการณ์เข้า-ออกพื้นที่")
                .setPositiveButton("เริ่ม") { _, _ -> TrackService.watch(this); ui.postDelayed({ refresh() }, 800) }
                .setNegativeButton("ยกเลิก", null).show()
        }
    }

    private fun fenceHere() {
        toast("กำลังหาตำแหน่ง…")
        Geo.fix(this, 12_000) { loc ->
            if (loc == null) { toast("หาตำแหน่งไม่ได้ ลองออกที่โล่งหรือเปิด GPS"); return@fix }
            fenceDialog(null, loc.latitude, loc.longitude)
        }
    }

    /** [old] = editing an existing fence (its centre stays at [lat], [lng]); null = new fence around the current position. */
    private fun fenceDialog(old: Fence?, lat: Double, lng: Double) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.dp, 8.dp, 20.dp, 0) }
        val name = EditText(this).apply { hint = "ชื่อพื้นที่ เช่น บ้าน, ที่ทำงาน"; inputType = InputType.TYPE_CLASS_TEXT; setText(old?.name ?: "") }
        val radius = EditText(this).apply {
            hint = "รัศมี (เมตร)"; inputType = InputType.TYPE_CLASS_NUMBER
            setText((old?.radius ?: 200.0).toInt().toString())
        }
        val enter = android.widget.CheckBox(this).apply { text = "แจ้งเตือนเมื่อเข้า"; isChecked = old?.onEnter ?: true }
        val exit = android.widget.CheckBox(this).apply { text = "แจ้งเตือนเมื่อออก"; isChecked = old?.onExit ?: true }
        box.addView(TextView(this).apply { text = "ศูนย์กลาง %.6f, %.6f".format(lat, lng); setTextColor(Color.DKGRAY) })
        box.addView(name); box.addView(radius); box.addView(enter); box.addView(exit)
        box.addView(TextView(this).apply { text = "รัศมี ${FenceMonitor.MIN_RADIUS.toInt()}–${FenceMonitor.MAX_RADIUS.toInt()} ม. (GPS คลาดเคลื่อนได้ ไม่ควรเล็กเกินไป)"; setTextColor(Color.DKGRAY); textSize = 12f })
        AlertDialog.Builder(this).setTitle(if (old == null) "สร้างพื้นที่" else "แก้ไขพื้นที่").setView(box)
            .setPositiveButton("บันทึก") { _, _ ->
                val r = radius.text.toString().toDoubleOrNull()?.coerceIn(FenceMonitor.MIN_RADIUS, FenceMonitor.MAX_RADIUS) ?: 200.0
                db.saveFence(Fence(old?.id ?: newId(), name.text.toString().trim(), lat, lng, r, old?.color ?: "blue",
                    enter.isChecked, exit.isChecked, old?.active ?: true, old?.inside ?: -1, false, false))
                refresh(); toast("บันทึกพื้นที่แล้ว")
                Thread { Sync.run(this); ui.post { refresh() } }.start()
            }.setNegativeButton("ยกเลิก", null).show()
    }

    private fun fenceMenu(f: Fence) {
        AlertDialog.Builder(this).setTitle(f.name.ifBlank { "พื้นที่" })
            .setItems(arrayOf("แก้ไข", if (f.active) "ปิดการเฝ้าพื้นที่นี้" else "เปิดการเฝ้าพื้นที่นี้", "เปิดในแผนที่", "ลบพื้นที่")) { _, i ->
                when (i) {
                    0 -> fenceDialog(f, f.lat, f.lng)
                    1 -> {
                        db.saveFence(Fence(f.id, f.name, f.lat, f.lng, f.radius, f.color, f.onEnter, f.onExit, !f.active, f.inside, false, false))
                        refresh(); Thread { Sync.run(this); ui.post { refresh() } }.start()
                    }
                    2 -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${f.lat},${f.lng}?q=${f.lat},${f.lng}(${Uri.encode(f.name.ifBlank { "พื้นที่" })})")).also {
                        if (it.resolveActivity(packageManager) == null) toast("ไม่พบแอปแผนที่")
                    })
                    3 -> AlertDialog.Builder(this).setMessage("ลบพื้นที่นี้และประวัติเข้า-ออก?").setPositiveButton("ลบ") { _, _ ->
                        db.deleteFence(f.id); refresh(); Thread { Sync.run(this); ui.post { refresh() } }.start()
                    }.setNegativeButton("ยกเลิก", null).show()
                }
            }.show()
    }

    private fun tagMenu(t: Tag) {
        AlertDialog.Builder(this).setTitle(t.name.ifBlank { "หมุด" }).setItems(arrayOf("เปิดในแผนที่", "คัดลอกพิกัด", "ลบหมุด")) { _, i ->
            when (i) {
                0 -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${t.lat},${t.lng}?q=${t.lat},${t.lng}(${Uri.encode(t.name.ifBlank { "หมุด" })})")).also {
                    if (it.resolveActivity(packageManager) == null) toast("ไม่พบแอปแผนที่")
                })
                1 -> copy("${t.lat}, ${t.lng}")
                2 -> AlertDialog.Builder(this).setMessage("ลบหมุดนี้?").setPositiveButton("ลบ") { _, _ ->
                    db.deleteTag(t.id); refresh(); Thread { Sync.run(this); ui.post { refresh() } }.start()
                }.setNegativeButton("ยกเลิก", null).show()
            }
        }.show()
    }

    private fun tripMenu(t: Trip) {
        AlertDialog.Builder(this).setTitle(t.name).setItems(arrayOf("ส่งออกไฟล์ GPX", "เปลี่ยนชื่อ", "ลบเส้นทาง")) { _, i ->
            when (i) {
                0 -> {
                    val pts = db.points(t.id)
                    if (pts.isEmpty()) { toast("เส้นทางนี้ไม่มีจุด"); return@setItems }
                    val f = Gpx.write(this, t, pts)
                    val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "ส่งออก GPX"))
                }
                1 -> {
                    val e = EditText(this).apply { setText(t.name) }
                    AlertDialog.Builder(this).setTitle("ชื่อเส้นทาง").setView(LinearLayout(this).apply { setPadding(20.dp, 8.dp, 20.dp, 0); addView(e, LinearLayout.LayoutParams(-1, -2)) })
                        .setPositiveButton("บันทึก") { _, _ ->
                            val n = e.text.toString().trim()
                            if (n.isNotEmpty()) {
                                db.renameTrip(t.id, n); refresh()
                                // the server learns the new name when the trip is closed (trip/rename for already-closed trips)
                                Thread { Net.post("trip/rename", JSONObject().put("id", t.id).put("name", n)); Sync.run(this) }.start()
                            }
                        }.setNegativeButton("ยกเลิก", null).show()
                }
                2 -> {
                    if (t.ended == null && TrackService.recording) { toast("หยุดบันทึกก่อนจึงจะลบได้"); return@setItems }
                    AlertDialog.Builder(this).setMessage("ลบเส้นทางนี้?").setPositiveButton("ลบ") { _, _ ->
                        db.deleteTrip(t.id); refresh(); Thread { Sync.run(this); ui.post { refresh() } }.start()
                    }.setNegativeButton("ยกเลิก", null).show()
                }
            }
        }.show()
    }

    private fun copy(s: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("pikat", s)); toast("คัดลอกแล้ว")
    }

    private fun webLink(copyOnly: Boolean) {
        toast("กำลังสร้างลิงก์…")
        Thread {
            val r = Net.post("webtoken", JSONObject().put("label", Build.MODEL ?: "phone"))
            val url = r?.optString("url").orEmpty()
            runOnUiThread {
                if (url.isEmpty()) { toast("สร้างลิงก์ไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต"); return@runOnUiThread }
                if (copyOnly) copy(url) else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }.start()
    }

    private fun wipe() {
        AlertDialog.Builder(this).setTitle("ลบข้อมูลทั้งหมด?")
            .setMessage("ลบหมุดและเส้นทางทั้งหมดในเครื่องนี้ และบนเซิร์ฟเวอร์ (รวมของเครื่องอื่นด้วย) — กู้คืนไม่ได้")
            .setPositiveButton("ลบทั้งหมด") { _, _ ->
                if (TrackService.running) { toast("หยุดบันทึกก่อน"); return@setPositiveButton }
                Thread {
                    val ok = Net.post("wipe", JSONObject().put("confirm", "DELETE")) != null
                    if (ok) db.clearAll()
                    runOnUiThread { toast(if (ok) "ลบแล้ว" else "ลบบนเซิร์ฟเวอร์ไม่สำเร็จ (ไม่มีเน็ต?) จึงยังไม่ลบ"); refresh() }
                }.start()
            }.setNegativeButton("ยกเลิก", null).show()
    }
}
