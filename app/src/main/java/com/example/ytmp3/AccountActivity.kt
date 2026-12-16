package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** Optional account: sign in / register, profile, password, and the entry to referral / invite pages. */
class AccountActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var content: LinearLayout
    private var registerMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 16.dp, 16.dp, 24.dp)
        }
        setContentView(ScrollView(this).apply { addView(content) })
        applyTechBackground()
        render()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun label(text: String, size: Float = 14f, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setBackgroundResource(if (primary) R.drawable.bg_primary else R.drawable.bg_secondary)
        setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp }
        setOnClickListener { onClick() }
    }

    private fun field(hint: String, password: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(0x80FFFFFF.toInt())
        setTextColor(0xFFFFFFFF.toInt())
        setBackgroundResource(R.drawable.bg_search)
        setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        setSingleLine()
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp }
    }

    private fun header() {
        content.removeAllViews()
        content.addView(label("‹ กลับ", 15f, 0xFFB0B0BC.toInt()).apply {
            setPadding(0, 0, 0, 12.dp); setOnClickListener { finish() }
        })
    }

    private fun render() {
        if (Accounts.loggedIn(this)) renderProfile() else renderForm()
    }

    private fun renderForm() {
        header()
        content.addView(label("บัญชีผู้ใช้", 22f, bold = true))
        content.addView(label("ไม่บังคับ — สมัครแล้วประวัติการค้นหาจะถูกเก็บไว้ และตามไปทุกเครื่องที่เข้าสู่ระบบ", 13f, 0xFF9A9AA6.toInt()).apply { setPadding(0, 6.dp, 0, 8.dp) })
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun tab(text: String, reg: Boolean) = button(text, registerMode == reg) { registerMode = reg; renderForm() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6.dp }
        }
        tabs.addView(tab("เข้าสู่ระบบ", false)); tabs.addView(tab("สมัครใหม่", true))
        content.addView(tabs)
        val user = field("ชื่อผู้ใช้ (a-z 0-9 _ .)")
        val name = field("ชื่อที่แสดง (ไม่บังคับ)")
        val pass = field("รหัสผ่าน (อย่างน้อย 6 ตัว)", true)
        content.addView(user)
        if (registerMode) content.addView(name)
        content.addView(pass)
        val status = label("", 13f, 0xFFFF5370.toInt()).apply { setPadding(0, 10.dp, 0, 0) }
        content.addView(status)
        val go = button(if (registerMode) "สมัครและเข้าสู่ระบบ" else "เข้าสู่ระบบ", true) {}
        go.setOnClickListener {
            go.isEnabled = false
            status.setTextColor(0xFFB0B0BC.toInt()); status.text = "กำลังดำเนินการ… (คำนวณรหัสผ่านสักครู่)"
            val u = user.text.toString().trim(); val p = pass.text.toString(); val n = name.text.toString()
            worker.execute {
                val r = if (registerMode) Accounts.register(this, u, p, n) else Accounts.login(this, u, p)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    go.isEnabled = true
                    if (r.ok) { toast(if (registerMode) "สมัครเรียบร้อย" else "เข้าสู่ระบบแล้ว"); render() }
                    else { status.setTextColor(0xFFFF5370.toInt()); status.text = r.message }
                }
            }
        }
        content.addView(go)
        if (!registerMode) content.addView(label("ลืมรหัสผ่าน?", 13f, 0xFFFF8A65.toInt()).apply {
            gravity = Gravity.CENTER; setPadding(0, 16.dp, 0, 0); setOnClickListener { forgot(user.text.toString()) }
        })
        extraLinks()
    }

    private fun forgot(prefill: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24.dp, 8.dp, 24.dp, 0) }
        box.addView(label("ขอรหัสรีเซ็ตจากผู้ดูแลระบบ (ใช้ได้ 24 ชั่วโมง) แล้วใส่ที่นี่", 12f, 0xFF666666.toInt()))
        val u = field("ชื่อผู้ใช้").apply { setText(prefill); setTextColor(0xFF000000.toInt()) }
        val code = field("รหัสรีเซ็ต").apply { setTextColor(0xFF000000.toInt()) }
        val p = field("รหัสผ่านใหม่", true).apply { setTextColor(0xFF000000.toInt()) }
        box.addView(u); box.addView(code); box.addView(p)
        AlertDialog.Builder(this).setTitle("รีเซ็ตรหัสผ่าน").setView(box)
            .setPositiveButton("ตั้งรหัสผ่านใหม่") { _, _ ->
                val a = u.text.toString().trim(); val b = code.text.toString(); val c = p.text.toString()
                toast("กำลังดำเนินการ…")
                worker.execute {
                    val r = Accounts.reset(this, a, b, c)
                    runOnUiThread { if (!isDestroyed) { if (r.ok) { toast("ตั้งรหัสผ่านใหม่แล้ว"); render() } else toast(r.message) } }
                }
            }.setNegativeButton("ยกเลิก", null).show()
    }

    private fun renderProfile() {
        header()
        val name = Accounts.displayName(this).ifEmpty { Accounts.username(this) ?: "" }
        content.addView(label(name, 22f, bold = true))
        content.addView(label("@${Accounts.username(this)} · ประวัติการค้นหา ${SearchHistory.count(this)} คำ", 13f, 0xFF9A9AA6.toInt()).apply { setPadding(0, 4.dp, 0, 4.dp) })
        content.addView(label("คำที่ค้นหาบ่อยจะขึ้นมาเป็นอันดับแรกเมื่อกดช่องค้นหา", 12f, 0xFF9A9AA6.toInt()))
        extraLinks()
        content.addView(button("เปลี่ยนรหัสผ่าน", false) { changePassword() })
        content.addView(button("ล้างประวัติการค้นหา", false) {
            AlertDialog.Builder(this).setMessage("ล้างประวัติการค้นหาทั้งหมด?")
                .setPositiveButton("ล้าง") { _, _ -> SearchHistory.clear(this); toast("ล้างแล้ว"); render() }
                .setNegativeButton("ยกเลิก", null).show()
        })
        content.addView(button("ออกจากระบบ", false) {
            worker.execute { Accounts.logout(this); runOnUiThread { if (!isDestroyed) { toast("ออกจากระบบแล้ว"); render() } } }
        })
        content.addView(button("ลบบัญชี", false) { deleteAccount() }.apply { setTextColor(0xFFFF5370.toInt()) })
    }

    private fun extraLinks() {
        if (BuildConfig.IS_ADMIN) {
            content.addView(button("ลิงก์เชิญ / อนุมัติ", false) { startActivity(Intent(this, InviteActivity::class.java)) })
            content.addView(button("จัดการบัญชีผู้ใช้", false) { startActivity(Intent(this, AdminAccountsActivity::class.java)) })
        } else if (BuildConfig.REQUIRE_LICENSE) {
            content.addView(button("ชวนเพื่อน / เครดิต", false) { startActivity(Intent(this, ReferralActivity::class.java)) })
        }
    }

    private fun changePassword() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24.dp, 8.dp, 24.dp, 0) }
        val old = field("รหัสผ่านเดิม", true).apply { setTextColor(0xFF000000.toInt()) }
        val new = field("รหัสผ่านใหม่ (อย่างน้อย 6 ตัว)", true).apply { setTextColor(0xFF000000.toInt()) }
        box.addView(old); box.addView(new)
        AlertDialog.Builder(this).setTitle("เปลี่ยนรหัสผ่าน").setView(box)
            .setPositiveButton("เปลี่ยน") { _, _ ->
                val o = old.text.toString(); val n = new.text.toString()
                toast("กำลังดำเนินการ…")
                worker.execute {
                    val r = Accounts.changePassword(this, o, n)
                    runOnUiThread { if (!isDestroyed) toast(if (r.ok) "เปลี่ยนรหัสผ่านแล้ว" else r.message) }
                }
            }.setNegativeButton("ยกเลิก", null).show()
    }

    private fun deleteAccount() {
        val pass = field("รหัสผ่าน", true).apply { setTextColor(0xFF000000.toInt()) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24.dp, 8.dp, 24.dp, 0); addView(pass) }
        AlertDialog.Builder(this).setTitle("ลบบัญชีถาวร").setMessage("บัญชีและประวัติการค้นหาบนเซิร์ฟเวอร์จะถูกลบ ใส่รหัสผ่านเพื่อยืนยัน").setView(box)
            .setPositiveButton("ลบ") { _, _ ->
                val p = pass.text.toString()
                worker.execute {
                    val r = Accounts.deleteAccount(this, p)
                    runOnUiThread { if (!isDestroyed) { toast(if (r.ok) "ลบบัญชีแล้ว" else r.message); render() } }
                }
            }.setNegativeButton("ยกเลิก", null).show()
    }
}
