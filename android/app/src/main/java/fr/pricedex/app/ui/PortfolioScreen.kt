package fr.pricedex.app.ui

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
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CatchingPokemon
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.R
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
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
    onGoToSearch: () -> Unit
) {
    val context = LocalContext.current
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

    val sortedEntries = remember(summary.entries) {
        summary.entries.sortedByDescending { it.totalMarketValueCents }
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
        // 1. En-tête : logo + date des cotes à gauche, Discret et Alertes à droite
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onSyncPrices)
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_pricedex_mark),
                        contentDescription = stringResource(R.string.cd_logo),
                        tint = ObsidianPalette.TextPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = when {
                            isSyncingPrices -> stringResource(R.string.prices_refreshing)
                            syncErrorMsg != null -> stringResource(R.string.prices_offline_since, priceFeedDate)
                            else -> stringResource(R.string.prices_last_sync, priceFeedDate)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (syncErrorMsg != null && !isSyncingPrices) ObsidianPalette.Danger else ObsidianPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onTogglePrivacy) {
                        Icon(
                            imageVector = if (privacyMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = stringResource(R.string.privacy_mode),
                            tint = ObsidianPalette.TextPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = onOpenAlerts) {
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
                }

                Spacer(Modifier.height(14.dp))

                // Sans historique, la période ne changerait rien : état vide seul.
                if (curveByRange == null) {
                    Text(
                        text = stringResource(R.string.portfolio_no_history),
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextSecondary,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    PortfolioSparkline(
                        points = curveByRange,
                        lineColor = ObsidianPalette.Accent,
                        baselineColor = ObsidianPalette.Border,
                        modifier = Modifier.fillMaxWidth().height(96.dp)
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

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)

                // Répartition, à plat ; un tap ouvre l'analyse.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenAnalytics)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AllocationColumn(stringResource(R.string.allocation_raw), formatMoney(summary.singlesValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                    AllocationColumn(stringResource(R.string.allocation_graded), formatMoney(summary.gradedValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                    AllocationColumn(stringResource(R.string.allocation_sealed), formatMoney(summary.sealedValueCents, selectedCurrency, privacyMode), ObsidianPalette.TextPrimary)
                    val rpPos = realizedInCurrency >= 0L
                    AllocationColumn(
                        stringResource(R.string.allocation_realized),
                        if (privacyMode) "••••" else "${if (rpPos) "+" else ""}${formatMoney(realizedInCurrency, selectedCurrency, false)}",
                        if (privacyMode) ObsidianPalette.TextSecondary else if (rpPos) ObsidianPalette.Gain else ObsidianPalette.Danger
                    )
                }
                HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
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
                Column {
                    Text(
                        text = stringResource(R.string.collection_preview),
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = pluralStringResource(R.plurals.items_sorted_by_value, summary.totalItems.toInt(), summary.totalItems.toInt()),
                        style = MaterialTheme.typography.labelMedium,
                        color = ObsidianPalette.TextMuted
                    )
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

@Composable
private fun AllocationColumn(label: String, value: String, valueColor: Color) {
    Column {
        Text(text = label, fontSize = 11.sp, color = ObsidianPalette.TextMuted)
        Spacer(Modifier.height(1.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
