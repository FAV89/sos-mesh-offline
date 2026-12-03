package com.sos.meshoffline

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Identitate anonimă Firebase (REST). Un singur cont anonim per telefon:
 * uid-ul lui e proprietarul grupurilor și autorul alarmelor/prezenței (regulile verifică `auth.uid`).
 * Apelează doar de pe fire de fundal: face cereri de rețea.
 */
object CloudAuth {
    /** Cheia Web API a proiectului Firebase (Project settings → General). Nu e secretă: protecția vine din regulile Firebase. */
    private const val API_KEY = "AIzaSyAUP8HB-FWVuJgPBU_toU2szA7WjIWnQsw"
    private const val SIGN_UP = "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key="
    private const val REFRESH = "https://securetoken.googleapis.com/v1/token?key="
    private const val PREFS = "cloud_auth"

    @Volatile private var uidValue = ""
    @Volatile private var idToken = ""
    @Volatile private var refreshToken = ""
    @Volatile private var expiresAt = 0L
    private var app: Context? = null

    /** Încarcă sesiunea salvată. Se apelează din onCreate, înainte de orice cerere. */
    fun load(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        app = ctx.applicationContext
        uidValue = p.getString("uid", "") ?: ""
        refreshToken = p.getString("refresh", "") ?: ""
    }

    /** Jeton valabil (îl reîmprospătează sau creează contul anonim când e nevoie). Gol = fără autentificare. */
    @Synchronized
    fun token(): String {
        if (API_KEY.isBlank()) return ""
        if (idToken.isNotEmpty() && System.currentTimeMillis() < expiresAt - 60_000) return idToken
        val refreshed = if (refreshToken.isNotEmpty()) {
            post(REFRESH + API_KEY, "grant_type=refresh_token&refresh_token=$refreshToken", form = true)
                ?.let { store(it, idKey = "id_token", uidKey = "user_id", refreshKey = "refresh_token", expKey = "expires_in") }
        } else null
        if (refreshed == null) {
            post(SIGN_UP + API_KEY, JSONObject().put("returnSecureToken", true).toString(), form = false)
                ?.let { store(it, idKey = "idToken", uidKey = "localId", refreshKey = "refreshToken", expKey = "expiresIn") }
        }
        return idToken
    }

    /** Uid-ul contului anonim (cere jeton întâi, ca să fie sigur populat). */
    fun uid(): String { token(); return uidValue }

    private fun store(j: JSONObject, idKey: String, uidKey: String, refreshKey: String, expKey: String): Unit? {
        val tok = j.optString(idKey)
        val uid = j.optString(uidKey)
        if (tok.isEmpty() || uid.isEmpty()) return null
        idToken = tok
        uidValue = uid
        refreshToken = j.optString(refreshKey, refreshToken)
        expiresAt = System.currentTimeMillis() + j.optString(expKey, "3600").toLong() * 1000
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putString("uid", uidValue)?.putString("refresh", refreshToken)?.apply()
        return Unit
    }

    private fun post(url: String, body: String, form: Boolean): JSONObject? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
        conn.outputStream.use { it.write(body.toByteArray()) }
        val code = conn.responseCode
        val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code in 200..299) JSONObject(txt) else null
    } catch (_: Exception) { null }
}
