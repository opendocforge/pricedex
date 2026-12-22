package fr.pepite.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import fr.pepite.app.ui.FollowedSet
import fr.pepite.app.ui.PINNED_SET_KEY
import fr.pepite.app.ui.followedSet
import fr.pepite.app.ui.formatMoney
import fr.pepite.app.ui.formatPercent
import fr.pepite.app.ui.theme.DarkPriceDexColors
import org.json.JSONArray
import org.json.JSONObject
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.PriceDexEngine

/** Une carte de la collection dont le prix a bougé, prête à afficher. */
internal data class WidgetMover(val cardId: String, val name: String, val price: String, val percent: Float)

/**
 * Ce que montrent les trois widgets de l'écran d'accueil. Un widget se redessine sans ouvrir la base :
 * l'app et la mise à jour des prix en arrière-plan déposent ici des valeurs prêtes à afficher.
 */
internal object WidgetSnapshot {
    private const val PREFS = "pricedex_widget_snapshot"
    private const val APP_PREFS = "pricedex_prefs"
    const val MOVERS_SHOWN = 3

    fun read(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Relit la collection et met les widgets à jour (mise à jour en arrière-plan, app fermée). */
    fun refresh(context: Context, engine: PriceDexEngine) {
        val app = context.getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
        val currency = app.getString("currency", "EUR") ?: "EUR"
        update(
            context = context,
            engine = engine,
            portfolio = engine.getPortfolioSummary(currency, null),
            analytics = engine.getPortfolioAnalytics(),
            sets = engine.listSets(),
            ownedBySet = engine.ownedCardCountBySet().mapValues { it.value.toInt() },
            updatedAt = engine.priceFeedUpdatedAt(),
            currency = currency,
            privacy = app.getBoolean("privacy_mode", false)
        )
    }

    fun update(
        context: Context,
        engine: PriceDexEngine,
        portfolio: FfiPortfolioSummary,
        analytics: FfiPortfolioAnalytics,
        sets: List<FfiCardSet>,
        ownedBySet: Map<String, Int>,
        updatedAt: String?,
        currency: String,
        privacy: Boolean
    ) {
        val pinned = context.getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE).getString(PINNED_SET_KEY, null)
        val positive = portfolio.unrealizedPnlCents >= 0L
        write(
            context,
            valueText = formatMoney(portfolio.totalMarketValueCents, currency, false),
            roiText = "${if (positive) "+" else ""}${String.format("%.1f", portfolio.roiPercent)} %",
            roiPositive = positive,
            speciesText = context.getString(R.string.widget_pokedex, analytics.pokedexOwned.toInt(), analytics.pokedexTotal.toInt()),
            updatedText = context.getString(R.string.widget_prices_date, PriceFeedClient.formatShortDate(updatedAt)),
            privacy = privacy,
            set = followedSet(pinned, sets, ownedBySet),
            movers = analytics.topMovers.take(MOVERS_SHOWN).map {
                WidgetMover(it.cardId, it.name, formatMoney(engine.convertEurCents(it.currentCents, currency), currency, false), it.deltaPercent)
            }
        )
    }

    fun write(
        context: Context,
        valueText: String,
        roiText: String,
        roiPositive: Boolean,
        speciesText: String,
        updatedText: String,
        privacy: Boolean,
        set: FollowedSet?,
        movers: List<WidgetMover>
    ) {
        val rows = JSONArray()
        movers.forEach {
            rows.put(JSONObject().put("id", it.cardId).put("name", it.name).put("price", it.price).put("percent", it.percent.toDouble()))
        }
        read(context).edit()
            .putString("value_text", valueText)
            .putString("roi_text", roiText)
            .putBoolean("roi_pos", roiPositive)
            .putString("pokedex_text", speciesText)
            .putString("updated_text", updatedText)
            .putBoolean("privacy_mode", privacy)
            .putString("set_id", set?.id)
            .putString("set_name", set?.name)
            .putInt("set_owned", set?.owned ?: 0)
            .putInt("set_total", set?.total ?: 0)
            .putString("movers", rows.toString())
            .apply()
        redraw(context)
    }

    fun set(context: Context): FollowedSet? {
        val prefs = read(context)
        val id = prefs.getString("set_id", null) ?: return null
        return FollowedSet(id, prefs.getString("set_name", null) ?: id, prefs.getInt("set_owned", 0), prefs.getInt("set_total", 0))
    }

    fun movers(context: Context): List<WidgetMover> = runCatching {
        val rows = JSONArray(read(context).getString("movers", "[]"))
        (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            WidgetMover(row.getString("id"), row.getString("name"), row.getString("price"), row.getDouble("percent").toFloat())
        }
    }.getOrDefault(emptyList())

    private fun redraw(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        fun draw(provider: Class<*>, views: (Context) -> RemoteViews) {
            val ids = manager.getAppWidgetIds(ComponentName(context, provider))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }
        draw(PriceDexWidgetProvider::class.java, ::portfolioWidget)
        draw(FollowedSetWidgetProvider::class.java, ::followedSetWidget)
        draw(PriceMoversWidgetProvider::class.java, ::priceMoversWidget)
    }
}

/** Valeur de la collection. Le nom de la classe est enregistré par les widgets déjà posés : ne pas le changer. */
class PriceDexWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        appWidgetManager.updateAppWidget(appWidgetIds, portfolioWidget(context))
}

/** Avancement de l'extension épinglée. */
class FollowedSetWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        appWidgetManager.updateAppWidget(appWidgetIds, followedSetWidget(context))
}

/** Cartes de la collection qui ont le plus bougé en 30 jours. */
class PriceMoversWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        appWidgetManager.updateAppWidget(appWidgetIds, priceMoversWidget(context))
}

/** Ouvre l'app ; [key] distingue les destinations, que le système confondrait sans elle. */
private fun opening(context: Context, key: String, extra: Pair<String, String>? = null): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setAction("widget:$key")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (extra != null) intent.putExtra(extra.first, extra.second)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

private fun gainColor(positive: Boolean) = (if (positive) DarkPriceDexColors.gain else DarkPriceDexColors.danger).toArgb()

internal fun portfolioWidget(context: Context): RemoteViews {
    val prefs = WidgetSnapshot.read(context)
    val privacy = prefs.getBoolean("privacy_mode", false)
    return RemoteViews(context.packageName, R.layout.widget_pricedex).apply {
        setTextViewText(R.id.widget_value, if (privacy) "••••••" else prefs.getString("value_text", null) ?: "0.00 €")
        setTextViewText(R.id.widget_roi, if (privacy) context.getString(R.string.privacy_mode) else prefs.getString("roi_text", null) ?: "+0.0 %")
        setTextColor(
            R.id.widget_roi,
            if (privacy) DarkPriceDexColors.textSecondary.toArgb() else gainColor(prefs.getBoolean("roi_pos", true))
        )
        setTextViewText(R.id.widget_pokedex, prefs.getString("pokedex_text", null) ?: context.getString(R.string.widget_pokedex, 0, 1025))
        setTextViewText(R.id.widget_updated, prefs.getString("updated_text", null) ?: context.getString(R.string.widget_prices_offline))
        setOnClickPendingIntent(R.id.widget_root, opening(context, "home"))
    }
}

internal fun followedSetWidget(context: Context): RemoteViews {
    val set = WidgetSnapshot.set(context)
    return RemoteViews(context.packageName, R.layout.widget_set).apply {
        setViewVisibility(R.id.widget_set_content, if (set == null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.widget_set_empty, if (set == null) View.VISIBLE else View.GONE)
        if (set == null) {
            setOnClickPendingIntent(R.id.widget_root, opening(context, "home"))
            return@apply
        }
        setTextViewText(R.id.widget_set_name, set.name)
        setTextViewText(R.id.widget_set_percent, context.getString(R.string.widget_set_percent, set.percent))
        setTextViewText(R.id.widget_set_count, context.getString(R.string.widget_set_count, set.owned, set.total))
        setProgressBar(R.id.widget_set_progress, 100, set.percent, false)
        setOnClickPendingIntent(R.id.widget_root, opening(context, "set:${set.id}", MainActivity.EXTRA_OPEN_SET to set.id))
    }
}

private val moverRows = listOf(
    listOf(R.id.widget_mover_1, R.id.widget_mover_1_name, R.id.widget_mover_1_price, R.id.widget_mover_1_change),
    listOf(R.id.widget_mover_2, R.id.widget_mover_2_name, R.id.widget_mover_2_price, R.id.widget_mover_2_change),
    listOf(R.id.widget_mover_3, R.id.widget_mover_3_name, R.id.widget_mover_3_price, R.id.widget_mover_3_change)
)

internal fun priceMoversWidget(context: Context): RemoteViews {
    val movers = WidgetSnapshot.movers(context)
    val privacy = WidgetSnapshot.read(context).getBoolean("privacy_mode", false)
    return RemoteViews(context.packageName, R.layout.widget_movers).apply {
        setViewVisibility(R.id.widget_movers_empty, if (movers.isEmpty()) View.VISIBLE else View.GONE)
        moverRows.forEachIndexed { i, (row, name, price, change) ->
            val mover = movers.getOrNull(i)
            setViewVisibility(row, if (mover == null) View.GONE else View.VISIBLE)
            if (mover == null) return@forEachIndexed
            setTextViewText(name, mover.name)
            setTextViewText(price, if (privacy) "" else mover.price)
            setTextViewText(change, formatPercent(mover.percent))
            setTextColor(change, gainColor(mover.percent >= 0f))
            setOnClickPendingIntent(row, opening(context, "card:${mover.cardId}", MainActivity.EXTRA_OPEN_CARD to mover.cardId))
        }
        setOnClickPendingIntent(R.id.widget_root, opening(context, "home"))
    }
}
