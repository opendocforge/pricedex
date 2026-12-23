package fr.pepite.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Le prix mis en cause : ce qui était affiché, et d'où il venait. */
internal data class ReportedPrice(
    val itemKind: String,
    val catalogId: String,
    val name: String,
    val shownCents: Long?,
    val source: String?,
    val recordedAtIso: String?
)

internal enum class PriceReportReason(val code: String, val label: Int) {
    TOO_HIGH("too_high", R.string.report_too_high),
    TOO_LOW("too_low", R.string.report_too_low),
    WRONG_ITEM("wrong_item", R.string.report_wrong_item),
    OTHER("other", R.string.report_other)
}

/** Signalement d'un prix faux, envoyé au serveur Pépite sans compte ni rien qui désigne la personne. */
internal object PriceReports {
    const val MAX_COMMENT = 500

    fun body(price: ReportedPrice, reason: PriceReportReason, expectedCents: Long?, comment: String, id: UUID = UUID.randomUUID()): String =
        JSONObject().apply {
            put("id", id.toString())
            put("item_kind", price.itemKind)
            put("catalog_id", price.catalogId)
            put("name", price.name)
            put("reason", reason.code)
            // `put` avec null retire la clé : un champ vide n'est pas envoyé.
            put("shown_cents", price.shownCents?.takeIf { it > 0L })
            put("expected_cents", expectedCents?.takeIf { it > 0L })
            put("source", price.source)
            put("recorded_at", price.recordedAtIso)
            put("comment", comment.trim().take(MAX_COMMENT).ifEmpty { null })
            put("app", "Android ${BuildConfig.VERSION_NAME}")
        }.toString()

    /** Mis en file sur le téléphone : part dès que le réseau et le serveur répondent, app fermée ou non. */
    fun send(context: Context, body: String) {
        val request = OneTimeWorkRequestBuilder<PriceReportWorker>()
            .setInputData(workDataOf(PriceReportWorker.KEY_BODY to body))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    /** Refusé pour de bon : le renvoyer n'y changerait rien. Un serveur pas encore à jour répond 404. */
    fun isRefused(status: Int): Boolean = status in 400..499 && status !in setOf(404, 408, 429)
}

class PriceReportWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val body = inputData.getString(KEY_BODY) ?: return Result.failure()
        val status = withContext(Dispatchers.IO) { runCatching { post(body) }.getOrNull() }
        return when {
            status != null && status in 200..299 -> Result.success()
            status != null && PriceReports.isRefused(status) -> Result.failure()
            runAttemptCount >= MAX_ATTEMPTS -> Result.failure()
            else -> Result.retry()
        }
    }

    private fun post(body: String): Int {
        val conn = (URL("${CloudSyncClient.DEFAULT_SERVER_URL}/api/v1/price-reports").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            // Le serveur met jusqu'à une minute à sortir de veille.
            readTimeout = 65_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val KEY_BODY = "body"
        /** Environ une semaine : l'attente double à chaque essai, jusqu'à cinq heures. */
        private const val MAX_ATTEMPTS = 40
    }
}
