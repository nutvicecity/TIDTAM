package com.example.ddoefinder

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** The finder app no longer does anything: no location, no network, no permissions. Just uninstall it. */
class FinderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (28 * resources.displayMetrics.density).toInt()
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0B12.toInt())
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@FinderActivity).apply {
                text = "ระบบตามหาเครื่องถูกยกเลิกแล้ว"
                textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
            addView(TextView(this@FinderActivity).apply {
                text = "แอปนี้ไม่เก็บและไม่ส่งตำแหน่งอีกต่อไป และไม่ขอสิทธิ์ใด ๆ\nถอนการติดตั้งแอปนี้ได้เลย"
                textSize = 14f; setTextColor(0xFF9A9AA6.toInt()); gravity = Gravity.CENTER
                setPadding(0, pad / 2, 0, 0)
            })
        })
    }
}
