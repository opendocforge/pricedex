package fr.pepite.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.pepite.app.ui.formatMoney
import uniffi.pricedex_ffi.FfiTriggeredAlert
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.File
import java.util.concurrent.TimeUnit

class PriceAlertWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val dbFile = File(applicationContext.filesDir, "pricedex.db")
            if (!dbFile.exists()) return Result.success()
            val engine = EngineHolder.getOrInit(applicationContext)
            // Le catalogue livré avec une nouvelle version s'installe à l'ouverture : la mise à jour
            // attend qu'il soit là.
            if (!EngineHolder.needsBundledData(applicationContext)) {
                PriceFeedClient.syncCatalog(engine)
                PriceFeedClient.syncLanguages(engine)
            }
            runCatching { PriceFeedClient.syncFromNetwork(engine) }
            notifyNewAlerts(applicationContext, engine)
            runCatching { WidgetSnapshot.refresh(applicationContext, engine) }
            CollectionBackup.write(applicationContext, engine)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val CHANNEL_ID = "pricedex_price_alerts"
        private const val WORK_NAME = "pricedex_periodic_price_alerts"
        private const val GROUP = "price_alerts"
        private const val NOTIFICATION_ID = 1042

        fun schedulePeriodicCheck(context: Context) {
            ensureChannel(context)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<PriceAlertWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.alerts_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.alerts_channel_description)
                }
                mgr.createNotificationChannel(channel)
            }
        }

        private fun canNotify(context: Context): Boolean =
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED) &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()

        /**
         * Une notification par seuil franchi, une seule fois : le moteur retient ce qui a déjà été
         * annoncé et réarme l'alerte quand le prix repasse de l'autre côté. Sans autorisation, rien
         * n'est marqué comme annoncé : l'alerte partira dès que les notifications seront permises.
         */
        fun notifyNewAlerts(context: Context, engine: PriceDexEngine) {
            if (!canNotify(context)) return
            val alerts = engine.takeNewAlerts()
            if (alerts.isEmpty()) return
            ensureChannel(context)
            val manager = NotificationManagerCompat.from(context)
            alerts.forEach { alert ->
                runCatching { manager.notify(alert.alertId, NOTIFICATION_ID, alertNotification(context, alert)) }
            }
            if (alerts.size > 1) {
                val summary = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_pricedex)
                    .setContentTitle(context.resources.getQuantityString(R.plurals.alerts_triggered_title, alerts.size, alerts.size))
                    .setGroup(GROUP)
                    .setGroupSummary(true)
                    .setAutoCancel(true)
                    .setContentIntent(openIntent(context, null, "summary"))
                    .build()
                runCatching { manager.notify(NOTIFICATION_ID, summary) }
            }
        }

        internal fun alertNotification(context: Context, alert: FfiTriggeredAlert): Notification {
            val price = formatMoney(alert.currentPriceCents, alert.currency)
            val threshold = formatMoney(alert.thresholdCents, alert.currency)
            val body = context.getString(
                if (alert.direction == "above") R.string.alert_body_above else R.string.alert_body_below,
                price,
                threshold
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_pricedex)
                .setContentTitle(alert.cardName)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setGroup(GROUP)
                .setAutoCancel(true)
                .setContentIntent(openIntent(context, alert.catalogId, alert.alertId))
                .build()
        }

        /** Ouvre l'app, sur la fiche de la carte si [catalogId] est donné. */
        private fun openIntent(context: Context, catalogId: String?, key: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (catalogId != null) intent.putExtra(MainActivity.EXTRA_OPEN_CARD, catalogId)
            return PendingIntent.getActivity(
                context,
                key.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
