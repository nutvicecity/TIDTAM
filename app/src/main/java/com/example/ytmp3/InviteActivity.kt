package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Admin only: create one-time invite links, see who activated, revoke devices. PIN-protected. */
class InviteActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var resultBox: View
    private lateinit var resultLink: TextView
    private lateinit var listStatus: TextView
    private lateinit var list: LinearLayout
    private var lastUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.IS_ADMIN) { finish(); return }
        setContentView(R.layout.activity_invite)
        applyTechBackground()

        resultBox = findViewById(R.id.resultBox)
        resultLink = findViewById(R.id.resultLink)
        listStatus = findViewById(R.id.listStatus)
        list = findViewById(R.id.inviteList)

        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        findViewById<View>(R.id.refreshButton).setOnClickListener { loadList() }
        findViewById<View>(R.id.createButton).setOnClickListener { create() }
        findViewById<View>(R.id.createAddonButton).setOnClickListener { createAddon() }
        findViewById<View>(R.id.copyButton).setOnClickListener {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("invite", lastUrl))
            toast("คัดลอกลิงก์แล้ว")
        }
        findViewById<View>(R.id.shareButton).setOnClickListener {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "ลิงก์ติดตั้ง กุซังโฆษณา (ใช้ได้ครั้งเดียว)\n$lastUrl"),
                    "แชร์ลิงก์เชิญ"
                )
            )
        }
        requirePin { loadList() }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---- PIN ---------------------------------------------------------------

    private fun requirePin(onOk: () -> Unit) {
        val prefs = getSharedPreferences("admin", Context.MODE_PRIVATE)
        val saved = prefs.getString("pin", null)
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            gravity = Gravity.CENTER
            textSize = 22f
            hint = "••••"
        }
        AlertDialog.Builder(this)
            .setTitle(if (saved == null) "ตั้ง PIN สำหรับหน้าลิงก์เชิญ (4–8 หลัก)" else "ใส่ PIN")
            .setView(LinearLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 0); addView(field) })
            .setCancelable(false)
            .setPositiveButton("ตกลง") { _, _ ->
                val pin = field.text.toString()
                when {
                    saved == null && pin.length in 4..8 -> {
                        prefs.edit().putString("pin", hash(pin)).apply()
                        onOk()
                    }
                    saved != null && hash(pin) == saved -> onOk()
                    else -> { toast("PIN ไม่ถูกต้อง"); finish() }
                }
            }
            .setNegativeButton("ยกเลิก") { _, _ -> finish() }
            .show()
    }

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("ddoe:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- invites -----------------------------------------------------------

    private fun create() {
        val hours = when (findViewById<RadioGroup>(R.id.expiryGroup).checkedRadioButtonId) {
            R.id.exp1h -> 1
            R.id.exp7d -> 24 * 7
            else -> 24
        }
        val note = findViewById<EditText>(R.id.noteInput).text.toString().trim()
        val button = findViewById<View>(R.id.createButton)
        button.isEnabled = false
        worker.execute {
            val res = runCatching {
                Api.post("/api/admin/invites", JSONObject().put("hours", hours).put("note", note), BuildConfig.ADMIN_KEY)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                button.isEnabled = true
                val url = res.getOrNull()?.optString("url").orEmpty()
                if (url.isEmpty()) {
                    toast("สร้างลิงก์ไม่สำเร็จ: ${res.exceptionOrNull()?.message ?: res.getOrNull()?.optString("error")}")
                    return@runOnUiThread
                }
                lastUrl = url
                resultLink.text = url
                resultBox.visibility = View.VISIBLE
                findViewById<EditText>(R.id.noteInput).setText("")
                loadList()
            }
        }
    }

    private fun createAddon() {
        val addons = when (findViewById<RadioGroup>(R.id.addonGroup).checkedRadioButtonId) {
            R.id.addonSkip -> Addons.SKIP_INTRO
            R.id.addonKey -> Addons.KEY_CONTROL
            R.id.addonMp3 -> Addons.MP3_CONVERT
            else -> "${Addons.SKIP_INTRO},${Addons.KEY_CONTROL},${Addons.MP3_CONVERT}"
        }
        val noteField = findViewById<EditText>(R.id.addonNote)
        val note = noteField.text.toString().trim()
        val button = findViewById<View>(R.id.createAddonButton)
        button.isEnabled = false
        worker.execute {
            val res = runCatching {
                Api.post("/api/admin/addons", JSONObject().put("addons", addons).put("hours", 24 * 7).put("note", note), BuildConfig.ADMIN_KEY)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                button.isEnabled = true
                val url = res.getOrNull()?.optString("url").orEmpty()
                if (url.isEmpty()) {
                    toast("สร้างลิงก์ไม่สำเร็จ: ${res.exceptionOrNull()?.message ?: res.getOrNull()?.optString("error")}")
                    return@runOnUiThread
                }
                noteField.setText("")
                showLink(url, "ลิงก์ส่วนเสริม (ใช้ได้ 1 เครื่อง)")
                loadList()
            }
        }
    }

    private fun showLink(url: String, title: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(url)
            .setPositiveButton("แชร์") { _, _ ->
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "ลิงก์ปลดล็อกส่วนเสริม กุซังโฆษณา (ใช้ได้เครื่องเดียว)\n$url"),
                    "แชร์ลิงก์"
                ))
            }
            .setNeutralButton("คัดลอก") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("addon", url))
                toast("คัดลอกลิงก์แล้ว")
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun loadList() {
        listStatus.visibility = View.VISIBLE
        listStatus.text = "กำลังโหลด…"
        worker.execute {
            val res = runCatching { Api.get("/api/admin/invites", BuildConfig.ADMIN_KEY) }
            val addonRes = runCatching { Api.get("/api/admin/addons", BuildConfig.ADMIN_KEY) }
            val refRes = runCatching { Api.get("/api/admin/ref/pending", BuildConfig.ADMIN_KEY) }
            val wdRes = runCatching { Api.get("/api/admin/ref/withdrawals", BuildConfig.ADMIN_KEY) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                list.removeAllViews()
                addReferralSections(refRes.getOrNull()?.optJSONArray("pending"), wdRes.getOrNull()?.optJSONArray("withdrawals"))
                val arr = res.getOrNull()?.optJSONArray("invites")
                if (arr == null) {
                    listStatus.text = "โหลดรายการไม่สำเร็จ"
                    return@runOnUiThread
                }
                listStatus.visibility = if (arr.length() == 0) View.VISIBLE else View.GONE
                listStatus.text = "ยังไม่มีลิงก์เชิญ"
                // Merge invites and add-on links, newest first.
                val rows = mutableListOf<Pair<Long, View>>()
                for (i in 0 until arr.length()) arr.getJSONObject(i).let { rows += it.optLong("created") to row(it) }
                addonRes.getOrNull()?.optJSONArray("addons")?.let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let { rows += it.optLong("created") to row(it, addon = true) }
                    if (a.length() > 0) listStatus.visibility = View.GONE
                }
                rows.sortedByDescending { it.first }.forEach { list.addView(it.second) }
            }
        }
    }

    // ---- referral approvals (main app only) -----------------------------------

    private fun header(text: String) = TextView(this).apply {
        this.text = text; setTextColor(0xFFFF8A9E.toInt()); textSize = 12f
        setPadding(4.dp, 16.dp, 0, 0)
    }

    private fun actionButton(label: String, green: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 12f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setBackgroundResource(if (green) R.drawable.bg_primary else R.drawable.bg_secondary)
        setPadding(14.dp, 0, 14.dp, 5.dp)
        setOnClickListener { isEnabled = false; onClick() }
    }

    private fun card(title: String, sub: String, vararg buttons: View): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_glass)
            elevation = 6.dp.toFloat()
            setPadding(16.dp, 12.dp, 12.dp, 12.dp)
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title; setTextColor(0xFFFFFFFF.toInt()); textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        texts.addView(TextView(this).apply { text = sub; setTextColor(0xFF7BE3A1.toInt()); textSize = 12f })
        card.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttons.forEach {
            card.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 40.dp).apply { marginStart = 6.dp })
        }
        return card.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10.dp }
        }
    }

    private fun addReferralSections(pending: org.json.JSONArray?, withdrawals: org.json.JSONArray?) {
        if (pending != null && pending.length() > 0) {
            list.addView(header("รออนุมัติเครดิตแนะนำเพื่อน (${pending.length()})"))
            for (i in 0 until pending.length()) {
                val p = pending.getJSONObject(i)
                val pays = p.getJSONArray("payouts")
                val lines = (0 until pays.length()).joinToString("  ") {
                    pays.getJSONObject(it).let { x ->
                        "ชั้น ${x.optInt("level")} ${person(x.str("name"), x.str("model"))} +${x.optInt("credits")}"
                    }
                }
                val token = p.optString("token")
                val who = person(p.str("name"), p.str("model"))
                list.addView(card(
                    "$who ใช้งานครบเงื่อนไข", lines.ifEmpty { "(ไม่มีผู้ชวน)" },
                    actionButton("ปฏิเสธ", false) { confirmRef(token, who, p, approve = false) },
                    actionButton("อนุมัติ", true) { confirmRef(token, who, p, approve = true) },
                ))
            }
        }
        if (withdrawals != null && withdrawals.length() > 0) {
            list.addView(header("คำขอถอนเครดิต (${withdrawals.length()})"))
            for (i in 0 until withdrawals.length()) {
                val w = withdrawals.getJSONObject(i)
                val id = w.optInt("id")
                list.addView(card(
                    "${person(w.str("name"), w.str("model"))} ขอถอน ${w.optInt("amount")} เครดิต", "รออนุมัติ",
                    actionButton("ปฏิเสธ", false) { decideWithdrawal(id, false) },
                    actionButton("อนุมัติ", true) { decideWithdrawal(id, true) },
                ))
            }
        }
    }

    /** "name (phone model)", or whichever of the two is known. */
    private fun person(name: String, model: String) = when {
        name.isNotBlank() && model.isNotBlank() && model != "?" -> "$name ($model)"
        name.isNotBlank() -> name
        else -> model.ifBlank { "?" }
    }

    private fun confirmRef(token: String, who: String, item: JSONObject, approve: Boolean) {
        val pays = item.getJSONArray("payouts")
        val total = (0 until pays.length()).sumOf { pays.getJSONObject(it).optInt("credits") }
        val detail = (0 until pays.length()).joinToString("\n") {
            pays.getJSONObject(it).let { x ->
                "ชั้น ${x.optInt("level")} · ${person(x.str("name"), x.str("model"))}  +${x.optInt("credits")}"
            }
        }
        // Names to compare: what the referrer called the friend vs what the friend typed.
        val label = item.str("label")
        val own = item.str("friend_name")
        val names = "ผู้ชวนตั้งชื่อว่า: ${label.ifBlank { "-" }}${if (item.optBoolean("label_auto")) " (ระบบตั้งให้)" else ""}\n" +
            "เพื่อนใส่ชื่อว่า: ${own.ifBlank { "ไม่ได้ใส่" }}"
        AlertDialog.Builder(this)
            .setTitle(if (approve) "ยืนยันอนุมัติ: $who" else "ปฏิเสธ: $who")
            .setMessage(if (approve) "$names\n\n$detail\n\nรวมที่จะจ่าย $total เครดิต" else "$names\n\nจะไม่จ่ายเครดิตให้ใครจากรายการนี้")
            .setPositiveButton(if (approve) "ยืนยันอนุมัติ" else "ปฏิเสธ") { _, _ ->
                worker.execute {
                    val res = runCatching {
                        Api.post(if (approve) "/api/admin/ref/approve" else "/api/admin/ref/reject", JSONObject().put("t", token), BuildConfig.ADMIN_KEY)
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        res.getOrNull()?.str("error")?.takeIf { it.isNotEmpty() }?.let { toast(it) }
                        loadList()
                    }
                }
            }
            .setNegativeButton("ไม่") { _, _ -> loadList() }
            .setOnCancelListener { loadList() }
            .show()
    }

    private fun decideWithdrawal(id: Int, approve: Boolean) {
        worker.execute {
            runCatching {
                Api.post("/api/admin/ref/withdrawals/decide", JSONObject().put("id", id).put("approve", approve), BuildConfig.ADMIN_KEY)
            }
            runOnUiThread { if (!isDestroyed) loadList() }
        }
    }

    private fun row(inv: JSONObject, addon: Boolean = false): View {
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale("th", "TH"))
        val state = inv.optString("state")
        val (label, color) = when (state) {
            "open" -> "รอใช้ · หมดอายุ ${fmt.format(Date(inv.optLong("expires")))}" to 0xFFB0B0BC.toInt()
            "used" -> ("เปิดใช้งานแล้ว · ${inv.str("model")}" +
                inv.str("friend_name").takeIf { it.isNotBlank() }?.let { " · ใส่ชื่อ “$it”" }.orEmpty()) to 0xFF4ADE80.toInt()
            "expired" -> "หมดอายุ" to 0xFF8A8A96.toInt()
            "revoked" -> "ยกเลิกแล้ว" to 0xFFFF5370.toInt()
            else -> state to 0xFFB0B0BC.toInt()
        }
        val note = inv.optString("note").ifEmpty { "(ไม่มีชื่อ)" } + if (addon) {
            "  ✦ " + inv.optString("addons").split(",").joinToString(" + ") {
                when (it) { Addons.SKIP_INTRO -> "ข้ามต้นคลิป"; Addons.MP3_CONVERT -> "แปลง MP3"; else -> "ปรับคีย์" }
            }
        } else ""
        val token = inv.optString("token")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_glass)
            elevation = 6.dp.toFloat()
            setPadding(16.dp, 12.dp, 12.dp, 12.dp)
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = note; setTextColor(0xFFFFFFFF.toInt()); textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        texts.addView(TextView(this).apply { text = label; setTextColor(color); textSize = 12f })
        texts.addView(TextView(this).apply {
            text = if (addon) token else "$token · ดาวน์โหลด ${inv.optInt("downloads")} ครั้ง"
            setTextColor(0xFF6E6E7A.toInt()); textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE
        })
        card.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Invite still unused but all downloads spent: let the owner reset the counter.
        if (!addon && state == "open" && inv.optInt("downloads") > 0) {
            card.addView(TextView(this).apply {
                text = "รีเซ็ตการโหลด"
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_secondary)
                setPadding(12.dp, 0, 12.dp, 5.dp)
                setOnClickListener {
                    worker.execute {
                        runCatching { Api.post("/api/admin/reset-downloads", JSONObject().put("t", token), BuildConfig.ADMIN_KEY) }
                        runOnUiThread { if (!isDestroyed) { toast("รีเซ็ตแล้ว"); loadList() } }
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 40.dp).apply { marginEnd = 8.dp })
        }

        if (state == "open" || state == "used") {
            card.addView(TextView(this).apply {
                text = "ยกเลิก"
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_secondary)
                setPadding(14.dp, 0, 14.dp, 5.dp)
                setOnClickListener { confirmRevoke(token, note, state == "used", addon) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 40.dp))
        }
        return card.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10.dp }
        }
    }

    private fun confirmRevoke(token: String, note: String, used: Boolean, addon: Boolean = false) {
        AlertDialog.Builder(this)
            .setTitle("ยกเลิกลิงก์ของ $note?")
            .setMessage(if (used) "แอปในเครื่องที่เปิดใช้งานแล้วจะถูกล็อกเมื่อเชื่อมต่ออินเทอร์เน็ตครั้งถัดไป" else "ลิงก์นี้จะใช้ไม่ได้อีก")
            .setPositiveButton("ยกเลิกลิงก์") { _, _ ->
                worker.execute {
                    runCatching {
                        Api.post(if (addon) "/api/admin/addons/revoke" else "/api/admin/revoke", JSONObject().put("t", token), BuildConfig.ADMIN_KEY)
                    }
                    runOnUiThread { if (!isDestroyed) loadList() }
                }
            }
            .setNegativeButton("ไม่", null)
            .show()
    }
}
