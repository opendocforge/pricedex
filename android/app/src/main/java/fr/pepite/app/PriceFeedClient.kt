package fr.pepite.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.PriceDexEngine
import java.net.HttpURLConnection
import java.net.URL

object PriceFeedClient {
    /** Branche publiée chaque jour par le workflow « prices » : cotes, historique, tendances. */
    const val FEED_BASE_URL = "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/"
    const val DEFAULT_FEED_URL = FEED_BASE_URL + "prices.json"

    private data class CachedText(val fetchedAtMs: Long, val body: String)
    private val textCache = java.util.concurrent.ConcurrentHashMap<String, CachedText>()

    /**
     * Lit un fichier du flux (`trends.json`, `history/sv03.5.json`…), gardé 30 minutes en mémoire.
     * Renvoie `null` hors ligne ou si le fichier n'existe pas encore (premiers jours du flux).
     */
    suspend fun fetchFeedFile(path: String, maxAgeMs: Long = 30 * 60_000L): String? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = textCache[path]
        if (cached != null && now - cached.fetchedAtMs < maxAgeMs) return@withContext cached.body
        try {
            val conn = (URL(FEED_BASE_URL + path).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
            }
            try {
                if (conn.responseCode !in 200..299) return@withContext cached?.body
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                textCache[path] = CachedText(now, body)
                body
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            cached?.body
        }
    }

    data class SyncResult(
        val updatedCards: Int,
        val updatedAt: String?,
        val fromNetwork: Boolean,
        val error: String? = null
    )

    suspend fun syncFromNetwork(
        engine: PriceDexEngine,
        feedUrl: String = DEFAULT_FEED_URL
    ): SyncResult = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(feedUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return@withContext SyncResult(
                        updatedCards = 0,
                        updatedAt = engine.priceFeedUpdatedAt(),
                        fromNetwork = false,
                        error = "HTTP $code"
                    )
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val updated = engine.applyPriceFeedJson(body).toInt()
                SyncResult(
                    updatedCards = updated,
                    updatedAt = engine.priceFeedUpdatedAt(),
                    fromNetwork = true
                )
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            SyncResult(
                updatedCards = 0,
                updatedAt = engine.priceFeedUpdatedAt(),
                fromNetwork = false,
                error = e.message ?: "Hors-ligne"
            )
        }
    }

    fun formatShortDate(rfc3339: String?): String {
        if (rfc3339.isNullOrBlank()) return "hors-ligne"
        // Format attendu : 2026-12-13T10:46:12.123456Z -> 13/12
        val datePart = rfc3339.substringBefore('T')
        val parts = datePart.split('-')
        return if (parts.size == 3) "${parts[2]}/${parts[1]}" else datePart
    }

    /** « 21 décembre » (dans la langue du téléphone), ou null sans date. */
    fun formatLongDate(rfc3339: String?): String? {
        val day = rfc3339?.substringBefore('T')?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        return day?.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.getDefault()))
    }
}
