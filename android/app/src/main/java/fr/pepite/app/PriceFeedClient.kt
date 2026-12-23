package fr.pepite.app

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.pricedex_ffi.FfiLanguagePack
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object PriceFeedClient {
    /** Branche publiée chaque jour par le workflow « prices » : cotes, historique, tendances. */
    const val FEED_BASE_URL = "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/"
    const val DEFAULT_FEED_URL = FEED_BASE_URL + "prices.json"
    private const val LANGUAGES = "languages/"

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
            val body = download(FEED_BASE_URL + path) ?: return@withContext cached?.body
            textCache[path] = CachedText(now, body)
            body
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

    /**
     * Nouvelles extensions, cartes et corrections parues depuis la version de l'app. `catalog.json`
     * (une ligne) dit s'il y a du nouveau ; le reste n'est téléchargé que dans ce cas. À appeler
     * avant les prix, pour que les nouvelles cartes soient cotées tout de suite.
     *
     * Vrai si le catalogue a changé. Hors ligne ou en cas d'échec, l'essai reprend à la synchro
     * suivante : l'app marche très bien avec le catalogue qu'elle a.
     */
    suspend fun syncCatalog(engine: PriceDexEngine): Boolean = withContext(Dispatchers.IO) {
        try {
            val announced = download(FEED_BASE_URL + "catalog.json")?.let { JSONObject(it).optString("revision") }
            if (announced.isNullOrEmpty() || announced == engine.catalogRevision()) return@withContext false
            val update = download(FEED_BASE_URL + "catalog-update.json", readTimeoutMs = 30_000)
                ?: return@withContext false
            engine.applyCatalogUpdateJson(update)
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("PriceFeedClient", "Catalogue non mis à jour", e)
            false
        }
    }

    /** Cartes coréennes et chinoises, à ajouter à la demande : ce qui est proposé et ce qui est déjà là. */
    suspend fun languagePacks(engine: PriceDexEngine): List<FfiLanguagePack> = withContext(Dispatchers.IO) {
        fetchFeedFile(LANGUAGES + "packs.json")
            ?.let { index -> runCatching { engine.languagePacks(index) }.getOrNull() }
            .orEmpty()
    }

    /** Télécharge et installe les cartes d'une langue, avec leurs cotes s'il y en a. */
    suspend fun installLanguage(engine: PriceDexEngine, pack: FfiLanguagePack) = withContext(Dispatchers.IO) {
        val cards = download(FEED_BASE_URL + LANGUAGES + pack.file, readTimeoutMs = 30_000)
            ?: throw IOException("${pack.file} introuvable")
        engine.applyLanguagePackJson(cards)
        syncLanguagePrices(engine, pack)
    }

    /**
     * Langues ajoutées par l'utilisateur : nouvelles cartes et cotes du jour. Une langue présente dans sa
     * collection sans être installée (sauvegarde restaurée) l'est ici. Vrai si quelque chose a changé.
     */
    suspend fun syncLanguages(engine: PriceDexEngine): Boolean = withContext(Dispatchers.IO) {
        languagePacks(engine).count { pack ->
            try {
                when {
                    pack.outdated -> true.also { installLanguage(engine, pack) }
                    pack.installed -> syncLanguagePrices(engine, pack)
                    else -> false
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("PriceFeedClient", "Cartes ${pack.language} non mises à jour", e)
                false
            }
        } > 0
    }

    private fun syncLanguagePrices(engine: PriceDexEngine, pack: FfiLanguagePack): Boolean {
        val prices = pack.prices?.let { download(FEED_BASE_URL + LANGUAGES + it, readTimeoutMs = 30_000) } ?: return false
        return engine.applyPriceFeedJson(prices) > 0u
    }

    private fun download(url: String, readTimeoutMs: Int = 15_000): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
        }
        try {
            if (conn.responseCode !in 200..299) return null
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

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
