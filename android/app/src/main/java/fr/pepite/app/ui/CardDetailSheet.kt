package fr.pepite.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import fr.pepite.app.PriceAlertWorker
import fr.pepite.app.R
import fr.pepite.app.ui.theme.AppStyle
import fr.pepite.app.ui.theme.DividerColor
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiOwnedCopy
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiPriceChart
import uniffi.pricedex_ffi.PriceDexEngine

@Composable
fun CardDetailSheet(
    engine: PriceDexEngine,
    cardId: String,
    sets: List<FfiCardSet> = emptyList(),
    /** Couleur de l'intercalaire de chaque extension commencée (style Classeur). */
    binderColors: Map<String, DividerColor> = emptyMap(),
    onCreateAlert: (String) -> Unit = {},
    onCollectionChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    // La fiche peut passer à l'autre impression (FR ↔ JP) sans se refermer.
    var shownCardId by remember(cardId) { mutableStateOf(cardId) }
    CardDetailContent(
        engine = engine,
        cardId = shownCardId,
        sets = sets,
        binderColors = binderColors,
        onOpenCard = { shownCardId = it },
        onCreateAlert = onCreateAlert,
        onCollectionChanged = onCollectionChanged,
        onDismiss = onDismiss
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardDetailContent(
    engine: PriceDexEngine,
    cardId: String,
    sets: List<FfiCardSet>,
    binderColors: Map<String, DividerColor>,
    onOpenCard: (String) -> Unit,
    onCreateAlert: (String) -> Unit,
    onCollectionChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Non lié à cardId : la fiche précédente reste affichée pendant le chargement de l'autre version.
    var detail by remember { mutableStateOf<FfiCardDetail?>(null) }
    var loadFailed by remember(cardId) { mutableStateOf(false) }
    var versions by remember(cardId) { mutableStateOf<List<FfiCard>>(emptyList()) }
    var cardAlerts by remember(cardId) { mutableStateOf<List<FfiPriceAlert>>(emptyList()) }
    var alertThresholdCents by remember(cardId) { mutableStateOf<Long?>(null) }
    var binders by remember(cardId) { mutableStateOf<List<FfiBinder>>(emptyList()) }
    var chart by remember(cardId) { mutableStateOf<FfiPriceChart?>(null) }
    var place by remember(cardId) { mutableStateOf<Pair<Int, Int>?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showFullscreenCard by remember { mutableStateOf(false) }
    var copyToSell by remember { mutableStateOf<FfiOwnedCopy?>(null) }
    /** Langue touchée dans la fiche ; `null` tant que l'app choisit. */
    var chosenLanguage by remember(cardId) { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    suspend fun activeAlerts(): List<FfiPriceAlert> = onEngine {
        runCatching { engine.listPriceAlerts() }.getOrDefault(emptyList()).filter { it.catalogId == cardId && !it.triggered }
    }

    // La fiche est lue hors du thread principal ; la feuille s'ouvre une fois les données prêtes.
    LaunchedEffect(cardId) {
        val loaded = onEngine { runCatching { engine.getCardDetail(cardId) }.getOrNull() }
        binders = onEngine { runCatching { engine.listBinders() }.getOrDefault(emptyList()) }
        versions = onEngine { runCatching { engine.listCardVersions(cardId) }.getOrDefault(emptyList()) }
        cardAlerts = activeAlerts()
        if (loaded == null) {
            loadFailed = true
        } else {
            alertThresholdCents = loaded.card.marketPriceEurCents?.takeIf { it > 0 }?.let { suggestedAlertThreshold(it) }
            detail = loaded
        }
    }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(5_000)
            feedback = null
        }
    }

    /** Applique un changement de la collection hors du thread principal, puis relit la carte. */
    fun change(failure: String, action: () -> String?) {
        scope.launch {
            runCatching { onEngine(action) }
                .onSuccess { message ->
                    onEngine { runCatching { engine.getCardDetail(cardId) }.getOrNull() }?.let { detail = it }
                    message?.let { feedback = it }
                    onCollectionChanged()
                }
                .onFailure { feedback = "$failure : ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    fun createQuickAlert(name: String, cents: Long) {
        scope.launch {
            runCatching { onEngine { engine.createPriceAlert(cardId, "FR", "below", cents, "EUR") } }
                .onSuccess {
                    PriceAlertWorker.schedulePeriodicCheck(context)
                    cardAlerts = activeAlerts()
                    feedback = context.getString(R.string.alert_active_below, name, formatEuroCents(cents))
                }
                .onFailure { feedback = context.getString(R.string.alert_not_created, it.message ?: it.javaClass.simpleName) }
        }
    }
    var pendingAlert by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        // L'alerte est créée même si les notifications sont refusées : elle reste visible dans l'app.
        pendingAlert?.let { (name, cents) -> createQuickAlert(name, cents) }
        pendingAlert = null
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scrollState = remember(cardId) { ScrollState(0) }
    val current = detail
    if (current == null) {
        if (loadFailed) LaunchedEffect(Unit) { onDismiss() }
        return
    }
    // La carte telle qu'elle est imprimée dans la langue montrée.
    val shownLanguage = chosenLanguage ?: current.shownLanguage
    val printed = current.printed.firstOrNull { it.language == shownLanguage }
    val card = if (printed == null) current.card else current.card.copy(name = printed.name, imageUrl = printed.imageUrl)
    val addLanguage = chosenLanguage ?: defaultAddLanguage(context, card.setId)
    val style = ObsidianPalette.style

    // Vitrine : la fiche, et l'app derrière elle, prennent la couleur de la carte.
    LaunchedEffect(card.imageUrl, style) {
        if (style == AppStyle.VITRINE) CardTones.load(context, card.imageUrl)?.let { ObsidianPalette.showOpenCardTone(it) }
    }
    DisposableEffect(Unit) { onDispose { ObsidianPalette.showOpenCardTone(null) } }
    // Classeur : la page et la case de la carte dans son extension.
    LaunchedEffect(card.id, style) {
        if (style == AppStyle.CLASSEUR) {
            place = onEngine { runCatching { engine.getBinderGrid(card.setId) }.getOrDefault(emptyList()) }.let(::BinderPages).locate(card.id)
        }
    }

    val page = CardPage(
        detail = current.copy(card = card),
        setName = sets.firstOrNull { it.id == card.setId }?.name,
        recent = recentChange(chart),
        range = priceRange(chart, card.marketPriceEurCents, current.floorEurCents),
        place = place?.let { (sheet, pocket) -> BinderPlace(sheet + 1, pocket + 1, binderColors[card.setId]) }
    )

    fun openExternalUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianPalette.Background,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = {
            Box(Modifier.padding(top = 8.dp).size(32.dp, 4.dp).clip(CircleShape).background(ObsidianPalette.TextMuted.copy(alpha = 0.5f)))
        }
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.95f)) {
            CardTopBar(
                wished = current.inWishlist,
                onBack = onDismiss,
                onAlert = { onCreateAlert(cardId) },
                onToggleWish = {
                    change(context.getString(R.string.err_wishlist_unchanged)) {
                        engine.toggleWishlist(cardId, addLanguage, page.priceCents)
                        null
                    }
                }
            )
            Column(Modifier.weight(1f).verticalScroll(scrollState)) {
                val onZoom = { showFullscreenCard = true }
                val languages = @Composable { modifier: Modifier, alignment: Alignment.Horizontal ->
                    PrintedLanguages(current.printed, shownLanguage, modifier, alignment) { chosenLanguage = it }
                }
                when (style) {
                    AppStyle.BOURSE -> BourseHero(page, languages, onZoom)
                    AppStyle.VITRINE -> VitrineHero(page, languages, onZoom)
                    AppStyle.CLASSEUR -> ClasseurHero(page, languages, onZoom)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(if (style == AppStyle.CLASSEUR) ObsidianPalette.Surface else Color.Transparent)
                        .padding(top = 16.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    val side = Modifier.padding(horizontal = 20.dp)
                    if (page.priceCents == null) {
                        Text(
                            noPriceMessage(current),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianPalette.TextSecondary,
                            modifier = side
                        )
                    }
                    val copies = @Composable {
                        OwnedCopies(
                            current,
                            onSold = { copyToSell = it },
                            onRemove = { copy ->
                                change(context.getString(R.string.err_delete_failed)) {
                                    engine.removeCollectionEntry(copy.entryId)
                                    context.getString(R.string.copy_removed)
                                }
                            },
                            modifier = side
                        )
                    }
                    // Ce qui compte d'abord : la courbe pour la Bourse, l'exemplaire pour les deux autres.
                    if (style != AppStyle.BOURSE) copies()
                    MarketPriceChart(
                        engine = engine,
                        itemKind = "card",
                        catalogId = card.id,
                        boughtCents = averagePurchaseCents(current.ownedCopies),
                        severalBought = current.ownedCopies.sumOf { it.quantity.toInt() } > 1,
                        inset = 20.dp,
                        onChart = { chart = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (style == AppStyle.BOURSE) copies()

                    PriceSources(current, onReport = { openExternalUrl(priceIssueUrl(context, current, page.priceCents ?: 0L)) }, modifier = side)

                    // Même illustration dans les autres langues : une ligne chacune, la plus ressemblante.
                    val otherLanguages = versions.distinctBy { singleLanguage(it.id) }
                    if (otherLanguages.isNotEmpty()) {
                        Column(side, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            otherLanguages.forEach { other -> OtherVersionRow(other) { onOpenCard(other.id) } }
                        }
                    }

                    // Alerte en un geste, préremplie un peu sous la cote
                    alertThresholdCents?.let { threshold ->
                        Box(side) {
                            QuickAlertCard(
                                thresholdCents = threshold,
                                activeAlerts = cardAlerts,
                                onThresholdChange = { alertThresholdCents = it },
                                onCreate = {
                                    val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    if (needsPermission) {
                                        pendingAlert = card.name to threshold
                                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        createQuickAlert(card.name, threshold)
                                    }
                                },
                                onDelete = { alert ->
                                    scope.launch {
                                        runCatching { onEngine { engine.deletePriceAlert(alert.alertId) } }
                                        cardAlerts = cardAlerts.filterNot { it.alertId == alert.alertId }
                                    }
                                }
                            )
                        }
                    }

                    // Cardmarket : la fiche exacte du produit quand on la connaît, sinon une recherche sur son nom anglais.
                    Column(side, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val query = Uri.encode("${card.name} ${card.number.substringBefore("/")}")
                        MarketLinkButtons(rememberMarketLinks(engine, "card", card.id))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MarketLinkChip("eBay", ObsidianPalette.TextSecondary, Modifier.weight(1f)) {
                                openExternalUrl("https://www.ebay.fr/sch/i.html?_nkw=$query")
                            }
                            MarketLinkChip(stringResource(R.string.ebay_sold_listings), ObsidianPalette.TextSecondary, Modifier.weight(1f)) {
                                openExternalUrl("https://www.ebay.fr/sch/i.html?_nkw=$query&LH_Sold=1&LH_Complete=1")
                            }
                            MarketLinkChip("Vinted", ObsidianPalette.TextSecondary, Modifier.weight(1f)) {
                                openExternalUrl("https://www.vinted.fr/catalog?search_text=$query")
                            }
                        }
                    }

                    PriceTables(current, side)
                }
            }

            feedback?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = ObsidianPalette.TextPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianPalette.SurfaceElevated)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
            // Toujours visible, quelle que soit la position dans la fiche.
            CardActionBar(current.ownedCopies, onAdd = { showAddDialog = true }, onSold = { copyToSell = it })
        }
    }

    if (showAddDialog) {
        AddCopyDialog(
            detail = current,
            initialLanguage = addLanguage,
            binders = binders,
            onAdd = { request ->
                showAddDialog = false
                change(context.getString(R.string.err_add_failed)) {
                    engine.addCardToCollection(request)
                    context.getString(R.string.card_added_detail, request.language, request.condition)
                }
            },
            onDismiss = { showAddDialog = false }
        )
    }
    copyToSell?.let { copy ->
        SoldCopyDialog(
            // La valeur de cet exemplaire (état ou note), à défaut la cote de la carte.
            suggestedCents = copy.valueCents?.let { it / copy.quantity.toLong().coerceAtLeast(1L) } ?: page.priceCents ?: 0L,
            onConfirm = { soldCents, feesCents ->
                copyToSell = null
                change(context.getString(R.string.err_sale_not_saved)) {
                    val record = engine.markEntrySoldWithFees(copy.entryId, soldCents, feesCents, "EUR")
                    context.getString(R.string.sold_net_profit, formatEuroCents(record.realizedProfitCents))
                }
            },
            onDismiss = { copyToSell = null }
        )
    }
    if (showFullscreenCard) FullscreenCard(card) { showFullscreenCard = false }
}

@Composable
private fun CardTopBar(wished: Boolean, onBack: () -> Unit, onAlert: () -> Unit, onToggleWish: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.close), tint = ObsidianPalette.TextPrimary)
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onAlert) {
            Icon(Icons.Rounded.NotificationsNone, stringResource(R.string.create_price_alert), tint = ObsidianPalette.TextPrimary)
        }
        IconButton(onClick = onToggleWish) {
            Icon(
                if (wished) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                stringResource(if (wished) R.string.unwish_card else R.string.wish_card),
                tint = if (wished) ObsidianPalette.Danger else ObsidianPalette.TextPrimary
            )
        }
    }
}

/** D'où vient la cote : chaque source connue, sa date, et le lien pour signaler une erreur. */
@Composable
private fun PriceSources(detail: FfiCardDetail, onReport: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val rows = buildList {
        detail.trendEurCents?.let {
            add(stringResource(if (detail.priceSource == "cardmarket_estimate") R.string.source_cardmarket_estimate else R.string.source_cardmarket_trend) to formatEuroCents(it))
        }
        detail.floorEurCents?.let { add(stringResource(R.string.source_cardmarket_floor) to formatEuroCents(it)) }
        detail.usdMarketCents?.let { add(stringResource(R.string.source_tcgplayer_us) to formatMoney(it, "USD")) }
    }
    if (rows.isEmpty()) return
    Column(modifier.fillMaxWidth()) {
        rows.forEachIndexed { i, (label, value) -> LedgerRow(label, value, last = i == rows.lastIndex) }
        val provenance = priceProvenance(context, detail.priceSource, detail.priceRecordedAtIso, noPriceText(detail.noPriceReason))
        Text(
            provenance.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (provenance.stale) ObsidianPalette.Danger else ObsidianPalette.TextMuted,
            modifier = Modifier.padding(top = 4.dp)
        )
        if (detail.priceSource == "cardmarket_estimate") {
            Text(stringResource(R.string.price_estimate_note), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
        }
        Text(
            stringResource(R.string.report_price_error),
            style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
            color = ObsidianPalette.TextSecondary,
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onReport).padding(vertical = 10.dp)
        )
    }
}

/** Prix par état, par version et par note ; « ≈ » devant ce qui est calculé et non relevé. */
@Composable
private fun PriceTables(detail: FfiCardDetail, modifier: Modifier = Modifier) {
    if ((detail.card.marketPriceEurCents ?: 0L) > 0L && detail.conditionPrices.isNotEmpty()) {
        Box(modifier) {
            CollapsibleSection(stringResource(R.string.by_condition), initiallyExpanded = false) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    detail.conditionPrices.forEach { option ->
                        PriceCell(option.condition, formatCompactEuroCents(option.priceCents), false, Modifier.weight(1f))
                    }
                }
            }
        }
    }
    if (detail.variantPrices.size > 1) {
        Box(modifier) {
            CollapsibleSection(stringResource(R.string.by_variant), initiallyExpanded = false) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(detail.variantPrices) {
                        val label = if (it.usMarket) stringResource(R.string.variant_us, it.label) else it.label
                        PriceCell(label, it.priceCents?.let { cents -> formatEuroCents(cents) } ?: "—", false)
                    }
                }
                if (detail.variantPrices.any { it.usMarket }) Legend(R.string.variant_us_legend)
            }
        }
    }
    if (detail.gradedEstimates.isNotEmpty()) {
        Box(modifier) {
            CollapsibleSection(stringResource(R.string.graded_estimates), initiallyExpanded = false) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(detail.gradedEstimates) { PriceCell(it.label, formatEuroCents(it.estimatedEurCents), it.isEstimate) }
                }
                if (detail.gradedEstimates.any { it.isEstimate }) Legend(R.string.graded_estimate_legend)
            }
        }
    }
}

@Composable
private fun PriceCell(label: String, price: String, estimate: Boolean, modifier: Modifier = Modifier) {
    HairlineCard(cornerRadius = 10.dp, backgroundColor = ObsidianPalette.SurfaceElevated, modifier = modifier) {
        Column(Modifier.padding(horizontal = 9.dp, vertical = 8.dp)) {
            Text(label, fontSize = 12.sp, color = ObsidianPalette.TextSecondary, maxLines = 1)
            Text(
                if (estimate) "≈ $price" else price,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                color = if (estimate) ObsidianPalette.TextSecondary else ObsidianPalette.TextPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun Legend(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
}
