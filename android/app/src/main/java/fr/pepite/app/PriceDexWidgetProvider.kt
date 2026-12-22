package fr.pepite.app

import androidx.compose.ui.graphics.toArgb
import fr.pepite.app.ui.theme.DarkPriceDexColors
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class PriceDexWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (widgetId in appWidgetIds) {
            updateOne(context, appWidgetManager, widgetId)
        }
    }

    companion object {
        private const val PREFS = "pricedex_widget_snapshot"
        private const val KEY_VALUE = "value_text"
        private const val KEY_ROI = "roi_text"
        private const val KEY_ROI_POS = "roi_pos"
        private const val KEY_POKEDEX = "pokedex_text"
        private const val KEY_UPDATED = "updated_text"
        private const val KEY_PRIVACY = "privacy_mode"

        fun updateSnapshot(
            context: Context,
            valueText: String,
            roiText: String,
            roiPositive: Boolean,
            pokedexText: String,
            updatedText: String,
            privacyMode: Boolean
        ) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_VALUE, valueText)
                .putString(KEY_ROI, roiText)
                .putBoolean(KEY_ROI_POS, roiPositive)
                .putString(KEY_POKEDEX, pokedexText)
                .putString(KEY_UPDATED, updatedText)
                .putBoolean(KEY_PRIVACY, privacyMode)
                .apply()

            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PriceDexWidgetProvider::class.java))
            for (id in ids) {
                updateOne(context, manager, id)
            }
        }

        private fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val privacy = prefs.getBoolean(KEY_PRIVACY, false)
            val valueText = if (privacy) "••••••" else (prefs.getString(KEY_VALUE, "0.00 €") ?: "0.00 €")
            val roiText = if (privacy) context.getString(R.string.privacy_mode) else (prefs.getString(KEY_ROI, "+0.0 %") ?: "+0.0 %")
            val roiPos = prefs.getBoolean(KEY_ROI_POS, true)
            val pokedex = prefs.getString(KEY_POKEDEX, null) ?: context.getString(R.string.widget_pokedex, 0, 1025)
            val updated = prefs.getString(KEY_UPDATED, null) ?: context.getString(R.string.widget_prices_offline)

            val views = RemoteViews(context.packageName, R.layout.widget_pricedex).apply {
                setTextViewText(R.id.widget_value, valueText)
                setTextViewText(R.id.widget_roi, roiText)
                setTextColor(
                    R.id.widget_roi,
                    if (privacy) DarkPriceDexColors.textSecondary.toArgb()
                    else if (roiPos) DarkPriceDexColors.gain.toArgb()
                    else DarkPriceDexColors.danger.toArgb()
                )
                setTextViewText(R.id.widget_pokedex, pokedex)
                setTextViewText(R.id.widget_updated, updated)

                val launchIntent = Intent(context, MainActivity::class.java)
                val pending = PendingIntent.getActivity(
                    context,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                setOnClickPendingIntent(R.id.widget_root, pending)
            }
            manager.updateAppWidget(widgetId, views)
        }
    }
}
