package com.example.ytmp3

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Search history stored on the device; mirrored to the server when signed in.
 * Suggestions: keywords searched most often first, then the most recent ones.
 */
object SearchHistory {

    class Item(val q: String, val n: Int, val t: Long)

    private const val MAX = 500
    private val lock = Any()
    private var items: MutableMap<String, Item>? = null   // normalised key -> item
    private var owner = ""                                // account that owns this history ("" = anonymous)

    private fun norm(q: String) = q.replace(Regex("\\s+"), " ").trim().lowercase().take(80)
    private fun shown(q: String) = q.replace(Regex("\\s+"), " ").trim().take(80)
    private fun file(c: Context) = File(c.filesDir, "search_history.json")

    private fun load(c: Context): MutableMap<String, Item> {
        items?.let { return it }
        val map = LinkedHashMap<String, Item>()
        runCatching {
            val o = JSONObject(file(c).readText())
            owner = o.optString("owner")
            val a = o.optJSONArray("items") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val k = norm(e.optString("q"))
                if (k.isNotEmpty()) map[k] = Item(shown(e.optString("q")), e.optInt("n", 1), e.optLong("t"))
            }
        }
        items = map
        return map
    }

    private fun save(c: Context) {
        val m = items ?: return
        val a = JSONArray()
        m.values.forEach { a.put(JSONObject().put("q", it.q).put("n", it.n).put("t", it.t)) }
        runCatching { file(c).writeText(JSONObject().put("owner", owner).put("items", a).toString()) }
    }

    private fun trim(m: MutableMap<String, Item>) {
        if (m.size <= MAX) return
        m.entries.sortedWith(compareBy({ it.value.n }, { it.value.t })).take(m.size - MAX).forEach { m.remove(it.key) }
    }

    /** Remembers a search (not for pasted links) and, when signed in, tells the server in the background. */
    fun record(c: Context, query: String) {
        val q = shown(query)
        if (q.isEmpty()) return
        synchronized(lock) {
            val m = load(c)
            val k = norm(q)
            m[k] = Item(q, (m[k]?.n ?: 0) + 1, System.currentTimeMillis())
            trim(m)
            save(c)
        }
        if (Accounts.loggedIn(c)) {
            val app = c.applicationContext
            Thread { push(app, "/api/history/add", JSONObject().put("q", q)) }.start()
        }
    }

    /** Matching entries, ranked by count then recency; entries starting with the typed text come first. */
    fun suggestions(c: Context, typed: String, limit: Int = 8): List<Item> = synchronized(lock) {
        val t = norm(typed)
        val ranked = load(c).entries.filter { t.isEmpty() || it.key.contains(t) }
            .sortedWith(compareByDescending<Map.Entry<String, Item>> { it.value.n }.thenByDescending { it.value.t })
        val starts = ranked.filter { t.isNotEmpty() && it.key.startsWith(t) }
        (starts + (ranked - starts.toSet())).take(limit).map { it.value }
    }

    fun count(c: Context) = synchronized(lock) { load(c).size }

    fun remove(c: Context, query: String) {
        synchronized(lock) { load(c).remove(norm(query)); save(c) }
        if (Accounts.loggedIn(c)) {
            val app = c.applicationContext
            Thread { push(app, "/api/history/remove", JSONObject().put("q", query)) }.start()
        }
    }

    fun clear(c: Context) {
        synchronized(lock) { load(c).clear(); save(c) }
        if (Accounts.loggedIn(c)) {
            val app = c.applicationContext
            Thread { push(app, "/api/history/clear", JSONObject()) }.start()
        }
    }

    private fun push(c: Context, path: String, body: JSONObject) {
        runCatching { Api.app(c, path, body, Accounts.token(c)) }
    }

    /**
     * Blocking. Merges this device's history into the account and replaces the local copy with the
     * result. History that belonged to a different account is dropped; anonymous history is uploaded.
     */
    fun onLogin(c: Context, username: String) {
        synchronized(lock) {
            val m = load(c)
            if (owner.isNotEmpty() && owner != username) m.clear()
            owner = username
            save(c)
        }
        sync(c)
    }

    /** Signing out removes the account's history from this device (anonymous history stays). */
    fun onLogout(c: Context) {
        synchronized(lock) {
            val m = load(c)
            if (owner.isNotEmpty()) m.clear()
            owner = ""
            save(c)
        }
    }

    /** Blocking. Uploads local history (server keeps the larger count) and adopts the server's list. */
    fun sync(c: Context) {
        val token = Accounts.token(c) ?: return
        val up = JSONArray()
        synchronized(lock) { load(c).values.forEach { up.put(JSONObject().put("q", it.q).put("n", it.n).put("t", it.t)) } }
        val r = runCatching { Api.app(c, "/api/history/merge", JSONObject().put("items", up), token) }.getOrNull() ?: return
        if (r.optInt("_status") == 401) { Accounts.sessionExpired(c); return }
        val a = r.optJSONArray("items") ?: return
        synchronized(lock) {
            val m = load(c)
            m.clear()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val k = norm(e.optString("q"))
                if (k.isNotEmpty()) m[k] = Item(shown(e.optString("q")), e.optInt("n", 1), e.optLong("t"))
            }
            save(c)
        }
    }
}
