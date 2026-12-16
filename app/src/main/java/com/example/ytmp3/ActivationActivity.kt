package com.example.ytmp3

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Lock screen of the guest app until it is activated with an invite.
 * Opened by the invite page's "เปิดใช้งาน" button (ddoe://activate?t=CODE) or by MainActivity.
 */
class ActivationActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var input: EditText
    private lateinit var nameInput: EditText
    private lateinit var button: View
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (License.isValid(this)) { openApp(); return }
        setContentView(R.layout.activity_activation)
        applyTechBackground()
        findViewById<TextView>(R.id.title).neonText()
        input = findViewById(R.id.codeInput)
        nameInput = findViewById(R.id.nameInput)
        button = findViewById(R.id.activateButton)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        button.setOnClickListener { activate(input.text.toString()) }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun handle(intent: Intent?) {
        val code = intent?.data?.getQueryParameter("t") ?: return
        // Fill the code and let the user type an optional name before activating.
        input.setText(code)
        status.setTextColor(0xFFB0B0BC.toInt())
        status.text = "ใส่ชื่อของคุณ (ไม่บังคับ) แล้วกด “เปิดใช้งาน”"
        nameInput.requestFocus()
    }

    private fun activate(code: String) {
        if (code.isBlank()) { status.text = "ใส่รหัสหรือลิงก์เชิญ"; return }
        val name = nameInput.text.toString()
        button.isEnabled = false
        progress.visibility = View.VISIBLE
        status.setTextColor(0xFFFF5370.toInt())
        status.text = ""
        worker.execute {
            val error = License.activate(this, code, name)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                button.isEnabled = true
                if (error == null) {
                    toast("เปิดใช้งานเรียบร้อย")
                    openApp()
                } else status.text = error
            }
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }
}
