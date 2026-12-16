package com.example.ytmp3

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** Music files that are on this phone (MediaStore): search, tap to play from there, or shuffle everything. */
class LocalMusicActivity : Activity() {

    private val all = ArrayList<Video>()
    private var shown: List<Video> = emptyList()
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var actions: View
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val row = (convert as? LinearLayout) ?: LinearLayout(this@LocalMusicActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp, 10.dp, 16.dp, 10.dp)
                addView(TextView(context).apply { id = 1; setTextColor(Color.WHITE); textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(context).apply { id = 2; setTextColor(0xFF9A9AA6.toInt()); textSize = 12f; maxLines = 1 })
            }
            val v = shown[i]
            row.findViewById<TextView>(1).text = v.title
            row.findViewById<TextView>(2).text = listOf(v.channel, formatDuration(v.durationSec)).filter { it.isNotEmpty() }.joinToString(" · ")
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTechBackground()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12.dp, 0, 0) }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(8.dp, 0, 16.dp, 0) }
        top.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(12.dp, 0, 12.dp, 4.dp)
            setOnClickListener { finish() }
        })
        top.addView(TextView(this).apply { text = "เพลงในเครื่อง"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top)

        search = EditText(this).apply {
            hint = "ค้นหาชื่อเพลง / ศิลปิน"; setHintTextColor(0xFF6E6E7A.toInt()); setTextColor(Color.WHITE); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT; maxLines = 1
            background = rounded(0x33FFFFFF, 12); setPadding(14.dp, 10.dp, 14.dp, 10.dp)
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 10.dp, 16.dp, 6.dp) })

        val act = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(16.dp, 4.dp, 16.dp, 4.dp) }
        act.addView(actionButton("▶ เล่นทั้งหมด") { play(0, false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6.dp })
        act.addView(actionButton("🔀 สุ่มเล่น") { play(0, true) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 6.dp })
        actions = act
        root.addView(act)

        status = TextView(this).apply { setTextColor(0xFF9A9AA6.toInt()); textSize = 14f; gravity = Gravity.CENTER; setPadding(24.dp, 24.dp, 24.dp, 24.dp) }
        root.addView(status)

        list = ListView(this).apply {
            divider = null; adapter = this@LocalMusicActivity.adapter
            setOnItemClickListener { _, _, i, _ -> play(i, false) }
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, 12.dp, 0, ins.systemWindowInsetBottom); ins }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { filter() }
            override fun afterTextChanged(s: Editable?) {}
        })
        ensureAccess()
    }

    private fun rounded(color: Int, radiusDp: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp.dp.toFloat()
    }

    private fun actionButton(text: String, click: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setTextColor(Color.WHITE); textSize = 14f
        background = rounded(0xFFE53935.toInt(), 12); setOnClickListener { click() }
    }

    private val permission get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun ensureAccess() {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) { scan(); return }
        status.text = "ต้องอนุญาตให้อ่านไฟล์เพลงในเครื่องก่อน"
        status.visibility = View.VISIBLE; actions.visibility = View.GONE
        requestPermissions(arrayOf(permission), 7)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != 7) return
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) scan()
        else status.text = "ไม่ได้รับอนุญาต — เปิดสิทธิ์ “เพลงและเสียง” ให้แอปในการตั้งค่าของเครื่อง แล้วกลับมาใหม่"
    }

    private fun scan() {
        status.text = "กำลังค้นหาเพลงในเครื่อง…"; status.visibility = View.VISIBLE
        Thread {
            val found = ArrayList<Video>()
            runCatching {
                val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val cols = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION)
                contentResolver.query(uri, cols, "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 10000", null,
                    "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val artist = c.getString(2)?.takeIf { it != "<unknown>" } ?: ""
                        found += Video("dev:$id", c.getString(1) ?: "ไม่มีชื่อ", artist, c.getLong(3) / 1000, 0,
                            ContentUris.withAppendedId(uri, id).toString())
                    }
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                all.clear(); all.addAll(found)
                filter()
            }
        }.start()
    }

    private fun filter() {
        val q = search.text.toString().trim().lowercase()
        shown = if (q.isEmpty()) all else all.filter { it.title.lowercase().contains(q) || it.channel.lowercase().contains(q) }
        adapter.notifyDataSetChanged()
        actions.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        status.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        if (shown.isEmpty()) status.text = if (all.isEmpty()) "ไม่พบไฟล์เพลงในเครื่อง" else "ไม่พบเพลงที่ค้นหา"
    }

    private fun play(index: Int, shuffled: Boolean) {
        if (shown.isEmpty()) return
        PlayQueue.set(shown.toList(), if (shuffled) shown.indices.random() else index, "เพลงในเครื่อง", shuffled)
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE, true))
    }
}
