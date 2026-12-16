package com.example.ytmp3

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Guest-app activation. An invite link is bound to one device; the server returns
 * a license = ECDSA-P256 signature over "token|deviceId", checked here offline with
 * the public key baked into the build. The admin build is always licensed.
 */
object License {

    private const val PREFS = "license"

    @SuppressLint("HardwareIds")
    fun deviceId(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"

    fun isValid(context: Context): Boolean {
        if (!BuildConfig.REQUIRE_LICENSE) return true
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = p.getString("token", null) ?: return false
        val payload = p.getString("payload", null) ?: return false
        val sig = p.getString("sig", null) ?: return false
        return payload == "$token|${deviceId(context)}" && verify(payload, sig)
    }

    fun token(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", null)

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** Blocking. Activates this device with an invite code; returns an error message or null on success. */
    fun activate(context: Context, code: String, name: String = ""): String? {
        val token = code.trim().substringAfterLast("/").substringAfter("t=").trim()
        if (token.length < 6) return "รหัสไม่ถูกต้อง"
        val res = try {
            Api.post(
                "/api/activate",
                JSONObject().put("t", token).put("device", deviceId(context))
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("name", name.trim())
            )
        } catch (e: Exception) {
            return "เชื่อมต่อเซิร์ฟเวอร์ไม่ได้ ตรวจสอบอินเทอร์เน็ต"
        }
        if (res.optString("error").isNotEmpty()) return res.optString("error")
        val payload = res.optString("payload")
        val sig = res.optString("sig")
        if (!verify(payload, sig) || payload != "${res.optString("token")}|${deviceId(context)}") {
            return "การเปิดใช้งานไม่ถูกต้อง"
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("token", res.optString("token"))
            .putString("payload", payload)
            .putString("sig", sig)
            .apply()
        return null
    }

    /**
     * Blocking. Asks the server whether this license was revoked.
     * Returns false only when the server explicitly says it's invalid (offline = still valid).
     */
    fun stillValidOnline(context: Context): Boolean {
        if (!BuildConfig.REQUIRE_LICENSE) return true
        val token = token(context) ?: return false
        return try {
            Api.post("/api/check", JSONObject().put("t", token).put("device", deviceId(context)))
                .optBoolean("valid", true)
        } catch (_: Exception) {
            true
        }
    }

    /** Checks an ECDSA signature made by the invite server (licenses, add-on unlocks). */
    fun verifySignature(payload: String, sigB64: String): Boolean = verify(payload, sigB64)

    private fun verify(payload: String, sigB64: String): Boolean = try {
        val pub = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.decode(BuildConfig.LICENSE_PUBKEY, Base64.DEFAULT)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update(payload.toByteArray())
            verify(rawToDer(Base64.decode(sigB64, Base64.DEFAULT)))
        }
    } catch (_: Exception) {
        false
    }

    /** WebCrypto ECDSA signatures are raw r||s; Java expects ASN.1 DER. */
    private fun rawToDer(raw: ByteArray): ByteArray {
        require(raw.size == 64)
        fun int(b: ByteArray): ByteArray {
            var v = b.dropWhile { it == 0.toByte() }.toByteArray()
            if (v.isEmpty()) v = byteArrayOf(0)
            if (v[0] < 0) v = byteArrayOf(0) + v
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val body = int(raw.copyOfRange(0, 32)) + int(raw.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }
}

/** Tiny JSON client for the invite server. */
object Api {
    fun post(path: String, body: JSONObject, adminKey: String? = null): JSONObject =
        request("POST", path, body.toString(), adminKey)

    fun get(path: String, adminKey: String? = null): JSONObject = request("GET", path, null, adminKey)

    /**
     * Account / history calls: identifies the app (admin key, barber channel key or guest license),
     * optionally with a login session. Never throws on HTTP errors: the result carries "_status".
     */
    fun app(context: Context, path: String, body: JSONObject, bearer: String? = null): JSONObject {
        val conn = URL(BuildConfig.SERVER_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-app", BuildConfig.FLAVOR)
            when (BuildConfig.FLAVOR) {
                "admin", "personal" -> conn.setRequestProperty("x-admin-key", BuildConfig.ADMIN_KEY)
                "barber" -> conn.setRequestProperty("x-channel-key", BuildConfig.CHANNEL_KEY)
                else -> {
                    conn.setRequestProperty("x-license-token", License.token(context) ?: "")
                    conn.setRequestProperty("x-device", License.deviceId(context))
                }
            }
            bearer?.let { conn.setRequestProperty("authorization", "Bearer $it") }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "{}"
            val o = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            return o.put("_status", code)
        } finally {
            conn.disconnect()
        }
    }

    private fun request(method: String, path: String, body: String?, adminKey: String?): JSONObject {
        val conn = URL(BuildConfig.SERVER_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("content-type", "application/json")
            adminKey?.let { conn.setRequestProperty("x-admin-key", it) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "{}"
            if (code == 401) throw SecurityException("unauthorized")
            return runCatching { JSONObject(text) }.getOrElse { JSONObject().put("error", "HTTP $code") }
        } finally {
            conn.disconnect()
        }
    }
}
