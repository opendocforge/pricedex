package fr.pepite.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CatchingPokemon
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.PortfolioSparkline
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ObsidianPortfolioScreen(
    engine: PriceDexEngine,
    summary: FfiPortfolioSummary,
    analytics: FfiPortfolioAnalytics,
    selectedCurrency: String,
    privacyMode: Boolean,
    historyRevision: Int,
    triggeredAlerts: List<FfiPriceAlert>,
    cardLookup: Map<String, FfiCard>,
    sealedLookup: Map<String, FfiSealedProduct>,
    priceFeedDate: String,
    isSyncingPrices: Boolean,
    syncErrorMsg: String?,
    onTogglePrivacy: () -> Unit,
    onSyncPrices: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenAnalytics: () -> Unit,
    onOpenPokedex: () -> Unit,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onGoToSearch: () -> Unit,
    goals: Set<CardGoal> = emptySet(),
    onOpenWishlist: () -> Unit = {},
    onOpenDuplicates: () -> Unit = {},
    onOpenBinder: (String) -> Unit = {},
    onOpenTrade: () -> Unit = {},
    onOpenScanner: () -> Unit = {},
    onOpenSync: () -> Unit = {}
) {
    val context = LocalContext.current
    // Raccourcis et premiers pas : comptes relus à chaque modification de la collection.
    val homeCounts by produceState(initialValue = HomeCounts(), historyRevision, summary.totalItems) {
        value = onEngine {
            val pinnedId = context.getSharedPreferences("pricedex_prefs", android.content.Context.MODE_PRIVATE)
                .getString(PINNED_BINDER_KEY, null)
            HomeCounts(
                wishlist = runCatching { engine.listWishlist().size }.getOrDefault(0),
                duplicates = runCatching { engine.listDuplicates().size }.getOrDefault(0),
                alerts = runCatching { engine.listPriceAlerts().size }.getOrDefault(0),
                pinnedBinder = pinnedId?.let { id -> runCatching { engine.listBinders() }.getOrDefault(emptyList()).firstOrNull { it.id == id } }
                    ?.let { it.id to it.name }
            )
        }
    }
    var firstStepsHidden by remember { mutableStateOf(areFirstStepsHidden(context)) }
    val homePrefs = remember { context.getSharedPreferences("pricedex_prefs", android.content.Context.MODE_PRIVATE) }
    var sortMode by remember { mutableStateOf(HomeSort.fromKey(homePrefs.getString(HOME_SORT_KEY, null))) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var pendingDeleteEntry by remember { mutableStateOf<Pair<String, String>?>(null) }
    var gridMode by remember { mutableStateOf(true) } // Grande grille visuelle 3 colonnes par défaut
    var selectedRange by remember { mutableIntStateOf(1) }
    val ranges = listOf(R.string.range_7d to 7u, R.string.range_30d to 30u, R.string.range_90d to 90u, R.string.range_1y to 365u)
    val historyPoints: List<FfiPortfolioPoint> by produceState(
        initialValue = emptyList(),
        selectedRange, selectedCurrency, historyRevision, summary.totalMarketValueCents
    ) {
        value = onEngine {
            runCatching { engine.getPortfolioHistoryInCurrency(ranges[selectedRange].second, selectedCurrency) }
                .getOrDefault(emptyList())
        }
    }
    // null sans historique réel (moins de 2 points, ou que des zéros) : on n'invente pas de courbe.
    val curveByRange: List<Float>? = remember(historyPoints, selectedCurrency) {
        val divisor = if (selectedCurrency == "JPY") 1f else 100f
        val pts = historyPoints.map { it.marketValueCents / divisor }
        pts.takeIf { it.size >= 2 && it.any { v -> v > 0f } }
    }

    val rangeLabel = stringResource(ranges[selectedRange].first)
    val periodChange: Triple<Long, Double, String>? = remember(historyPoints, curveByRange, rangeLabel) {
        val first = historyPoints.firstOrNull()?.marketValueCents ?: 0L
        val last = historyPoints.lastOrNull()?.marketValueCents ?: 0L
        if (curveByRange == null || first <= 0L) null
        else Triple(last - first, (last - first) * 100.0 / first, rangeLabel)
    }

    val sortedEntries = remember(summary.entries, sortMode, cardLookup, sealedLookup) {
        sortPortfolioEntries(summary.entries, sortMode) { entry ->
            cardLookup[entry.catalogId]?.nameFr ?: sealedLookup[entry.catalogId]?.nameFr ?: entry.catalogId
        }
    }
    val isPositive = summary.unrealizedPnlCents >= 0L
    val realizedInCurrency = remember(analytics.realizedProfitCents, selectedCurrency) {
        engine.convertEurCents(analytics.realizedProfitCents, selectedCurrency)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. En-tête : Discret à gauche, logo Pépite au centre, Alertes à droite
        item {
            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onTogglePrivacy, modifier = Modifier.align(Alignment.CenterStart)) {
                        Icon(
                            imageVector = if (privacyMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = stringResource(R.string.privacy_mode),
                            tint = ObsidianPalette.TextPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    PepiteWordmark()
                    IconButton(onClick = onOpenAlerts, modifier = Modifier.align(Alignment.CenterEnd)) {
                        Box {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsNone,
                                contentDescription = stringResource(R.string.price_alerts),
                                tint = ObsidianPalette.TextPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            if (triggeredAlerts.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianPalette.Danger)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Recherche rapide unifiée (cartes + coffrets/scellés), en pilule
        item {
            Surface(
                onClick = onGoToSearch,
                shape = RoundedCornerShape(50),
                color = ObsidianPalette.Surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.search_card_or_box_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 3. Valeur de la collection en grand, variation, courbe pleine largeur et périodes
        item {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatMoney(summary.totalMarketValueCents, selectedCurrency, privacyMode),
                            style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum", letterSpacing = (-1).sp),
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        // Variation sur la période choisie si l'historique existe, sinon depuis l'achat.
                        val (deltaCents, deltaPct, deltaLabel) = periodChange
                            ?: Triple(summary.unrealizedPnlCents, summary.roiPercent.toDouble(), stringResource(R.string.since_purchase))
                        val up = deltaCents >= 0L
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (privacyMode) "••••" else "${if (up) "+" else ""}${formatMoney(deltaCents, selectedCurrency, false)} (${if (up) "+" else ""}${String.format("%.1f", deltaPct)} %)",
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = if (privacyMode) ObsidianPalette.TextMuted else if (up) ObsidianPalette.Gain else ObsidianPalette.Danger
                            )
                            Text(
                                text = " · $deltaLabel",
                                style = MaterialTheme.typography.labelLarge,
                                color = ObsidianPalette.TextMuted
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = onOpenPokedex,
                        shape = RoundedCornerShape(50),
                        color = ObsidianPalette.Surface,
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.CatchingPokemon, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(14.dp))
                            Text(
                                text = "${analytics.pokedexOwned}/${analytics.pokedexTotal}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianPalette.TextPrimary
                            )
                        }
                    }
                    // Date des cotes, en petit à côté de la courbe ; un tap relance l'actualisation.
                    Text(
                        text = when {
                            isSyncingPrices -> stringResource(R.string.prices_sync_running_short)
                            syncErrorMsg != null -> stringResource(R.string.prices_offline_short, priceFeedDate)
                            else -> stringResource(R.string.prices_sync_short, priceFeedDate)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = if (syncErrorMsg != null && !isSyncingPrices) ObsidianPalette.Danger else ObsidianPalette.TextMuted,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onSyncPrices)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Courbe toujours affichée ; sans historique, la période ne changerait rien : état vide seul.
                if (curveByRange == null) {
                    Text(
                        text = stringResource(R.string.portfolio_no_history),
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextSecondary,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    // Bord à bord : la courbe déborde des marges de l'écran des deux côtés.
                    PortfolioSparkline(
                        points = curveByRange,
                        lineColor = ObsidianPalette.Accent,
                        baselineColor = ObsidianPalette.Border,
                        endInset = 18.dp,
                        modifier = Modifier.bleedHorizontally(16.dp).height(112.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        ranges.forEachIndexed { idx, (label, _) ->
                            val active = selectedRange == idx
                            Surface(
                                onClick = { selectedRange = idx },
                                shape = RoundedCornerShape(50),
                                color = if (active) ObsidianPalette.Surface else Color.Transparent,
                                modifier = Modifier.semantics { selected = active }
                            ) {
                                Text(
                                    text = stringResource(label),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

            }
        }

        // Premiers pas (facultatifs, masquables) : sans classement ni points.
        val firstSteps = listOf(
            FirstStep(R.string.first_step_scan, isFirstScanDone(context), onOpenScanner),
            FirstStep(R.string.first_step_add, summary.totalItems > 0u, onGoToSearch),
            FirstStep(R.string.first_step_wishlist, homeCounts.wishlist > 0, onGoToSearch),
            FirstStep(R.string.first_step_alert, homeCounts.alerts > 0, onOpenAlerts),
            FirstStep(R.string.first_step_sync, fr.pepite.app.CloudSyncClient.loadSession(context).isLoggedIn, onOpenSync)
        )
        if (!firstStepsHidden && firstSteps.any { !it.done }) {
            item {
                FirstStepsCard(firstSteps) {
                    setFirstStepsHidden(context, true)
                    firstStepsHidden = true
                }
            }
        }

        // Bannière alertes déclenchées
        if (triggeredAlerts.isNotEmpty()) {
            item {
                Surface(
                    onClick = onOpenAlerts,
                    shape = RoundedCornerShape(16.dp),
                    color = ObsidianPalette.Surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = pluralStringResource(R.plurals.alerts_reached, triggeredAlerts.size, triggeredAlerts.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        triggeredAlerts.take(2).forEach { a ->
                            val curStr = a.currentPriceCents?.let { formatMoney(it, a.currency, privacyMode) } ?: "—"
                            Text(
                                text = "${a.cardName} · $curStr (seuil ${formatMoney(a.thresholdCents, a.currency, privacyMode)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 4. En-tête de la galerie : « Ma collection » + Grille / Liste
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.collection_preview),
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = pluralStringResource(R.plurals.items_count, summary.totalItems.toInt(), summary.totalItems.toInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = ObsidianPalette.TextMuted
                        )
                        if (summary.entries.size > 1) {
                            Spacer(Modifier.width(8.dp))
                            Box {
                                SortChip(label = stringResource(sortMode.labelRes)) { sortMenuOpen = true }
                                DropdownMenu(
                                    expanded = sortMenuOpen,
                                    onDismissRequest = { sortMenuOpen = false },
                                    modifier = Modifier.background(ObsidianPalette.Surface)
                                ) {
                                    HomeSort.entries.forEach { mode ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(mode.labelRes),
                                                    color = ObsidianPalette.TextPrimary,
                                                    fontWeight = if (mode == sortMode) FontWeight.SemiBold else FontWeight.Normal
                                                )
                                            },
                                            trailingIcon = if (mode == sortMode) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                sortMode = mode
                                                sortMenuOpen = false
                                                homePrefs.edit().putString(HOME_SORT_KEY, mode.key).apply()
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row {
                    IconButton(onClick = { gridMode = true }, modifier = Modifier.semantics { selected = gridMode }) {
                        Icon(
                            imageVector = Icons.Rounded.GridView,
                            contentDescription = stringResource(R.string.gallery_view),
                            tint = if (gridMode) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = { gridMode = false }, modifier = Modifier.semantics { selected = !gridMode }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ViewList,
                            contentDescription = stringResource(R.string.list_view),
                            tint = if (!gridMode) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        if (sortedEntries.isEmpty()) {
            item {
                HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(stringResource(R.string.collection_ready), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                        Text(
                            text = stringResource(R.string.empty_portfolio_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextSecondary
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = onGoToSearch,
                            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(stringResource(R.string.add_first_card), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else if (gridMode) {
            // 5A. GRANDE GALERIE VISUELLE 3 COLONNES (plein cadre + pastille prix flottante)
            val rows = sortedEntries.chunked(3)
            items(rows, key = { row -> row.joinToString("_") { it.entryId } }) { rowEntries ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowEntries.forEach { entry ->
                        val cardMeta = cardLookup[entry.catalogId]
                        val sealedMeta = if (entry.itemKind != "card") sealedLookup[entry.catalogId] else null
                        val displayName = cardMeta?.nameFr ?: sealedMeta?.nameFr ?: entry.catalogId
                        val imageUrl = cardMeta?.imageUrl ?: sealedMeta?.let { sealedImageUrl(it.id) }
                        val fallbackLabel = cardMeta?.number ?: "BOX"
                        val isHighValue = entry.totalMarketValueCents >= 10_000L

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(63f / 88f)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isHighValue) 1.5.dp else 1.dp,
                                    color = if (isHighValue) ObsidianPalette.Accent.copy(alpha = 0.4f) else ObsidianPalette.Border,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .background(ObsidianPalette.SurfaceElevated)
                                .combinedClickable(
                                    onClick = {
                                        if (entry.itemKind == "card") {
                                            onOpenCard(entry.catalogId)
                                        } else {
                                            onOpenSealed(entry.catalogId)
                                        }
                                    },
                                    onLongClick = {
                                        pendingDeleteEntry = entry.entryId to displayName
                                    }
                                )
                        ) {
                            CardArtworkImage(
                                imageUrl = imageUrl,
                                cardName = displayName,
                                cardNumber = fallbackLabel,
                                thumbnail = true,
                                modifier = Modifier.fillMaxSize()
                            )

                            // Badge quantité (×2+) ou SCELLÉ en haut à gauche
                            if (entry.quantity > 1u || entry.itemKind != "card") {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = ObsidianPalette.Background.copy(alpha = 0.8f),
                                    border = BorderStroke(0.5.dp, ObsidianPalette.Border),
                                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp)
                                ) {
                                    Text(
                                        text = buildString {
                                            if (entry.itemKind != "card") append("BOX")
                                            if (entry.itemKind != "card" && entry.quantity > 1u) append(" ")
                                            if (entry.quantity > 1u) append("×${entry.quantity}")
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianPalette.Accent,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            // Pastille prix flottante en bas à droite (style galerie premium)
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = ObsidianPalette.Background.copy(alpha = 0.85f),
                                border = BorderStroke(0.6.dp, ObsidianPalette.Border),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (privacyMode) "••••" else formatGalleryPrice(entry.totalMarketValueCents, selectedCurrency),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ObsidianPalette.TextPrimary,
                                        maxLines = 1
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if ((entry.unrealizedPnlCents ?: 0L) >= 0L) ObsidianPalette.Gain
                                                else ObsidianPalette.Danger
                                            )
                                    )
                                }
                            }
                        }
                    }
                    // Compléter la dernière ligne pour garder des colonnes de largeur identique
                    repeat(3 - rowEntries.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            // 5B. VUE LISTE DÉTAILLÉE (accessible en 1 tap)
            items(sortedEntries, key = { it.entryId }) { entry ->
                val cardMeta = cardLookup[entry.catalogId]
                val sealedMeta = if (entry.itemKind != "card") sealedLookup[entry.catalogId] else null
                val displayName = cardMeta?.nameFr ?: sealedMeta?.nameFr ?: entry.catalogId
                HairlineCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (entry.itemKind == "card") onOpenCard(entry.catalogId)
                        else onOpenSealed(entry.catalogId)
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (cardMeta != null) {
                            CardArtworkImage(
                                imageUrl = cardMeta.imageUrl,
                                cardName = cardMeta.nameFr,
                                cardNumber = cardMeta.number,
                                thumbnail = true,
                                compactPlaceholder = true,
                                modifier = Modifier.width(40.dp).height(56.dp).clip(RoundedCornerShape(6.dp))
                            )
                        } else if (sealedMeta != null) {
                            CardArtworkImage(
                                imageUrl = sealedImageUrl(sealedMeta.id),
                                cardName = sealedMeta.nameFr,
                                cardNumber = "BOX",
                                thumbnail = true,
                                compactPlaceholder = true,
                                modifier = Modifier.width(44.dp).height(56.dp).clip(RoundedCornerShape(6.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    when {
                                        cardMeta != null -> append("#${cardMeta.number} · ")
                                        sealedMeta != null -> append("${sealedCategoryLabel(context, sealedMeta.category)} · ")
                                    }
                                    append("×${entry.quantity}")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.TextMuted
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = formatMoney(entry.totalMarketValueCents, selectedCurrency, privacyMode),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                                color = ObsidianPalette.TextPrimary
                            )
                            entry.unrealizedPnlCents?.let { pnl ->
                                Text(
                                    text = if (privacyMode) "•••" else "${if (pnl >= 0) "+" else ""}${formatMoney(pnl, selectedCurrency, false)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = if (privacyMode) ObsidianPalette.TextMuted else if (pnl >= 0) ObsidianPalette.Gain else ObsidianPalette.Danger
                                )
                            }
                        }
                        IconButton(onClick = { pendingDeleteEntry = entry.entryId to displayName }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.remove), tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // 6. Répartition (brutes, gradées, scellé, réalisé), sous les cartes, en une barre épurée
        if (summary.totalItems > 0u) {
            item {
                AllocationSection(
                    rawCents = summary.singlesValueCents,
                    gradedCents = summary.gradedValueCents,
                    sealedCents = summary.sealedValueCents,
                    realizedCents = realizedInCurrency,
                    currency = selectedCurrency,
                    privacyMode = privacyMode,
                    onClick = onOpenAnalytics
                )
            }
        }

        // 7. Raccourcis (Wishlist, Doublons, Alertes…) sous les cartes
        item {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.shortcuts_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = ObsidianPalette.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                HomeShortcuts(
                    goals = goals,
                    counts = homeCounts,
                    onOpenWishlist = onOpenWishlist,
                    onOpenDuplicates = onOpenDuplicates,
                    onOpenBinder = onOpenBinder,
                    onOpenTrade = onOpenTrade,
                    onOpenAlerts = onOpenAlerts
                )
            }
        }
    }

    pendingDeleteEntry?.let { (entryId, name) ->
        AlertDialog(
            onDismissRequest = { pendingDeleteEntry = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.remove_from_collection_q)) },
            text = { Text(stringResource(R.string.remove_entry_q, name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntry = null
                        onRemoveEntry(entryId)
                    }
                ) { Text(stringResource(R.string.delete), color = ObsidianPalette.Danger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteEntry = null }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }
}

private fun formatGalleryPrice(minorUnits: Long, currency: String): String {
    if (minorUnits <= 0L) return "—"
    if (currency == "JPY") return String.format("%,d ¥", minorUnits)
    val sym = when (currency) {
        "USD" -> "$"
        "GBP" -> "£"
        "CHF" -> "CHF"
        "CAD" -> "CA$"
        else -> "€"
    }
    return when {
        minorUnits < 1_000L -> String.format("%.2f%s", minorUnits / 100.0, sym)
        minorUnits < 10_000L -> String.format("%.0f%s", minorUnits / 100.0, sym)
        else -> String.format("%.0f%s", minorUnits / 100.0, sym)
    }
}

/** Élargit un élément au-delà des marges horizontales de son parent (courbe bord à bord). */
private fun Modifier.bleedHorizontally(bleed: Dp): Modifier = layout { measurable, constraints ->
    val extra = bleed.roundToPx()
    val width = constraints.maxWidth + extra * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

@Composable
private fun AllocationSection(
    rawCents: Long,
    gradedCents: Long,
    sealedCents: Long,
    realizedCents: Long,
    currency: String,
    privacyMode: Boolean,
    onClick: () -> Unit
) {
    val parts = listOf(
        Triple(R.string.allocation_raw, rawCents, ObsidianPalette.Accent),
        Triple(R.string.allocation_graded, gradedCents, ObsidianPalette.Accent.copy(alpha = 0.55f)),
        Triple(R.string.allocation_sealed, sealedCents, ObsidianPalette.Accent.copy(alpha = 0.25f))
    )
    val total = parts.sumOf { it.second.coerceAtLeast(0L) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.allocation_title),
                style = MaterialTheme.typography.titleSmall,
                color = ObsidianPalette.TextSecondary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            val rpPos = realizedCents >= 0L
            Text(
                text = stringResource(R.string.allocation_realized) + "  ",
                style = MaterialTheme.typography.labelMedium,
                color = ObsidianPalette.TextMuted
            )
            Text(
                text = if (privacyMode) "••••" else "${if (rpPos) "+" else ""}${formatMoney(realizedCents, currency, false)}",
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = if (privacyMode) ObsidianPalette.TextSecondary else if (rpPos) ObsidianPalette.Gain else ObsidianPalette.Danger
            )
        }
        // Une seule barre fine, segmentée par part de valeur.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(ObsidianPalette.BorderSubtle),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (total > 0L) {
                parts.filter { it.second > 0L }.forEach { (_, cents, color) ->
                    Box(
                        modifier = Modifier
                            .weight(cents.toFloat() / total)
                            .fillMaxHeight()
                            .background(color)
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            parts.forEach { (label, cents, color) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                    Column {
                        Text(text = stringResource(label), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                        Text(
                            text = formatMoney(cents, currency, privacyMode),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

internal const val PINNED_BINDER_KEY = "pinned_binder_id"

internal data class HomeCounts(
    val wishlist: Int = 0,
    val duplicates: Int = 0,
    val alerts: Int = 0,
    val pinnedBinder: Pair<String, String>? = null
)

private enum class HomeShortcut { WISHLIST, DUPLICATES, BINDER, TRADES, ALERTS }

/** Raccourcis sous la valeur, dans l'ordre des objectifs choisis à la prise en main. */
@Composable
private fun HomeShortcuts(
    goals: Set<CardGoal>,
    counts: HomeCounts,
    onOpenWishlist: () -> Unit,
    onOpenDuplicates: () -> Unit,
    onOpenBinder: (String) -> Unit,
    onOpenTrade: () -> Unit,
    onOpenAlerts: () -> Unit
) {
    val order = buildList {
        if (CardGoal.COLLECT in goals) addAll(listOf(HomeShortcut.WISHLIST, HomeShortcut.BINDER, HomeShortcut.DUPLICATES))
        if (CardGoal.PLAY in goals) addAll(listOf(HomeShortcut.DUPLICATES, HomeShortcut.TRADES))
        if (CardGoal.INVEST in goals) add(HomeShortcut.ALERTS)
        if (CardGoal.SELL in goals) addAll(listOf(HomeShortcut.ALERTS, HomeShortcut.DUPLICATES))
        addAll(listOf(HomeShortcut.DUPLICATES, HomeShortcut.WISHLIST, HomeShortcut.BINDER, HomeShortcut.ALERTS))
    }.distinct().filter { it != HomeShortcut.BINDER || counts.pinnedBinder != null }

    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(order) { shortcut ->
            when (shortcut) {
                HomeShortcut.WISHLIST -> ShortcutChip(Icons.Rounded.Favorite, "${stringResource(R.string.wishlist)} · ${counts.wishlist}", onOpenWishlist)
                HomeShortcut.DUPLICATES -> ShortcutChip(Icons.Rounded.ContentCopy, "${stringResource(R.string.duplicates)} · ${counts.duplicates}", onOpenDuplicates)
                HomeShortcut.BINDER -> counts.pinnedBinder?.let { (id, name) ->
                    ShortcutChip(Icons.Rounded.Folder, stringResource(R.string.shortcut_pinned_binder, name)) { onOpenBinder(id) }
                }
                HomeShortcut.TRADES -> ShortcutChip(Icons.Rounded.SwapHoriz, stringResource(R.string.shortcut_trades), onOpenTrade)
                HomeShortcut.ALERTS -> ShortcutChip(Icons.Rounded.NotificationsNone, "${stringResource(R.string.shortcut_alerts)} · ${counts.alerts}", onOpenAlerts)
            }
        }
    }
}

@Composable
private fun ShortcutChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = ObsidianPalette.TextPrimary, maxLines = 1)
        }
    }
}

private data class FirstStep(val labelRes: Int, val done: Boolean, val action: () -> Unit)

@Composable
private fun FirstStepsCard(steps: List<FirstStep>, onHide: () -> Unit) {
    HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.first_steps_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                    Text(
                        stringResource(R.string.first_steps_progress, steps.count { it.done }, steps.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                TextButton(onClick = onHide) {
                    Text(stringResource(R.string.first_steps_hide), color = ObsidianPalette.TextSecondary)
                }
            }
            steps.forEach { step ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !step.done, onClick = step.action)
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (step.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (step.done) ObsidianPalette.Gain else ObsidianPalette.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        stringResource(step.labelRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (step.done) ObsidianPalette.TextMuted else ObsidianPalette.TextPrimary,
                        textDecoration = if (step.done) androidx.compose.ui.text.style.TextDecoration.LineThrough else null
                    )
                }
            }
        }
    }
}

internal const val HOME_SORT_KEY = "home_sort"

/** Ordre de la galerie de l'accueil, mémorisé entre deux lancements. */
internal enum class HomeSort(val key: String, val labelRes: Int) {
    VALUE_DESC("value_desc", R.string.sort_value_desc),
    VALUE_ASC("value_asc", R.string.sort_value_asc),
    RECENT("recent", R.string.sort_recent),
    OLDEST("oldest", R.string.sort_oldest),
    NAME("name", R.string.sort_name),
    GAIN("gain", R.string.sort_gain);

    companion object {
        fun fromKey(key: String?): HomeSort = entries.firstOrNull { it.key == key } ?: VALUE_DESC
    }
}

internal fun sortPortfolioEntries(
    entries: List<uniffi.pricedex_ffi.FfiPortfolioEntry>,
    mode: HomeSort,
    nameOf: (uniffi.pricedex_ffi.FfiPortfolioEntry) -> String
): List<uniffi.pricedex_ffi.FfiPortfolioEntry> = when (mode) {
    HomeSort.VALUE_DESC -> entries.sortedByDescending { it.totalMarketValueCents }
    // Les objets sans cote (0) passent après les autres, pas en tête.
    HomeSort.VALUE_ASC -> entries.sortedWith(compareBy({ it.totalMarketValueCents <= 0L }, { it.totalMarketValueCents }))
    HomeSort.RECENT -> entries.sortedWith(compareByDescending<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.addedAtUnix }.thenByDescending { it.totalMarketValueCents })
    HomeSort.OLDEST -> entries.sortedWith(compareBy<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.addedAtUnix }.thenByDescending { it.totalMarketValueCents })
    HomeSort.NAME -> {
        val collator = java.text.Collator.getInstance(java.util.Locale.FRENCH).apply { strength = java.text.Collator.PRIMARY }
        entries.sortedWith(compareBy(collator) { nameOf(it) })
    }
    // Sans prix d'achat, pas de plus-value connue : ces lignes passent en dernier.
    HomeSort.GAIN -> entries.sortedWith(compareBy<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.unrealizedPnlCents == null }.thenByDescending { it.unrealizedPnlCents ?: 0L })
}

@Composable
private fun SortChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.sort_by), tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(18.dp))
        }
    }
}

/** Logo de l'accueil : la marque et le nom « Pépite », centrés. */
@Composable
internal fun PepiteWordmark(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_pricedex_mark),
            contentDescription = stringResource(R.string.cd_logo),
            tint = ObsidianPalette.TextPrimary,
            modifier = Modifier.size(28.dp)
        )
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.5).sp),
            color = ObsidianPalette.TextPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}
