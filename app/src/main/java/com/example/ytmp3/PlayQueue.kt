package com.example.ytmp3

import android.content.Context

enum class Repeat { OFF, ALL, ONE }

/**
 * What plays next: the search results / playlist the user started from, in order or shuffled,
 * with repeat modes; when it runs out, related videos can be appended (autoplay).
 * Main-thread only.
 */
object PlayQueue {

    private val items = mutableListOf<Video>()
    /** Play order as indexes into [items] (identity unless shuffled). */
    private val order = mutableListOf<Int>()
    private var pos = 0
    private val played = LinkedHashSet<String>()

    var title = ""
        private set
    var shuffle = false
        private set
    var repeat = Repeat.OFF
        private set
    var autoplay = true
        private set

    fun load(context: Context) {
        val p = context.getSharedPreferences("queue", Context.MODE_PRIVATE)
        autoplay = p.getBoolean("autoplay", true)
        repeat = runCatching { Repeat.valueOf(p.getString("repeat", "OFF")!!) }.getOrDefault(Repeat.OFF)
    }

    private fun save(context: Context) {
        context.getSharedPreferences("queue", Context.MODE_PRIVATE).edit()
            .putBoolean("autoplay", autoplay).putString("repeat", repeat.name).apply()
    }

    /** Replaces the queue; [start] is an index into [list]. */
    fun set(list: List<Video>, start: Int, title: String, shuffled: Boolean = false) {
        items.clear(); items.addAll(list)
        this.title = title
        shuffle = shuffled
        rebuildOrder(start.coerceIn(0, (list.size - 1).coerceAtLeast(0)))
        played.clear()
        current()?.let { played += it.id }
    }

    private fun rebuildOrder(currentIndex: Int) {
        order.clear()
        if (items.isEmpty()) { pos = 0; return }
        if (shuffle) {
            order += currentIndex
            order += items.indices.filter { it != currentIndex }.shuffled()
        } else order += items.indices
        pos = order.indexOf(currentIndex).coerceAtLeast(0)
    }

    fun current(): Video? = order.getOrNull(pos)?.let { items.getOrNull(it) }

    fun isEmpty() = items.isEmpty()

    /** Next video without moving (null at the end unless repeat-all). */
    fun peekNext(): Video? = nextPos()?.let { items[order[it]] }

    private fun nextPos(): Int? = when {
        pos + 1 < order.size -> pos + 1
        repeat == Repeat.ALL && order.isNotEmpty() -> 0
        else -> null
    }

    fun moveNext(): Video? {
        val n = nextPos() ?: return null
        if (n == 0 && shuffle) { order.shuffle() }
        pos = n
        return current()?.also { played += it.id }
    }

    fun movePrev(): Video? {
        if (pos == 0) return null
        pos--
        return current()
    }

    /** Moves to [video] if it is the next item, otherwise appends it (related autoplay). */
    fun advanceTo(video: Video) {
        if (peekNext()?.id == video.id) { moveNext(); return }
        append(video)
        pos = order.lastIndex
        played += video.id
    }

    fun append(video: Video) {
        items += video
        order += items.lastIndex
    }

    /** Upcoming items as (order position, video), at most [max]. */
    fun upcoming(max: Int): List<Pair<Int, Video>> =
        ((pos + 1) until order.size).take(max).map { it to items[order[it]] }

    fun remaining() = (order.size - pos - 1).coerceAtLeast(0)

    fun jumpTo(orderPos: Int): Video? {
        if (orderPos !in order.indices) return null
        pos = orderPos
        return current()?.also { played += it.id }
    }

    fun wasPlayed(id: String) = id in played || items.any { it.id == id }

    fun toggleShuffle(context: Context) {
        val cur = order.getOrNull(pos) ?: return
        shuffle = !shuffle
        rebuildOrder(cur)
        save(context)
    }

    fun cycleRepeat(context: Context) {
        repeat = Repeat.entries[(repeat.ordinal + 1) % Repeat.entries.size]
        save(context)
    }

    fun toggleAutoplay(context: Context) {
        autoplay = !autoplay
        save(context)
    }
}
