package com.example.ytmp3

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** One playlist: play all / shuffle / download all, reorder by dragging, swipe to remove. */
class PlaylistActivity : Activity() {

    private lateinit var mini: MiniPlayer

    override fun onStart() {
        super.onStart()
        if (::mini.isInitialized) mini.start()
    }

    override fun onResume() {
        super.onResume()
        if (::mini.isInitialized) mini.refreshSurface()
    }

    override fun onStop() {
        if (::mini.isInitialized) mini.stop()
        super.onStop()
    }

    private var playlistId = 0L
    private val playlist get() = PlaylistStore.get(this, playlistId)
    private val adapter = ItemsAdapter()
    private lateinit var touchHelper: ItemTouchHelper
    private lateinit var nameView: TextView
    private lateinit var countLabel: TextView
    private lateinit var emptyText: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playlistId = intent.getLongExtra(EXTRA_ID, 0L)
        if (playlist == null) { finish(); return }
        setContentView(R.layout.activity_playlist)
        mini = MiniPlayer(this)
        applyTechBackground()
        nameView = findViewById(R.id.nameView)
        countLabel = findViewById(R.id.countLabel)
        emptyText = findViewById(R.id.emptyText)

        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        findViewById<View>(R.id.titleBox).setOnClickListener {
            promptText("เปลี่ยนชื่อ", "ชื่อ Playlist", playlist?.name ?: "") {
                PlaylistStore.rename(this, playlistId, it); refreshHeader()
            }
        }
        findViewById<View>(R.id.deleteButton).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("ลบ “${playlist?.name}”?")
                .setMessage("คลิปที่ดาวน์โหลดไว้แล้วจะไม่ถูกลบ")
                .setPositiveButton("ลบ") { _, _ -> PlaylistStore.delete(this, playlistId); finish() }
                .setNegativeButton("ยกเลิก", null)
                .show()
        }
        findViewById<View>(R.id.playAllButton).setOnClickListener { playlist?.let { playPlaylist(it, 0, false) } }
        findViewById<View>(R.id.shuffleAllButton).setOnClickListener { playlist?.let { playPlaylist(it, 0, true) } }
        findViewById<View>(R.id.downloadAllButton).setOnClickListener {
            playlist?.let { showDownloadSheet(it.items.toList(), it.name) }
        }

        val rv = findViewById<RecyclerView>(R.id.list)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun isLongPressDragEnabled() = false

            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                PlaylistStore.move(this@PlaylistActivity, playlistId, a, b)
                adapter.notifyItemMoved(a, b)
                return true
            }

            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
                val i = holder.bindingAdapterPosition
                if (i < 0) return
                val title = playlist?.items?.getOrNull(i)?.title
                PlaylistStore.remove(this@PlaylistActivity, playlistId, i)
                adapter.notifyItemRemoved(i)
                refreshHeader()
                toast("ลบ “${title ?: ""}” ออกแล้ว")
            }

            override fun clearView(rv: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(rv, holder)
                adapter.notifyDataSetChanged() // renumber
            }
        })
        touchHelper.attachToRecyclerView(rv)
        refreshHeader()
    }

    private fun refreshHeader() {
        val p = playlist ?: return
        nameView.text = p.name
        val total = p.items.sumOf { it.durationSec }
        countLabel.text = "PLAYLIST · ${p.items.size} คลิป" + if (total > 0) " · ${formatDuration(total)}" else ""
        emptyText.visibility = if (p.items.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class ItemsAdapter : RecyclerView.Adapter<ItemsAdapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val number: TextView = v.findViewById(R.id.number)
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val title: TextView = v.findViewById(R.id.title)
            val meta: TextView = v.findViewById(R.id.meta)
            val handle: View = v.findViewById(R.id.dragHandle)
        }

        override fun getItemCount() = playlist?.items?.size ?: 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(R.layout.item_playlist_video, parent, false))

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(h: Holder, position: Int) {
            val v = playlist?.items?.getOrNull(position) ?: return
            h.number.text = "${position + 1}"
            ImageLoader.load(h.thumb, v.thumbnail)
            h.title.text = v.title
            h.meta.text = listOf(v.channel, formatDuration(v.durationSec)).filter { it.isNotEmpty() }.joinToString(" · ")
            h.itemView.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i >= 0) playlist?.let { playPlaylist(it, i, shuffled = false) }
            }
            h.handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(h)
                false
            }
        }
    }

    companion object {
        const val EXTRA_ID = "playlist_id"
    }
}
