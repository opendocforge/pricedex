package fr.pepite.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.pricedex_ffi.PriceDexEngine
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CloudSession(
    val serverUrl: String = CloudSyncClient.DEFAULT_SERVER_URL,
    val email: String? = null,
    val bearerToken: String? = null,
    val lastSyncLabel: String? = null
) {
    val isLoggedIn: Boolean get() = !bearerToken.isNullOrBlank() && !email.isNullOrBlank()
}

data class CloudSyncOutcome(
    val ok: Boolean,
    val message: String,
    val session: CloudSession,
    val mergedLocal: Int = 0,
    val totalCloud: Int = 0
)

object CloudSyncClient {
    const val DEFAULT_SERVER_URL = "https://pricedex-api-1iqs.onrender.com"
    private const val PREFS_NAME = "pricedex_cloud_sync"
    private const val KEY_URL = "server_url"
    private const val KEY_EMAIL = "email"
    private const val KEY_TOKEN = "bearer_token"
    private const val KEY_LAST_SYNC = "last_sync"

    // Render Free peut mettre ~45s à sortir de veille : timeouts adaptés.
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 65_000

    fun loadSession(context: Context): CloudSession {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return CloudSession(
            serverUrl = prefs.getString(KEY_URL, DEFAULT_SERVER_URL)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_SERVER_URL,
            email = prefs.getString(KEY_EMAIL, null),
            bearerToken = prefs.getString(KEY_TOKEN, null),
            lastSyncLabel = prefs.getString(KEY_LAST_SYNC, null)
        )
    }

    fun saveSession(context: Context, session: CloudSession) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_URL, session.serverUrl.trim().trimEnd('/'))
            .putString(KEY_EMAIL, session.email)
            .putString(KEY_TOKEN, session.bearerToken)
            .putString(KEY_LAST_SYNC, session.lastSyncLabel)
            .apply()
    }

    fun logout(context: Context, current: CloudSession): CloudSession {
        val cleared = current.copy(email = null, bearerToken = null, lastSyncLabel = null)
        saveSession(context, cleared)
        return cleared
    }

    /** Révoque le jeton de session sur le serveur. Les erreurs sont ignorées : la déconnexion locale suffit. */
    suspend fun revokeRemote(session: CloudSession) = withContext(Dispatchers.IO) {
        val token = session.bearerToken ?: return@withContext
        runCatching {
            postJson("${session.serverUrl.trim().trimEnd('/')}/api/v1/auth/logout", "{}", bearerToken = token)
        }
    }

    /**
     * Supprime le compte, sa collection en ligne et toutes ses sessions sur le serveur.
     * Renvoie le code HTTP, ou null si le serveur est injoignable.
     */
    suspend fun deleteRemoteAccount(session: CloudSession): Int? = withContext(Dispatchers.IO) {
        val token = session.bearerToken ?: return@withContext null
        runCatching {
            val conn = (URL("${session.serverUrl.trim().trimEnd('/')}/api/v1/auth/account").openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "DELETE"
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                conn.responseCode
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    /**
     * Télécharge toutes les données du compte (export RGPD, en JSON).
     * Renvoie le code HTTP et le contenu, ou null si le serveur est injoignable.
     */
    suspend fun exportRemoteAccount(session: CloudSession): Pair<Int, String>? = withContext(Dispatchers.IO) {
        val token = session.bearerToken ?: return@withContext null
        runCatching {
            val conn = (URL("${session.serverUrl.trim().trimEnd('/')}/api/v1/auth/account").openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    .orEmpty()
                code to body
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun checkHealth(context: Context, serverUrl: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/')
        try {
            val conn = (URL("$base/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
            }
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    true to context.getString(R.string.cloud_health_ok, code)
                } else {
                    false to context.getString(R.string.cloud_health_http, code)
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            false to (e.message ?: context.getString(R.string.cloud_unreachable))
        }
    }

    /** Le serveur sait-il envoyer un lien pour changer de mot de passe ? `false` s'il ne répond pas. */
    suspend fun canResetPassword(serverUrl: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("${serverUrl.trim().trimEnd('/')}/api/v1/auth/features").openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            try {
                conn.responseCode == 200 &&
                    JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).optBoolean("password_reset")
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    /**
     * Demande un lien pour choisir un nouveau mot de passe. La réponse est la même que le compte
     * existe ou non, pour ne pas révéler qui est inscrit.
     */
    suspend fun requestPasswordReset(context: Context, serverUrl: String, email: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("email", email.trim())
                .put("lang", context.getString(R.string.app_language))
                .toString()
            try {
                val (code, text) = postJson("${serverUrl.trim().trimEnd('/')}/api/v1/auth/password/forgot", body, bearerToken = null)
                if (code in 200..299) {
                    true to context.getString(R.string.password_reset_sent)
                } else {
                    false to translateServerError(context, text.ifBlank { "HTTP $code" })
                }
            } catch (_: Exception) {
                false to context.getString(R.string.cloud_unreachable)
            }
        }

    suspend fun authenticate(
        context: Context,
        serverUrl: String,
        email: String,
        password: String,
        isRegister: Boolean
    ): CloudSyncOutcome = withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/')
        val path = if (isRegister) "/api/v1/auth/register" else "/api/v1/auth/login"
        val bodyJson = JSONObject()
            .put("email", email.trim())
            .put("password", password)
            .put("lang", context.getString(R.string.app_language))
            .toString()

        try {
            val (code, respText) = postJson("$base$path", bodyJson, bearerToken = null)
            if (code !in 200..299) {
                val errMsg = respText.ifBlank { "HTTP $code" }
                return@withContext CloudSyncOutcome(
                    ok = false,
                    message = translateServerError(context, errMsg),
                    session = loadSession(context).copy(serverUrl = base)
                )
            }
            val parsed = JSONObject(respText)
            val token = parsed.getString("bearer_token")
            val normalizedEmail = parsed.getString("email")
            val session = CloudSession(
                serverUrl = base,
                email = normalizedEmail,
                bearerToken = token,
                lastSyncLabel = null
            )
            saveSession(context, session)
            CloudSyncOutcome(
                ok = true,
                message = context.getString(if (isRegister) R.string.cloud_registered else R.string.cloud_signed_in),
                session = session
            )
        } catch (e: Exception) {
            CloudSyncOutcome(
                ok = false,
                message = e.message ?: context.getString(R.string.cloud_network_error),
                session = loadSession(context).copy(serverUrl = base)
            )
        }
    }

    suspend fun syncCollection(
        context: Context,
        engine: PriceDexEngine,
        session: CloudSession
    ): CloudSyncOutcome = withContext(Dispatchers.IO) {
        val token = session.bearerToken
        if (token.isNullOrBlank()) {
            return@withContext CloudSyncOutcome(
                ok = false,
                message = context.getString(R.string.cloud_sign_in_first),
                session = session
            )
        }
        val base = session.serverUrl.trim().trimEnd('/')
        try {
            val localEntriesJson = engine.exportSyncJson()
            val payload = JSONObject()
                .put("entries", JSONArray(localEntriesJson))
                .toString()

            val (code, respText) = postJson("$base/api/v1/sync/collection", payload, bearerToken = token)
            if (code == 401) {
                // Jeton expiré (90 jours), révoqué ou compte supprimé.
                return@withContext CloudSyncOutcome(
                    ok = false,
                    message = context.getString(R.string.cloud_session_expired),
                    session = session
                )
            }
            if (code !in 200..299) {
                return@withContext CloudSyncOutcome(
                    ok = false,
                    message = context.getString(R.string.cloud_sync_failed, respText.ifBlank { "HTTP $code" }),
                    session = session
                )
            }
            val parsed = JSONObject(respText)
            val remoteEntries = parsed.getJSONArray("entries").toString()
            val totalCloud = parsed.optInt("total_cloud_entries", 0)
            val mergedLocal = engine.mergeSyncJson(remoteEntries).toInt()
            val stamp = SimpleDateFormat(context.getString(R.string.cloud_sync_stamp_format), Locale.getDefault()).format(Date())
            val updated = session.copy(lastSyncLabel = stamp)
            saveSession(context, updated)

            CloudSyncOutcome(
                ok = true,
                message = context.getString(R.string.cloud_synced, totalCloud, mergedLocal),
                session = updated,
                mergedLocal = mergedLocal,
                totalCloud = totalCloud
            )
        } catch (e: Exception) {
            CloudSyncOutcome(
                ok = false,
                message = e.message ?: context.getString(R.string.cloud_sync_error),
                session = session
            )
        }
    }

    private fun postJson(url: String, body: String, bearerToken: String?): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun translateServerError(context: Context, raw: String): String = when {
        raw.contains("already exists", ignoreCase = true) -> context.getString(R.string.cloud_err_exists)
        raw.contains("invalid credentials", ignoreCase = true) -> context.getString(R.string.cloud_err_credentials)
        raw.contains("min 8", ignoreCase = true) -> context.getString(R.string.cloud_err_password)
        raw.contains("too many attempts", ignoreCase = true) -> context.getString(R.string.cloud_err_throttled)
        raw.contains("cloud accounts disabled", ignoreCase = true) -> context.getString(R.string.cloud_err_disabled)
        else -> raw
    }
}
