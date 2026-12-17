package fr.pricedex.app

import android.Manifest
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
            runCatching { PriceFeedClient.syncFromNetwork(engine) }
            val triggered = engine.checkTriggeredAlerts()
            if (triggered.isNotEmpty()) {
                val top = triggered.first()
                val ctx = applicationContext
                val title = ctx.resources.getQuantityString(R.plurals.alerts_triggered_title, triggered.size, triggered.size)
                val name = runCatching { engine.getCardDetail(top.catalogId).card.nameFr }.getOrDefault(top.catalogId)
                val body = ctx.getString(
                    R.string.alert_notification_body,
                    name,
                    String.format("%.2f %s", top.currentPriceCents / 100.0, top.currency),
                    String.format("%.2f %s", top.thresholdCents / 100.0, top.currency)
                )
                sendAlertNotification(applicationContext, title, body)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val CHANNEL_ID = "pricedex_price_alerts"
        private const val WORK_NAME = "pricedex_periodic_price_alerts"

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

        fun sendAlertNotification(context: Context, title: String, message: String) {
            ensureChannel(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val openIntent = Intent(context, MainActivity::class.java)
            val pending = PendingIntent.getActivity(
                context,
                1001,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_pricedex)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            runCatching {
                NotificationManagerCompat.from(context).notify(1042, notif)
            }
        }
    }
}
