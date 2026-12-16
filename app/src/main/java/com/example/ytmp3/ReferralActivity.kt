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
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Guest app: invite friends and see credits. Credits are only ever granted by the main app
 * approving a referral; this screen just creates links, shows status and requests withdrawals.
 */
class ReferralActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var content: LinearLayout
    private var available = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.IS_ADMIN || !BuildConfig.REQUIRE_LICENSE) { finish(); return }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 16.dp, 16.dp, 24.dp)
        }
        setContentView(ScrollView(this).apply { addView(content) })
        applyTechBackground()
        load()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun body() = JSONObject().put("t", License.token(this)).put("device", License.deviceId(this))

    private fun label(text: String, size: Float = 14f, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun button(text: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 14f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setBackgroundResource(if (primary) R.drawable.bg_primary else R.drawable.bg_secondary)
        setPadding(18.dp, 0, 18.dp, 5.dp)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 48.dp).apply { topMargin = 12.dp }
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_glass)
        elevation = 6.dp.toFloat()
        setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        views.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 10.dp }
    }

    private fun load() {
        content.removeAllViews()
        content.addView(label("กำลังโหลด…", color = 0xFFB0B0BC.toInt()))
        worker.execute {
            val res = runCatching { Api.post("/api/ref/me", body()) }.getOrNull()
            runOnUiThread { if (!isDestroyed) render(res) }
        }
    }

    private fun render(res: JSONObject?) {
        content.removeAllViews()
        content.addView(TextView(this).apply {
            text = "← ชวนเพื่อน"; textSize = 20f; setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setOnClickListener { finish() }
        })
        if (res == null || res.has("error")) {
            content.addView(label(res?.str("error").orEmpty().ifEmpty { "โหลดไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต" }, color = 0xFFFF5370.toInt()))
            content.addView(button("ลองใหม่", false) { load() })
            return
        }
        available = res.optInt("available")
        val lv = res.optJSONArray("levels")
        content.addView(card(
            label("เครดิตคงเหลือ", 12f, 0xFFFF8A9E.toInt()),
            label("$available", 32f, bold = true),
            label(
                "ชวนเพื่อนได้ +${lv?.optInt(0)} · เพื่อนของเพื่อน +${lv?.optInt(1)} · ถัดไปอีกชั้น +${lv?.optInt(2)}\n" +
                    "นับเมื่อเพื่อนใช้แอปครบ 2 วัน และผ่านการอนุมัติ",
                12f, 0xFFB0B0BC.toInt()
            ),
            button("ถอนเครดิต", true) { withdraw() },
        ))
        content.addView(button("สร้างลิงก์ชวนเพื่อน", true) { createLink() })

        val friends = res.optJSONArray("friends")
        content.addView(label("เพื่อนที่ชวน", 12f, 0xFFFF8A9E.toInt()).apply { setPadding(4.dp, 18.dp, 0, 0) })
        if (friends == null || friends.length() == 0) {
            content.addView(label("ยังไม่มี", 13f, 0xFF7A7A86.toInt()))
        } else {
            content.addView(label("แตะรายการที่รอติดตั้งเพื่อแชร์ลิงก์อีกครั้ง หรือยกเลิกลิงก์", 11f, 0xFF7A7A86.toInt()).apply { setPadding(4.dp, 2.dp, 0, 4.dp) })
            for (i in 0 until friends.length()) {
                val f = friends.getJSONObject(i)
                val name = f.str("name").ifBlank { "เพื่อน" }
                val phone = f.str("phone")
                val expired = f.optBoolean("expired")
                val state = f.optString("state")
                val (text, color) = when (state) {
                    "waiting" -> if (expired) "ลิงก์หมดอายุ" to 0xFF7A7A86.toInt() else "รอเพื่อนติดตั้ง" to 0xFFB0B0BC.toInt()
                    "using" -> "กำลังใช้งาน (ต้องครบ 2 วัน)" to 0xFFB0B0BC.toInt()
                    "review" -> "รอแอดมินอนุมัติ" to 0xFFFFC107.toInt()
                    "approved" -> "สำเร็จ" to 0xFF4ADE80.toInt()
                    else -> "ไม่ผ่าน" to 0xFFFF5370.toInt()
                }
                val row = card(
                    label(name, 14f, bold = true),
                    label(listOf(phone, text).filter { it.isNotBlank() }.joinToString(" · "), 12f, color),
                )
                val url = f.str("url")
                if (state == "waiting" && url.isNotEmpty()) row.setOnClickListener { linkOptions(f.str("token"), url, name) }
                content.addView(row)
            }
        }

        val ledger = res.optJSONArray("ledger")
        if (ledger != null && ledger.length() > 0) {
            content.addView(label("ประวัติเครดิต", 12f, 0xFFFF8A9E.toInt()).apply { setPadding(4.dp, 18.dp, 0, 0) })
            for (i in 0 until ledger.length()) {
                val e = ledger.getJSONObject(i)
                val who = if (e.optInt("level") == 1) "เพื่อนที่ชวนตรง" else "ชั้น ${e.optInt("level")}"
                content.addView(label("+${e.optInt("delta")}  $who", 13f, 0xFF4ADE80.toInt()).apply { setPadding(4.dp, 4.dp, 0, 0) })
            }
        }
        val wds = res.optJSONArray("withdrawals")
        if (wds != null && wds.length() > 0) {
            content.addView(label("คำขอถอน", 12f, 0xFFFF8A9E.toInt()).apply { setPadding(4.dp, 18.dp, 0, 0) })
            for (i in 0 until wds.length()) {
                val w = wds.getJSONObject(i)
                val st = when (w.optString("status")) { "approved" -> "อนุมัติแล้ว"; "rejected" -> "ปฏิเสธ"; else -> "รออนุมัติ" }
                content.addView(label("−${w.optInt("amount")}  $st", 13f, 0xFFB0B0BC.toInt()).apply { setPadding(4.dp, 4.dp, 0, 0) })
            }
        }
    }

    /** Asks for an optional name for the friend (empty = the server picks a random name). */
    private fun createLink() {
        val field = EditText(this).apply {
            hint = "ชื่อเพื่อน (ไม่บังคับ)"
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(30))
        }
        AlertDialog.Builder(this)
            .setTitle("สร้างลิงก์ชวนเพื่อน")
            .setMessage("ใส่ชื่อไว้จำว่าลิงก์นี้ส่งให้ใคร ถ้าไม่ใส่ ระบบจะตั้งชื่อให้เอง")
            .setView(LinearLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 0); addView(field, LinearLayout.LayoutParams(-1, -2)) })
            .setPositiveButton("สร้างลิงก์") { _, _ -> requestLink(field.text.toString().trim()) }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun requestLink(label: String) {
        worker.execute {
            val res = runCatching { Api.post("/api/ref/invite", body().put("label", label)) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val url = res?.str("url").orEmpty()
                if (url.isEmpty()) {
                    toast(res?.str("error").orEmpty().ifEmpty { "สร้างลิงก์ไม่สำเร็จ" })
                    return@runOnUiThread
                }
                showLink(url, res?.str("label").orEmpty())
            }
        }
    }

    private fun showLink(url: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle("ลิงก์สำหรับ ${name.ifBlank { "เพื่อน" }} (ใช้ได้ 1 คน · 7 วัน)")
            .setMessage(url)
            .setPositiveButton("แชร์") { _, _ -> shareLink(url) }
            .setNeutralButton("คัดลอก") { _, _ -> copyLink(url) }
            .setNegativeButton("ปิด", null)
            .setOnDismissListener { load() }
            .show()
    }

    private fun shareLink(url: String) {
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "ลองใช้ กุซังโฆษณา ติดตั้งผ่านลิงก์นี้ (ใช้ได้คนเดียว)\n$url"),
            "แชร์ลิงก์"
        ))
    }

    private fun copyLink(url: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("invite", url))
        toast("คัดลอกลิงก์แล้ว")
    }

    /** Menu of a link nobody has used yet: share again, copy, or cancel. */
    private fun linkOptions(token: String, url: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("แชร์ลิงก์", "คัดลอกลิงก์", "ยกเลิกลิงก์")) { _, which ->
                when (which) {
                    0 -> shareLink(url)
                    1 -> copyLink(url)
                    else -> AlertDialog.Builder(this)
                        .setTitle("ยกเลิกลิงก์ของ $name?")
                        .setMessage("คนที่มีลิงก์นี้จะติดตั้งไม่ได้อีก")
                        .setPositiveButton("ยกเลิกลิงก์") { _, _ -> revokeLink(token) }
                        .setNegativeButton("ไม่", null)
                        .show()
                }
            }
            .show()
    }

    private fun revokeLink(token: String) {
        worker.execute {
            val res = runCatching { Api.post("/api/ref/revoke", body().put("link", token)) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val err = res?.str("error").orEmpty()
                toast(if (res == null) "ยกเลิกไม่สำเร็จ" else if (err.isNotEmpty()) err else "ยกเลิกลิงก์แล้ว")
                load()
            }
        }
    }

    private fun withdraw() {
        if (available < 1) { toast("ยังไม่มีเครดิตให้ถอน"); return }
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setText("$available")
        }
        AlertDialog.Builder(this)
            .setTitle("ถอนเครดิต (สูงสุด $available)")
            .setView(LinearLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 0); addView(field) })
            .setPositiveButton("ส่งคำขอ") { _, _ ->
                val amount = field.text.toString().toIntOrNull() ?: 0
                worker.execute {
                    val res = runCatching { Api.post("/api/ref/withdraw", body().put("amount", amount)) }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        val err = res?.str("error").orEmpty()
                        toast(if (res == null) "ส่งไม่สำเร็จ" else if (err.isNotEmpty()) err else "ส่งคำขอแล้ว รอแอดมินอนุมัติ")
                        load()
                    }
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }
}
