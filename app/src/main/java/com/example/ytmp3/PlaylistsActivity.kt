package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** All playlists: create, open, play, rename / delete (long press). */
class PlaylistsActivity : Activity() {

    private lateinit var mini: MiniPlayer

    override fun onStart() {
        super.onStart()
        if (::mini.isInitialized) mini.start()
    }

    override fun onStop() {
        if (::mini.isInitialized) mini.stop()
        super.onStop()
    }

    private lateinit var list: LinearLayout
    private lateinit var emptyView: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)
        mini = MiniPlayer(this)
        applyTechBackground()
        list = findViewById(R.id.list)
        emptyView = findViewById(R.id.emptyView)
        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        findViewById<View>(R.id.addButton).setOnClickListener {
            promptText("สร้าง Playlist ใหม่", "ชื่อ Playlist", "") { name ->
                val p = PlaylistStore.create(this, name)
                startActivity(Intent(this, PlaylistActivity::class.java).putExtra(PlaylistActivity.EXTRA_ID, p.id))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mini.isInitialized) mini.refreshSurface()
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val all = PlaylistStore.all(this)
        emptyView.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        (list.parent as View).visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        all.forEach { list.addView(card(it)) }
    }

    private fun card(p: Playlist): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_glass)
        elevation = 8.dp.toFloat()
        if (android.os.Build.VERSION.SDK_INT >= 28) outlineSpotShadowColor = 0xFFE53935.toInt()
        foreground = getDrawable(android.R.drawable.list_selector_background)
        setPadding(10.dp, 10.dp, 10.dp, 10.dp)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = 12.dp }

        addView(ImageView(this@PlaylistsActivity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.drawable.bg_thumb)
            clipToOutline = true
            val first = p.items.firstOrNull()
            if (first != null) ImageLoader.load(this, first.thumbnail)
            else { setImageResource(R.drawable.ic_playlist_neon); scaleType = ImageView.ScaleType.CENTER_INSIDE }
        }, LinearLayout.LayoutParams(112.dp, 63.dp))

        addView(LinearLayout(this@PlaylistsActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 0, 0)
            addView(TextView(this@PlaylistsActivity).apply {
                text = p.name; setTextColor(0xFFFFFFFF.toInt()); textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@PlaylistsActivity).apply {
                val total = p.items.sumOf { it.durationSec }
                text = "${p.items.size} คลิป" + if (total > 0) " · ${formatDuration(total)}" else ""
                setTextColor(0xFF9A9AA6.toInt()); textSize = 12f
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        addView(ImageView(this@PlaylistsActivity).apply {
            setImageResource(R.drawable.ic_play)
            setBackgroundResource(R.drawable.bg_primary)
            setPadding(10.dp, 8.dp, 10.dp, 12.dp)
            contentDescription = "เล่น"
            visibility = if (p.items.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { playPlaylist(p, 0, shuffled = false) }
        }, LinearLayout.LayoutParams(46.dp, 46.dp))

        setOnClickListener {
            startActivity(Intent(this@PlaylistsActivity, PlaylistActivity::class.java).putExtra(PlaylistActivity.EXTRA_ID, p.id))
        }
        setOnLongClickListener { manage(p); true }
    }

    private fun manage(p: Playlist) {
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setItems(arrayOf("เปลี่ยนชื่อ", "ลบ Playlist")) { _, which ->
                if (which == 0) promptText("เปลี่ยนชื่อ", "ชื่อ Playlist", p.name) { PlaylistStore.rename(this, p.id, it); refresh() }
                else confirmDelete(p)
            }
            .show()
    }

    private fun confirmDelete(p: Playlist) {
        AlertDialog.Builder(this)
            .setTitle("ลบ “${p.name}”?")
            .setMessage("คลิปที่ดาวน์โหลดไว้แล้วจะไม่ถูกลบ")
            .setPositiveButton("ลบ") { _, _ -> PlaylistStore.delete(this, p.id); refresh() }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }
}

/** Starts playing [p] from [index] in the player screen. */
fun Activity.playPlaylist(p: Playlist, index: Int, shuffled: Boolean) {
    if (p.items.isEmpty()) return
    PlayQueue.set(p.items.toList(), if (shuffled) (p.items.indices).random() else index, "Playlist: ${p.name}", shuffled)
    startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE, true))
}
