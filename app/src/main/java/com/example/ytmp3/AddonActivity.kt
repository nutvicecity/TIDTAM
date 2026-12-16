package com.example.ytmp3

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Shows which add-ons this device has and unlocks new ones with a code / link.
 * Opened by the add-on page's button (ddoe://addon?t=CODE) or from the Downloads screen.
 */
class AddonActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var input: EditText
    private lateinit var button: View
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_addon)
        applyTechBackground()
        input = findViewById(R.id.codeInput)
        button = findViewById(R.id.unlockButton)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        list = findViewById(R.id.addonList)
        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        button.setOnClickListener { redeem(input.text.toString()) }
        renderList()
        handle(intent)
        // Pull the latest unlocks for this device (restores after reinstall).
        worker.execute { Addons.sync(this); runOnUiThread { if (!isDestroyed) renderList() } }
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
        input.setText(code)
        redeem(code)
    }

    private fun renderList() {
        list.removeAllViews()
        list.addView(TextView(this).apply {
            text = "ส่วนเสริมของเครื่องนี้"
            setTextColor(0xFFFF8A9E.toInt()); textSize = 12f; letterSpacing = 0.08f
        })
        val unlocked = Addons.unlocked(this)
        Addons.names.forEach { (id, name) ->
            val on = BuildConfig.IS_ADMIN || id in unlocked
            list.addView(TextView(this).apply {
                text = (if (on) "✓  " else "🔒  ") + name
                setTextColor(if (on) 0xFF4ADE80.toInt() else 0xFF9A9AA6.toInt())
                textSize = 15f
                setPadding(0, 10.dp, 0, 0)
            })
        }
        list.addView(diagnostics())
    }

    private fun diagnostics(): TextView = TextView(this).apply {
        val id = License.deviceId(this@AddonActivity)
        text = "รหัสเครื่อง ${id.take(6)}… · ${Addons.lastSyncInfo(this@AddonActivity)}"
        setTextColor(0xFF6E6E7A.toInt()); textSize = 11f
        setPadding(0, 16.dp, 0, 0)
    }

    private fun redeem(code: String) {
        if (code.isBlank()) { status.setTextColor(0xFFFF5370.toInt()); status.text = "ใส่รหัสหรือลิงก์ส่วนเสริม"; return }
        button.isEnabled = false
        progress.visibility = View.VISIBLE
        status.text = ""
        worker.execute {
            val error = Addons.redeem(this, code)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                button.isEnabled = true
                if (error == null) {
                    status.setTextColor(0xFF4ADE80.toInt())
                    status.text = "ปลดล็อกเรียบร้อย"
                    input.setText("")
                    renderList()
                } else {
                    status.setTextColor(0xFFFF5370.toInt())
                    status.text = error
                }
            }
        }
    }
}
