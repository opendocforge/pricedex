package fr.pricedex.app.ui

import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddAlert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiOwnedCopy
import uniffi.pricedex_ffi.PriceDexEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardDetailSheet(
    engine: PriceDexEngine,
    cardId: String,
    onCreateAlert: (String) -> Unit = {},
    onCollectionChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var detail by remember(cardId) { mutableStateOf<FfiCardDetail?>(null) }
    var loadFailed by remember(cardId) { mutableStateOf(false) }
    var binders by remember(cardId) { mutableStateOf<List<FfiBinder>>(emptyList()) }
    val scope = rememberCoroutineScope()
    var activeTab by remember(cardId) { mutableIntStateOf(0) } // 0 = Marché, 1 = Ma Collection
    var showAddDialog by remember { mutableStateOf(false) }
    var showFullscreenCard by remember { mutableStateOf(false) }

    var selectedBinderId by remember(cardId) { mutableStateOf<String?>(null) }
    var selectedLang by remember(cardId) { mutableStateOf("FR") }
    var selectedFinish by remember(cardId) { mutableStateOf("normal") }
    var selectedCondition by remember(cardId) { mutableStateOf("NM") }
    var selectedGrade by remember(cardId) { mutableStateOf("Brute") }
    var purchaseEurText by remember(cardId) { mutableStateOf("") }
    var soldDialogCopy by remember { mutableStateOf<FfiOwnedCopy?>(null) }
    var soldPriceText by remember { mutableStateOf("") }
    var soldFeesText by remember { mutableStateOf("0.00") }
    var feedback by remember { mutableStateOf<String?>(null) }

    // La fiche est lue hors du thread principal ; la feuille s'ouvre une fois les données prêtes.
    LaunchedEffect(cardId) {
        val loaded = onEngine { runCatching { engine.getCardDetail(cardId) }.getOrNull() }
        binders = onEngine { runCatching { engine.listBinders() }.getOrDefault(emptyList()) }
        if (loaded == null) {
            loadFailed = true
        } else {
            selectedLang = if (loaded.card.setId.startsWith("pkmn-jp-")) "JP" else "FR"
            selectedFinish = loaded.defaultFinish
            purchaseEurText = loaded.card.marketPriceEurCents?.let { String.format("%.2f", it / 100.0) } ?: ""
            detail = loaded
        }
    }

    /** Applies a collection change off the main thread, then reloads the card. */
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

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = detail
    if (current == null) {
        if (loadFailed) LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val ownedTotal = current.ownedCopies.sumOf { it.quantity.toInt() }
    val nmPrice = current.card.marketPriceEurCents ?: 0L

    fun openExternalUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianPalette.Surface,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ObsidianPalette.Border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.94f)
        ) {
            // 1. En-tête compact + Alerte & Wishlist
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = current.card.nameFr,
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildList {
                        add("#${current.card.number}")
                        if (current.card.setId.startsWith("pkmn-jp-")) add("JP")
                        add(current.card.rarity)
                        current.card.illustrator?.let { add(it) }
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = { onCreateAlert(cardId) },
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, ObsidianPalette.Border)
                    ) {
                        Icon(Icons.Rounded.AddAlert, contentDescription = stringResource(R.string.alert), tint = ObsidianPalette.ChampagneGold, modifier = Modifier.padding(9.dp).size(18.dp))
                    }
                    Surface(
                        onClick = {
                            val lang = selectedLang
                            change(context.getString(R.string.err_wishlist_unchanged)) {
                                engine.toggleWishlist(cardId, lang, nmPrice.takeIf { it > 0 })
                                null
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (current.inWishlist) ObsidianPalette.DangerTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, if (current.inWishlist) ObsidianPalette.Danger.copy(alpha = 0.6f) else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = if (current.inWishlist) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = stringResource(R.string.wishlist),
                            tint = if (current.inWishlist) ObsidianPalette.Danger else ObsidianPalette.TextSecondary,
                            modifier = Modifier.padding(9.dp).size(18.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 2. Switch 2 onglets propres : Marché & Cotes / Ma Collection
            HairlineCard(
                cornerRadius = 11.dp,
                backgroundColor = ObsidianPalette.SurfaceElevated,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0 to stringResource(R.string.detail_tab_market), 1 to stringResource(R.string.detail_tab_collection, ownedTotal)).forEach { (idx, label) ->
                        val active = activeTab == idx
                        Surface(
                            onClick = { activeTab = idx },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) ObsidianPalette.Surface else Color.Transparent,
                            border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                        ) {
                            Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 3. Contenu scrollable selon l'onglet
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (!feedback.isNullOrBlank()) {
                    StatusPill(
                        text = feedback!!,
                        textColor = ObsidianPalette.EmeraldBright,
                        backgroundColor = ObsidianPalette.EmeraldTint
                    )
                }

                if (activeTab == 0) {
                    // Grande carte Holo 3D (tap pour agrandir plein écran)
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        HoloTiltCardImage(
                            imageUrl = current.card.imageUrl,
                            contentDescription = current.card.nameFr,
                            cardNumber = current.card.number,
                            onClick = { showFullscreenCard = true }
                        )
                    }

                    // Prix Cardmarket + Courbe
                    HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom
                            ) {
                                Column {
                                    Text(stringResource(R.string.market_price_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                                    Text(
                                        text = formatEuroCents(nmPrice),
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = ObsidianPalette.EmeraldBright,
                                        fontWeight = FontWeight.Bold
                                    )
                                    val provenance = priceProvenance(context, current.priceSource, current.priceRecordedAtIso)
                                    Text(
                                        text = provenance.text,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (provenance.stale) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    current.floorEurCents?.let {
                                        StatusPill(text = stringResource(R.string.price_low_pill, formatEuroCents(it)), textColor = ObsidianPalette.TextSecondary, backgroundColor = ObsidianPalette.Surface)
                                    }
                                    current.usdMarketCents?.let {
                                        StatusPill(text = String.format("US $%.2f", it / 100.0), textColor = ObsidianPalette.ChampagneGold, backgroundColor = ObsidianPalette.ChampagneTint)
                                    }
                                }
                            }
                            if (current.history.size >= 2) {
                                PortfolioSparkline(
                                    points = current.history.map { it.priceCents / 100f },
                                    modifier = Modifier.fillMaxWidth().height(64.dp),
                                    lineColor = ObsidianPalette.Emerald
                                )
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(current.history.first().dateLabel, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                                    Text(stringResource(R.string.cardmarket_history), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                                    Text(current.history.last().dateLabel, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                                }
                            }
                        }
                    }

                    // Liens directs marchés (routés selon le jeu Pokémon / One Piece / Lorcana)
                    val encodedQuery = Uri.encode("${current.card.nameFr} ${current.card.number.substringBefore("/")}")
                    val cmGameSegment = when (current.card.game) {
                        "one_piece" -> "OnePiece"
                        "lorcana" -> "Lorcana"
                        else -> "Pokemon"
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MarketLinkChip("Cardmarket", ObsidianPalette.EmeraldBright, Modifier.weight(1f)) {
                            openExternalUrl("https://www.cardmarket.com/fr/$cmGameSegment/Products/Search?searchString=$encodedQuery")
                        }
                        MarketLinkChip("eBay Vendus", ObsidianPalette.ChampagneGold, Modifier.weight(1f)) {
                            openExternalUrl("https://www.ebay.fr/sch/i.html?_nkw=$encodedQuery&LH_Sold=1&LH_Complete=1")
                        }
                        MarketLinkChip("Vinted", ObsidianPalette.Sky, Modifier.weight(1f)) {
                            openExternalUrl("https://www.vinted.fr/catalog?search_text=$encodedQuery")
                        }
                    }

                    // Barème par État
                    Text(stringResource(R.string.by_condition_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        current.conditionPrices.forEach { cp ->
                            HairlineCard(cornerRadius = 10.dp, backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.weight(1f)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp, horizontal = 3.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(cp.condition, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
                                    Text(formatCompactEuroCents(cp.priceCents), fontSize = 11.sp, color = ObsidianPalette.EmeraldBright, maxLines = 1)
                                }
                            }
                        }
                    }

                    // Variantes & Gradées
                    if (current.variantPrices.isNotEmpty()) {
                        Text(stringResource(R.string.by_variant_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(current.variantPrices) { vp ->
                                HairlineCard(cornerRadius = 10.dp, backgroundColor = ObsidianPalette.SurfaceElevated) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                        Text(vp.label, fontSize = 11.sp, color = ObsidianPalette.TextSecondary)
                                        Text(
                                            if (vp.isEstimate) "≈ ${formatEuroCents(vp.priceCents)}" else formatEuroCents(vp.priceCents),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (vp.isEstimate) ObsidianPalette.TextSecondary else ObsidianPalette.TextPrimary
                                        )
                                    }
                                }
                            }
                        }
                        if (current.variantPrices.any { it.isEstimate }) {
                            Text(stringResource(R.string.variant_estimate_legend), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                        }
                    }

                    if (current.gradedEstimates.isNotEmpty()) {
                        Text(stringResource(R.string.graded_estimates_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(current.gradedEstimates) { g ->
                                HairlineCard(cornerRadius = 10.dp, backgroundColor = ObsidianPalette.SurfaceElevated) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                        Text(g.label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = ObsidianPalette.ChampagneGold)
                                        Text(formatEuroCents(g.estimatedEurCents), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Onglet 2 : Ma Collection
                    if (current.ownedCopies.isEmpty()) {
                        HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(stringResource(R.string.no_copy_saved), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                                Text(
                                    stringResource(R.string.add_card_help),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    } else {
                        current.ownedCopies.forEach { copy ->
                            HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "×${copy.quantity} · ${copy.language} · ${copy.gradedLabel ?: copy.condition}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ObsidianPalette.TextPrimary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        val sub = buildList {
                                            add(copy.finish)
                                            copy.purchasePriceCents?.let { add(context.getString(R.string.purchase_price_label, formatEuroCents(it))) }
                                        }.joinToString(" · ")
                                        Text(sub, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            onClick = {
                                                soldDialogCopy = copy
                                                soldPriceText = String.format("%.2f", nmPrice / 100.0)
                                                soldFeesText = "0.00"
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.Rounded.Sell, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObsidianPalette.ChampagneGold)
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.sold_f), color = ObsidianPalette.ChampagneGold, fontSize = 12.sp)
                                        }
                                        IconButton(
                                            onClick = {
                                                change(context.getString(R.string.err_delete_failed)) {
                                                    engine.removeCollectionEntry(copy.entryId)
                                                    context.getString(R.string.copy_removed)
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = stringResource(R.string.remove),
                                                tint = ObsidianPalette.TextMuted,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Barre d'action collée en bas — TOUJOURS visible en 1 tap !
            HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianPalette.Surface)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Button(
                    onClick = {
                        purchaseEurText = if (nmPrice > 0) String.format("%.2f", nmPrice / 100.0) else ""
                        showAddDialog = true
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.ChampagneGold,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (ownedTotal > 0) R.string.add_another_copy else R.string.add_to_my_collection),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }
    }

    // Dialogue d'ajout rapide propre (Langue, État, Variante, Gradation, Classeur, Prix)
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.add_item, current.card.nameFr), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(stringResource(R.string.language_free), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { code ->
                            val active = selectedLang == code
                            Surface(
                                onClick = { selectedLang = code },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text(code, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    Text(stringResource(R.string.condition), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        current.conditionPrices.forEach { cp ->
                            val active = selectedCondition == cp.condition
                            Surface(
                                onClick = {
                                    selectedCondition = cp.condition
                                    purchaseEurText = String.format("%.2f", cp.priceCents / 100.0)
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text(cp.condition, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    Text(stringResource(R.string.variant), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(current.variantPrices) { vp ->
                            val active = selectedFinish == vp.finish
                            Surface(
                                onClick = { selectedFinish = vp.finish },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(vp.label, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                            }
                        }
                    }

                    Text(stringResource(R.string.grading_optional), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            val active = selectedGrade == "Brute"
                            Surface(
                                onClick = { selectedGrade = "Brute" },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Text(stringResource(R.string.raw), modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                            }
                        }
                        items(current.gradedEstimates) { g ->
                            val active = selectedGrade == g.label
                            Surface(
                                onClick = { selectedGrade = g.label },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(g.label, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                            }
                        }
                    }

                    if (binders.isNotEmpty()) {
                        Text(stringResource(R.string.binder_optional), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                val active = selectedBinderId == null
                                Surface(
                                    onClick = { selectedBinderId = null },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                                ) {
                                    Text(stringResource(R.string.none), modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                                }
                            }
                            items(binders) { b ->
                                val active = selectedBinderId == b.id
                                Surface(
                                    onClick = { selectedBinderId = b.id },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                                ) {
                                    Text(b.name, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = purchaseEurText,
                        onValueChange = { purchaseEurText = it },
                        label = { Text(stringResource(R.string.price_paid_eur)) },
                        placeholder = { Text(stringResource(R.string.price_paid_card_hint), fontSize = 12.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            onClick = { purchaseEurText = "0.00" },
                            shape = RoundedCornerShape(8.dp),
                            color = if (purchaseEurText == "0.00" || purchaseEurText == "0") ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (purchaseEurText == "0.00" || purchaseEurText == "0") ObsidianPalette.Emerald else ObsidianPalette.Border),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.zero_booster), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.EmeraldBright)
                            }
                        }
                        current.card.marketPriceEurCents?.takeIf { it > 0L }?.let { marketCents ->
                            Surface(
                                onClick = { purchaseEurText = String.format("%.2f", marketCents / 100.0) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, ObsidianPalette.Border),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(stringResource(R.string.market_price_value, String.format("%.2f €", marketCents / 100.0)), fontSize = 11.sp, color = ObsidianPalette.TextSecondary, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val matchedGrade = current.gradedEstimates.firstOrNull { it.label == selectedGrade }
                        val cents = purchaseEurText.trim().takeIf { it.isNotEmpty() }
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                        val request = FfiAddCardRequest(
                            catalogId = cardId,
                            binderId = selectedBinderId,
                            language = selectedLang,
                            finish = selectedFinish,
                            condition = selectedCondition,
                            gradedCompany = matchedGrade?.company,
                            gradedScore = matchedGrade?.grade,
                            gradedCert = null,
                            quantity = 1u,
                            purchasePriceCents = cents,
                            purchaseCurrency = "EUR",
                            notes = null
                        )
                        showAddDialog = false
                        activeTab = 1
                        change(context.getString(R.string.err_add_failed)) {
                            engine.addCardToCollection(request)
                            context.getString(R.string.card_added_detail, request.language, request.condition)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.ChampagneGold, contentColor = ObsidianPalette.Background)
                ) { Text(stringResource(R.string.add), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
            }
        )
    }

    // Dialogue « Marquer comme vendue » avec frais réels
    soldDialogCopy?.let { copy ->
        AlertDialog(
            onDismissRequest = { soldDialogCopy = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.mark_sold_f)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.sold_dialog_help))
                    OutlinedTextField(
                        value = soldPriceText,
                        onValueChange = { soldPriceText = it },
                        label = { Text(stringResource(R.string.sold_price_eur)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    OutlinedTextField(
                        value = soldFeesText,
                        onValueChange = { soldFeesText = it },
                        label = { Text(stringResource(R.string.fees_eur)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val soldCents = soldPriceText.replace(',', '.').toDoubleOrNull()?.let { (it * 100.0).toLong() } ?: nmPrice
                        val feesCents = soldFeesText.replace(',', '.').toDoubleOrNull()?.let { (it * 100.0).toLong() } ?: 0L
                        soldDialogCopy = null
                        change(context.getString(R.string.err_sale_not_saved)) {
                            val rec = engine.markEntrySoldWithFees(copy.entryId, soldCents, feesCents, "EUR")
                            context.getString(R.string.sold_net_profit, formatEuroCents(rec.realizedProfitCents))
                        }
                    }
                ) { Text(stringResource(R.string.confirm), color = ObsidianPalette.ChampagneGold) }
            },
            dismissButton = {
                TextButton(onClick = { soldDialogCopy = null }) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted) }
            }
        )
    }
    // Plein écran au tap sur la grande carte
    if (showFullscreenCard) {
        Dialog(
            onDismissRequest = { showFullscreenCard = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ObsidianPalette.Background.copy(alpha = 0.93f))
                    .clickable { showFullscreenCard = false }
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .aspectRatio(63f / 88f)
                        .clip(RoundedCornerShape(20.dp))
                        .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                ) {
                    CardArtworkImage(
                        imageUrl = current.card.imageUrl,
                        cardName = current.card.nameFr,
                        cardNumber = current.card.number,
                        thumbnail = false,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                IconButton(
                    onClick = { showFullscreenCard = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 12.dp, end = 4.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = ObsidianPalette.TextPrimary)
                }
            }
        }
    }
}

@Composable
private fun MarketLinkChip(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = ObsidianPalette.SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = accent, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun HoloTiltCardImage(
    imageUrl: String?,
    contentDescription: String,
    cardNumber: String = "",
    onClick: () -> Unit = {}
) {
    val context = LocalContext.current
    var tiltX by remember { mutableFloatStateOf(0f) }
    var tiltY by remember { mutableFloatStateOf(0f) }

    DisposableEffect(context) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                tiltX = (tiltX * 0.8f) + ((-event.values[0] / 6f).coerceIn(-1f, 1f) * 0.2f)
                tiltY = (tiltY * 0.8f) + (((event.values[1] - 4f) / 6f).coerceIn(-1f, 1f) * 0.2f)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm != null && accel != null) {
            sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sm?.unregisterListener(listener) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth(0.78f)
            .widthIn(max = 296.dp)
            .aspectRatio(63f / 88f)
            .clickable(onClick = onClick)
            .pointerInput(Unit) {
                detectDragGestures { _, drag ->
                    tiltX = (tiltX + drag.x / 180f).coerceIn(-1f, 1f)
                    tiltY = (tiltY + drag.y / 180f).coerceIn(-1f, 1f)
                }
            }
            .graphicsLayer {
                rotationY = tiltX * 14f
                rotationX = -tiltY * 10f
                cameraDistance = 14f * density
            }
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
            .background(ObsidianPalette.SurfaceElevated)
            .drawWithContent {
                drawContent()
                val shiftX = (0.5f + tiltX * 0.55f) * size.width
                val shiftY = (0.5f + tiltY * 0.55f) * size.height
                val holoBrush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, ObsidianPalette.ChampagneGold.copy(alpha = 0.22f), ObsidianPalette.Emerald.copy(alpha = 0.27f), ObsidianPalette.SkyTint, Color.Transparent),
                    start = Offset(shiftX - size.width * 0.5f, shiftY - size.height * 0.5f),
                    end = Offset(shiftX + size.width * 0.5f, shiftY + size.height * 0.5f)
                )
                drawRect(brush = holoBrush, blendMode = BlendMode.Screen)
            },
        contentAlignment = Alignment.Center
    ) {
        CardArtworkImage(
            imageUrl = imageUrl,
            cardName = contentDescription,
            cardNumber = cardNumber.ifBlank { "" },
            thumbnail = false,
            modifier = Modifier.fillMaxSize()
        )
    }
}

private fun formatEuroCents(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = kotlin.math.abs(cents)
    return "$sign${String.format("%.2f €", abs / 100.0)}"
}

internal data class PriceProvenance(val text: String, val stale: Boolean)

/** « Cardmarket · tendance · relevé le 12/12/2026 » ; signale un prix de plus de 7 jours. */
internal fun priceProvenance(context: android.content.Context, source: String?, recordedAtIso: String?): PriceProvenance {
    val sourceLabel = when (source) {
        "cardmarket_trend" -> context.getString(R.string.source_cardmarket_trend)
        "cardmarket_floor_nm" -> context.getString(R.string.source_cardmarket_floor)
        "ebay_sold_avg" -> context.getString(R.string.source_ebay_sold)
        "tcgplayer_market" -> "TCGplayer · market"
        "mercari_jp" -> "Mercari JP"
        null -> return PriceProvenance(context.getString(R.string.no_price_recorded), stale = false)
        else -> source
    }
    val recordedAt = recordedAtIso?.let { runCatching { java.time.OffsetDateTime.parse(it) }.getOrNull() }
        ?: return PriceProvenance(sourceLabel, stale = false)
    val ageDays = java.time.Duration.between(recordedAt.toInstant(), java.time.Instant.now()).toDays()
    val date = recordedAt.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    return if (ageDays > 7) {
        PriceProvenance(context.getString(R.string.price_recorded_on_stale, sourceLabel, date, ageDays), stale = true)
    } else {
        PriceProvenance(context.getString(R.string.price_recorded_on, sourceLabel, date), stale = false)
    }
}
