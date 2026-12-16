package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/** Admin app: list user accounts, issue one-time password-reset codes, delete accounts. */
class AdminAccountsActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.IS_ADMIN) { finish(); return }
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

    private fun text(t: String, size: Float, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun load() {
        content.removeAllViews()
        content.addView(text("‹ กลับ", 15f, 0xFFB0B0BC.toInt()).apply { setPadding(0, 0, 0, 12.dp); setOnClickListener { finish() } })
        content.addView(text("บัญชีผู้ใช้", 22f, bold = true))
        val status = text("กำลังโหลด…", 13f, 0xFF9A9AA6.toInt())
        content.addView(status)
        worker.execute {
            val res = runCatching { Api.get("/api/admin/accounts", BuildConfig.ADMIN_KEY) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val list = res.getOrNull()?.optJSONArray("accounts")
                if (list == null) { status.text = "โหลดไม่สำเร็จ"; return@runOnUiThread }
                status.text = if (list.length() == 0) "ยังไม่มีผู้สมัคร" else "ทั้งหมด ${list.length()} บัญชี · กดเพื่อจัดการ"
                for (i in 0 until list.length()) {
                    val a = list.getJSONObject(i)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundResource(R.drawable.bg_glass)
                        setPadding(14.dp, 10.dp, 14.dp, 10.dp)
                        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8.dp }
                        setOnClickListener { manage(a) }
                    }
                    row.addView(text(a.str("name").ifEmpty { a.optString("username") } + "  @" + a.optString("username"), 15f, bold = true))
                    row.addView(text("ประวัติ ${a.optInt("history")} คำ · เข้าล่าสุด ${stamp(a.optLong("last_login"))}", 12f, 0xFF9A9AA6.toInt()))
                    content.addView(row)
                }
            }
        }
    }

    private fun stamp(ms: Long) = if (ms <= 0) "-" else java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("th")).format(java.util.Date(ms))

    private fun manage(a: JSONObject) {
        AlertDialog.Builder(this).setTitle("@" + a.optString("username"))
            .setItems(arrayOf("ออกรหัสรีเซ็ตรหัสผ่าน", "ลบบัญชี")) { _, which ->
                if (which == 0) worker.execute {
                    val r = runCatching { Api.post("/api/admin/accounts/reset-code", JSONObject().put("id", a.optString("id")), BuildConfig.ADMIN_KEY) }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        val code = r?.optString("code").orEmpty()
                        if (code.isEmpty()) toast("ไม่สำเร็จ")
                        else AlertDialog.Builder(this).setTitle("รหัสรีเซ็ต").setMessage("$code\n\nส่งให้เจ้าของบัญชี ใช้ได้ 24 ชั่วโมง ครั้งเดียว")
                            .setPositiveButton("ตกลง", null).show()
                    }
                } else AlertDialog.Builder(this).setMessage("ลบบัญชี @${a.optString("username")} และประวัติทั้งหมด?")
                    .setPositiveButton("ลบ") { _, _ ->
                        worker.execute {
                            runCatching { Api.post("/api/admin/accounts/delete", JSONObject().put("id", a.optString("id")), BuildConfig.ADMIN_KEY) }
                            runOnUiThread { if (!isDestroyed) load() }
                        }
                    }.setNegativeButton("ยกเลิก", null).show()
            }.show()
    }
}
