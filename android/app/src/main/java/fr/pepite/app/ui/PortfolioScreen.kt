package fr.pepite.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.AppStyle
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.PriceDexEngine

/** Période de la courbe de l'accueil. */
internal enum class HomeRange(val days: UInt, val labelRes: Int, val changeRes: Int) {
    WEEK(7u, R.string.range_7d, R.string.change_over_7d),
    MONTH(30u, R.string.range_30d, R.string.change_over_30d),
    QUARTER(90u, R.string.range_90d, R.string.change_over_90d),
    YEAR(365u, R.string.range_1y, R.string.change_over_1y);

    fun next(): HomeRange = entries[(ordinal + 1) % entries.size]
}

/** Tout ce que l'accueil montre, quel que soit le style. */
internal class HomeData(
    val engine: PriceDexEngine,
    /** Objets de la collection, déjà dans l'ordre choisi. */
    val items: List<OwnedItem>,
    val sets: List<FfiCardSet>,
    val ownedBySet: Map<String, Int>,
    val summary: FfiPortfolioSummary,
    val analytics: FfiPortfolioAnalytics,
    val currency: String,
    val privacy: Boolean,
    /** Vide sans historique réel : on n'invente pas de courbe. */
    val history: List<FfiPortfolioPoint>,
    val range: HomeRange,
    val sort: HomeSort,
    val realizedCents: Long,
    val alerts: List<FfiPriceAlert>,
    val counts: HomeCounts,
    val goals: Set<CardGoal>,
    /** « 21 décembre », ou null sans cotes. */
    val priceDate: String?,
    val isSyncing: Boolean,
    val syncFailed: Boolean,
    /** Augmente à chaque modification de la collection. */
    val revision: Int
) {
    val total: String get() = formatMoney(summary.totalMarketValueCents, currency, privacy)

    /** Gain sur la période, sinon depuis l'achat ; en centimes et en pourcentage. */
    val change: Pair<Long, Double>
        get() {
            val first = history.firstOrNull()?.marketValueCents ?: 0L
            return if (first > 0L) {
                val delta = history.last().marketValueCents - first
                delta to delta * 100.0 / first
            } else {
                summary.unrealizedPnlCents to summary.roiPercent.toDouble()
            }
        }

    @Composable
    fun changeText(): String {
        if (privacy) return stringResource(R.string.amounts_hidden)
        val (cents, percent) = change
        val amount = "${formatGain(cents, currency)} (${formatPercent(percent)})"
        return stringResource(if (history.isEmpty()) R.string.change_since_purchase else range.changeRes, amount)
    }

    @Composable
    fun curveDescription(): String = stringResource(R.string.curve_a11y, changeText())
}

internal class HomeActions(
    val onSearch: () -> Unit,
    val onAlerts: () -> Unit,
    val onTogglePrivacy: () -> Unit,
    val onRange: (HomeRange) -> Unit,
    val onSort: (HomeSort) -> Unit,
    val onSyncPrices: () -> Unit,
    val onAnalytics: () -> Unit,
    val onImport: () -> Unit,
    val onPokedex: () -> Unit,
    val onOpenItem: (OwnedItem) -> Unit,
    val onOpenCard: (String) -> Unit,
    val onRemoveItem: (OwnedItem) -> Unit,
    val onOpenCollection: () -> Unit,
    val onOpenWishlist: () -> Unit,
    val onOpenDuplicates: () -> Unit,
    val onOpenBinder: (String) -> Unit,
    val onOpenSet: (String) -> Unit,
    val onOpenTrade: () -> Unit,
    val onOpenScanner: () -> Unit,
    val onOpenSync: () -> Unit,
    val onCollectionChanged: () -> Unit
)

/** Accueil : les mêmes données et les mêmes actions, dans la mise en page du style choisi. */
@Composable
internal fun PortfolioScreen(
    engine: PriceDexEngine,
    items: List<OwnedItem>,
    sets: List<FfiCardSet>,
    ownedBySet: Map<String, Int>,
    summary: FfiPortfolioSummary,
    analytics: FfiPortfolioAnalytics,
    selectedCurrency: String,
    privacyMode: Boolean,
    historyRevision: Int,
    triggeredAlerts: List<FfiPriceAlert>,
    priceDate: String?,
    isSyncingPrices: Boolean,
    syncErrorMsg: String?,
    sort: HomeSort,
    goals: Set<CardGoal>,
    actions: HomeActions,
    range: HomeRange
) {
    val context = LocalContext.current
    // Raccourcis et premiers pas : comptes relus à chaque modification de la collection.
    val counts by produceState(initialValue = HomeCounts(), historyRevision, summary.totalItems, sets.size) {
        value = onEngine {
            val prefs = context.getSharedPreferences("pricedex_prefs", Context.MODE_PRIVATE)
            val pinnedId = prefs.getString(PINNED_BINDER_KEY, null)
            val pinnedSetId = prefs.getString(PINNED_SET_KEY, null)
            HomeCounts(
                wishlist = runCatching { engine.listWishlist().size }.getOrDefault(0),
                duplicates = runCatching { engine.listDuplicates().size }.getOrDefault(0),
                alerts = runCatching { engine.listPriceAlerts().size }.getOrDefault(0),
                pinnedBinder = pinnedId?.let { id -> runCatching { engine.listBinders() }.getOrDefault(emptyList()).firstOrNull { it.id == id } }
                    ?.let { it.id to it.name },
                pinnedSet = pinnedSetId?.let { id -> sets.firstOrNull { it.id == id } }
            )
        }
    }
    val history by produceState(emptyList<FfiPortfolioPoint>(), range, selectedCurrency, historyRevision, summary.totalMarketValueCents) {
        value = onEngine {
            runCatching { engine.getPortfolioHistoryInCurrency(range.days, selectedCurrency) }.getOrDefault(emptyList())
        }.takeIf { pts -> pts.size >= 2 && pts.any { it.marketValueCents > 0L } }.orEmpty()
    }
    val realized = remember(analytics.realizedProfitCents, selectedCurrency) {
        engine.convertEurCents(analytics.realizedProfitCents, selectedCurrency)
    }
    val data = HomeData(
        engine, items, sets, ownedBySet, summary, analytics, selectedCurrency, privacyMode, history, range, sort,
        realized, triggeredAlerts, counts, goals, priceDate, isSyncingPrices, syncErrorMsg != null, historyRevision
    )
    when (ObsidianPalette.style) {
        AppStyle.BOURSE -> BourseHome(data, actions)
        AppStyle.VITRINE -> VitrineHome(data, actions)
        AppStyle.CLASSEUR -> ClasseurHome(data, actions)
    }
}

/** En-tête commun : recherche, marque au centre, alertes (point rouge quand un seuil est atteint). */
@Composable
internal fun HomeHeader(actions: HomeActions, alertCount: Int) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
        IconButton(onClick = actions.onSearch, modifier = Modifier.align(Alignment.CenterStart)) {
            Icon(Icons.Rounded.Search, stringResource(R.string.search_card_or_box_hint), tint = ObsidianPalette.TextPrimary)
        }
        PepiteWordmark(Modifier.align(Alignment.Center))
        IconButton(onClick = actions.onAlerts, modifier = Modifier.align(Alignment.CenterEnd)) {
            Box {
                Icon(Icons.Rounded.NotificationsNone, stringResource(R.string.price_alerts), tint = ObsidianPalette.TextPrimary)
                if (alertCount > 0) {
                    Box(Modifier.align(Alignment.TopEnd).size(8.dp).clip(CircleShape).background(ObsidianPalette.Danger))
                }
            }
        }
    }
}

@Composable
internal fun PrivacyButton(hidden: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onToggle, modifier = modifier) {
        Icon(
            if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            stringResource(R.string.privacy_mode),
            tint = ObsidianPalette.TextSecondary,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** Texte cliquable « Valeur décroissante ⌄ » qui ouvre les ordres possibles. */
@Composable
internal fun SortMenu(sort: HomeSort, onSort: (HomeSort) -> Unit, modifier: Modifier = Modifier, prefix: String = "") {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(
                prefix + stringResource(sort.labelRes),
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.sort_by), tint = ObsidianPalette.TextSecondary, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = ObsidianPalette.Surface) {
            HomeSort.entries.forEach { mode ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(mode.labelRes),
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = if (mode == sort) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    trailingIcon = if (mode == sort) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        open = false
                        onSort(mode)
                    }
                )
            }
        }
    }
}

/** Premiers pas (masquables) et seuils d'alerte atteints ; rien quand il n'y a rien à dire. */
@Composable
internal fun HomeNotices(data: HomeData, actions: HomeActions, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var firstStepsHidden by remember { mutableStateOf(areFirstStepsHidden(context)) }
    val firstSteps = listOf(
        FirstStep(R.string.first_step_scan, isFirstScanDone(context), actions.onOpenScanner),
        FirstStep(R.string.first_step_add, data.summary.totalItems > 0u, actions.onSearch),
        FirstStep(R.string.first_step_wishlist, data.counts.wishlist > 0, actions.onSearch),
        FirstStep(R.string.first_step_alert, data.counts.alerts > 0, actions.onAlerts),
        FirstStep(R.string.first_step_sync, fr.pepite.app.CloudSyncClient.loadSession(context).isLoggedIn, actions.onOpenSync)
    )
    val showSteps = !firstStepsHidden && firstSteps.any { !it.done }
    if (!showSteps && data.alerts.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (data.alerts.isNotEmpty()) AlertsReached(data, actions.onAlerts)
        if (showSteps) {
            FirstStepsCard(firstSteps) {
                setFirstStepsHidden(context, true)
                firstStepsHidden = true
            }
        }
    }
}

@Composable
private fun AlertsReached(data: HomeData, onOpen: () -> Unit) {
    Surface(onClick = onOpen, shape = RoundedCornerShape(16.dp), color = ObsidianPalette.Surface, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                pluralStringResource(R.plurals.alerts_reached, data.alerts.size, data.alerts.size),
                style = MaterialTheme.typography.titleMedium,
                color = ObsidianPalette.TextPrimary
            )
            data.alerts.take(2).forEach { a ->
                val price = a.currentPriceCents?.let { formatMoney(it, a.currency, data.privacy) } ?: "—"
                Text(
                    stringResource(R.string.alert_reached_line, a.cardName, price, formatMoney(a.thresholdCents, a.currency, data.privacy)),
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Bas de l'accueil : répartition, date des cotes, raccourcis. */
@Composable
internal fun HomeFooter(data: HomeData, actions: HomeActions, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (data.summary.totalItems > 0u) {
            AllocationSection(
                rawCents = data.summary.singlesValueCents,
                gradedCents = data.summary.gradedValueCents,
                sealedCents = data.summary.sealedValueCents,
                realizedCents = data.realizedCents,
                currency = data.currency,
                privacyMode = data.privacy,
                onClick = actions.onAnalytics
            )
        }
        HomeShortcuts(
            goals = data.goals,
            counts = data.counts,
            pokedex = "${data.analytics.pokedexOwned}/${data.analytics.pokedexTotal}",
            onOpenPokedex = actions.onPokedex,
            onOpenWishlist = actions.onOpenWishlist,
            onOpenDuplicates = actions.onOpenDuplicates,
            onOpenBinder = actions.onOpenBinder,
            onOpenSet = actions.onOpenSet,
            onOpenTrade = actions.onOpenTrade,
            onOpenAlerts = actions.onAlerts
        )
        PriceDateLine(data, actions.onSyncPrices)
    }
}

/** Date des cotes ; un tap relance l'actualisation. */
@Composable
internal fun PriceDateLine(data: HomeData, onSync: () -> Unit, modifier: Modifier = Modifier) {
    val failed = data.syncFailed && !data.isSyncing
    Text(
        text = when {
            data.isSyncing -> stringResource(R.string.prices_sync_running_short)
            data.priceDate == null -> stringResource(R.string.prices_none_yet)
            failed -> stringResource(R.string.prices_offline_date, data.priceDate)
            else -> stringResource(R.string.prices_date, data.priceDate)
        },
        style = MaterialTheme.typography.bodyMedium,
        fontSize = 13.sp,
        color = if (failed) ObsidianPalette.Danger else ObsidianPalette.TextMuted,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = stringResource(R.string.prices_refresh), onClick = onSync)
            .heightIn(min = 44.dp)
            .wrapContentHeight()
    )
}

/** Collection vide : inviter à ajouter une première carte. */
@Composable
internal fun EmptyCollection(onSearch: () -> Unit, onImport: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(ObsidianPalette.Surface).padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(stringResource(R.string.collection_ready), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
        Text(
            stringResource(R.string.empty_portfolio_help),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Button(
            onClick = onSearch,
            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
            shape = RoundedCornerShape(50),
            modifier = Modifier.heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.add_first_card), fontWeight = FontWeight.SemiBold) }
        TextButton(onClick = onImport, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.import_my_collection), color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Confirmation avant de retirer un objet (appui long sur une carte). */
@Composable
internal fun RemoveItemDialog(item: OwnedItem, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianPalette.Surface,
        titleContentColor = ObsidianPalette.TextPrimary,
        textContentColor = ObsidianPalette.TextSecondary,
        title = { Text(stringResource(R.string.remove_from_collection_q)) },
        text = { Text(stringResource(R.string.remove_entry_q, item.name)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(stringResource(R.string.delete), color = ObsidianPalette.Danger, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
        }
    )
}
