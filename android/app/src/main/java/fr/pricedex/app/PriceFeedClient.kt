package fr.pricedex.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.PriceDexEngine
import java.net.HttpURLConnection
import java.net.URL

object PriceFeedClient {
    const val DEFAULT_FEED_URL =
        "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/prices.json"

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
                setRequestProperty("User-Agent", "PriceDex-Android/0.3.1")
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
}
