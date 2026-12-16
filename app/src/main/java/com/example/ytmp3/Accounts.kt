package com.example.ytmp3

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Optional user account (username + password) that keeps the search history on the server.
 * The password never leaves the phone: it is stretched with PBKDF2-HMAC-SHA256 here and only the
 * derived key is sent (the server hashes it again). All functions are blocking: call off the UI thread.
 */
object Accounts {

    private const val PREFS = "account"
    private const val ITERATIONS = 100_000

    class Result(val ok: Boolean, val message: String = "")

    fun token(c: Context): String? = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", null)
    fun username(c: Context): String? = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("username", null)
    fun displayName(c: Context): String = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", "") ?: ""
    fun loggedIn(c: Context) = token(c) != null

    /** Same algorithm as the server tests: PBKDF2-HMAC-SHA256, 100000 rounds, 32 bytes, base64url. */
    fun deriveKey(password: String, username: String): String {
        val salt = ("ddoe-account-v1:" + username.lowercase()).toByteArray()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(), "HmacSHA256"))
        mac.update(salt)
        mac.update(byteArrayOf(0, 0, 0, 1))
        var u = mac.doFinal()
        val t = u.copyOf()
        repeat(ITERATIONS - 1) {
            u = mac.doFinal(u)
            for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
        }
        return Base64.encodeToString(t, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun checkInput(user: String, pass: String): String? = when {
        !Regex("^[A-Za-z0-9_.]{3,20}$").matches(user) -> "ชื่อผู้ใช้ 3-20 ตัว ใช้ a-z 0-9 _ . เท่านั้น"
        pass.length < 6 -> "รหัสผ่านอย่างน้อย 6 ตัวอักษร"
        else -> null
    }

    private fun call(c: Context, path: String, body: JSONObject, auth: Boolean = true): JSONObject =
        Api.app(c, path, body, if (auth) token(c) else null)

    private fun fail(r: JSONObject) = Result(false, r.optString("error").ifEmpty { "ไม่สำเร็จ (${r.optInt("_status")})" })
    private val offline = Result(false, "เชื่อมต่อเซิร์ฟเวอร์ไม่ได้ ตรวจสอบอินเทอร์เน็ต")

    private fun saveSession(c: Context, r: JSONObject) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("token", r.optString("token"))
            .putString("username", r.optString("username"))
            .putString("name", r.str("name"))
            .apply()
        SearchHistory.onLogin(c, r.optString("username"))
    }

    fun register(c: Context, user: String, pass: String, name: String): Result {
        checkInput(user, pass)?.let { return Result(false, it) }
        return try {
            val u = user.lowercase()
            val r = call(c, "/api/account/register", JSONObject().put("username", u).put("key", deriveKey(pass, u)).put("name", name.trim()), false)
            if (r.optString("token").isNotEmpty()) { saveSession(c, r); Result(true) } else fail(r)
        } catch (_: Exception) { offline }
    }

    fun login(c: Context, user: String, pass: String): Result {
        checkInput(user, pass)?.let { return Result(false, it) }
        return try {
            val u = user.lowercase()
            val r = call(c, "/api/account/login", JSONObject().put("username", u).put("key", deriveKey(pass, u)), false)
            if (r.optString("token").isNotEmpty()) { saveSession(c, r); Result(true) } else fail(r)
        } catch (_: Exception) { offline }
    }

    /** Reset with a one-time code from the admin; signs in on success. */
    fun reset(c: Context, user: String, code: String, newPass: String): Result {
        checkInput(user, newPass)?.let { return Result(false, it) }
        return try {
            val u = user.lowercase()
            val r = call(c, "/api/account/reset", JSONObject().put("username", u).put("code", code.trim()).put("key", deriveKey(newPass, u)), false)
            if (r.optString("token").isNotEmpty()) { saveSession(c, r); Result(true) } else fail(r)
        } catch (_: Exception) { offline }
    }

    fun changePassword(c: Context, oldPass: String, newPass: String): Result {
        val u = username(c) ?: return Result(false, "ยังไม่ได้เข้าสู่ระบบ")
        if (newPass.length < 6) return Result(false, "รหัสผ่านใหม่อย่างน้อย 6 ตัวอักษร")
        return try {
            val r = call(c, "/api/account/password", JSONObject().put("key", deriveKey(oldPass, u)).put("newKey", deriveKey(newPass, u)))
            if (r.optInt("_status") == 200) Result(true) else fail(r)
        } catch (_: Exception) { offline }
    }

    fun deleteAccount(c: Context, pass: String): Result {
        val u = username(c) ?: return Result(false, "ยังไม่ได้เข้าสู่ระบบ")
        return try {
            val r = call(c, "/api/account/delete", JSONObject().put("key", deriveKey(pass, u)))
            if (r.optInt("_status") == 200) { clearSession(c); Result(true) } else fail(r)
        } catch (_: Exception) { offline }
    }

    fun logout(c: Context) {
        runCatching { call(c, "/api/account/logout", JSONObject()) }
        clearSession(c)
    }

    private fun clearSession(c: Context) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        SearchHistory.onLogout(c)
    }

    /** Session rejected by the server (expired / password changed elsewhere): sign out locally, keep history. */
    fun sessionExpired(c: Context) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
