package com.example.pikat

import android.app.Activity
import android.content.res.Resources
import android.graphics.drawable.GradientDrawable
import android.widget.Toast

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()

fun rounded(fill: Int, radiusDp: Int, stroke: Int = 0) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = radiusDp.dp.toFloat()
    if (stroke != 0) setStroke(1.dp, stroke)
}

fun Activity.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

fun fmtDist(m: Double): String = if (m >= 1000) "%.2f กม.".format(m / 1000) else "${m.toInt()} ม."

fun fmtTime(t: Long): String =
    java.text.SimpleDateFormat("d MMM yy HH:mm", java.util.Locale("th", "TH")).format(java.util.Date(t))
