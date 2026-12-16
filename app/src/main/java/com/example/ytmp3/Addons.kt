package com.example.ytmp3

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional features unlocked per device with an add-on link from the admin app.
 * Unlocks are bound to the device (not the app version): the server keeps them, the app
 * stores signed entitlements locally (checked offline) and re-syncs them on start, so they
 * survive updates and reinstalls, and disappear only when the owner revokes them.
 * The admin build always has every add-on.
 */
object Addons {

    const val SKIP_INTRO = "skip_intro"
    const val KEY_CONTROL = "key_control"
    const val MP3_CONVERT = "mp3_convert"

    val names = mapOf(
        SKIP_INTRO to "ข้ามต้นคลิป GMM Karaoke 14 วินาที",
        KEY_CONTROL to "ปรับคีย์เพลง ♭ / ♯",
        MP3_CONVERT to "แปลงวีดีโอในเครื่องเป็น MP3",
    )

    private const val PREFS = "addons"
    @Volatile private var cache: Set<String>? = null
    /** Bumped on every change of the unlock list, so a slow background sync can't overwrite a fresh redeem. */
    @Volatile private var generation = 0
    private val lock = Any()

    fun isUnlocked(context: Context, addon: String): Boolean =
        BuildConfig.IS_ADMIN || addon in unlocked(context)

    /** Add-ons with a valid signed entitlement for this device. */
    fun unlocked(context: Context): Set<String> {
        cache?.let { return it }
        val device = License.deviceId(context)
        val set = entitlements(context).flatMap { e ->
            val token = e.optString("token")
            val addons = e.optString("addons")
            val payload = e.optString("payload")
            if (payload == "addon|$token|$addons|$device" && License.verifySignature(payload, e.optString("sig")))
                addons.split(",") else emptyList()
        }.toSet()
        cache = set
        return set
    }

    private fun entitlements(context: Context): List<JSONObject> = runCatching {
        val arr = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun store(context: Context, list: List<JSONObject>) = synchronized(lock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("list", JSONArray(list).toString()).commit()
        generation++
        cache = null
    }

    private fun note(context: Context, text: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lastSync", text).apply()
    }

    /** One line for the add-on screen: when the unlocks were last checked with the server, and the result. */
    fun lastSyncInfo(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lastSync", null) ?: "ยังไม่เคยซิงก์"

    /** Blocking. Unlocks with a link/code; returns an error message or null on success. */
    fun redeem(context: Context, code: String): String? {
        val token = code.trim().substringAfterLast("/").substringAfter("t=").trim()
        if (token.length < 6) return "รหัสไม่ถูกต้อง"
        val res = try {
            Api.post(
                "/api/addon/redeem",
                JSONObject().put("t", token).put("device", License.deviceId(context))
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            )
        } catch (_: Exception) {
            return "เชื่อมต่อเซิร์ฟเวอร์ไม่ได้ ตรวจสอบอินเทอร์เน็ต"
        }
        if (res.optString("error").isNotEmpty()) return res.optString("error")
        if (!License.verifySignature(res.optString("payload"), res.optString("sig"))) return "การปลดล็อกไม่ถูกต้อง"
        synchronized(lock) {
            val list = entitlements(context).filter { it.optString("token") != res.optString("token") } + res
            store(context, list)
        }
        note(context, "ปลดล็อกเมื่อ ${java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("th")).format(java.util.Date())}")
        return null
    }

    /** Blocking. Replaces local unlocks with the server's list (restores after reinstall, drops revoked). */
    fun sync(context: Context) {
        if (BuildConfig.IS_ADMIN) return
        val started = generation
        val res = runCatching {
            Api.post("/api/addon/sync", JSONObject().put("device", License.deviceId(context)))
        }.getOrNull()
        val arr = res?.optJSONArray("entitlements")
        if (arr == null) { // offline / server error: keep what we have
            note(context, "ซิงก์ไม่สำเร็จ (${res?.optString("error")?.ifEmpty { "ไม่มีสัญญาณ" } ?: "ไม่มีสัญญาณ"})")
            return
        }
        synchronized(lock) {
            // A redeem finished while this request was in flight: its list is newer than the answer.
            if (started != generation) return
            store(context, (0 until arr.length()).map { arr.getJSONObject(it) })
        }
        note(context, "ซิงก์ล่าสุด ${java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("th")).format(java.util.Date())} · ${arr.length()} รายการ")
    }
}
