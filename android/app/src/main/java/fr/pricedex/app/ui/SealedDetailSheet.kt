package fr.pricedex.app.ui

import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiPortfolioEntry
import uniffi.pricedex_ffi.FfiPricePoint
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine

/**
 * Fiche détaillée d'un produit scellé (Display, ETB, Coffret, Bundle, Pokébox…)
 * calquée sur CardDetailSheet :
 *  - Grande image cliquable (zoom plein écran)
 *  - Onglet 1 : Marché & Cotes (cote marché, courbe historique, liens Cardmarket/eBay/Vinted, infos)
 *  - Onglet 2 : Ma Collection (exemplaires possédés, P&L, marquer comme vendu avec frais, supprimer)
 *  - Bouton d'ajout permanent en bas avec saisie du prix payé réel (€)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SealedDetailSheet(
    engine: PriceDexEngine,
    product: FfiSealedProduct,
    ownedEntries: List<FfiPortfolioEntry>,
    currency: String = "EUR",
    onCreateAlert: (String) -> Unit,
    onCollectionChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val imageUrl = remember(product.id) { buildSealedArtworkUrl(product.id) }
    val categoryLabel = remember(product.category) { buildSealedCategoryLabel(product.category) }
    var priceHistory by remember(product.id, product.language) { mutableStateOf<List<FfiPricePoint>>(emptyList()) }
    LaunchedEffect(product.id, product.language) {
        priceHistory = onEngine {
            runCatching { engine.getPriceHistory(product.id, product.language.ifBlank { "FR" }) }
                .getOrDefault(emptyList())
        }
    }
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) }
    var showFullscreenImage by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var selectedLang by remember(product.id) { mutableStateOf(product.language.ifBlank { "FR" }) }
    var selectedQty by remember(product.id) { mutableIntStateOf(1) }
    var purchaseEurText by remember(product.id) {
        mutableStateOf(
            product.marketPriceEurCents?.takeIf { it > 0L }?.let { String.format("%.2f", it / 100.0) } ?: ""
        )
    }
    var soldDialogEntry by remember { mutableStateOf<FfiPortfolioEntry?>(null) }
    var soldPriceText by remember { mutableStateOf("") }
    var soldFeesText by remember { mutableStateOf("0.00") }
    var pendingRemoveEntry by remember { mutableStateOf<FfiPortfolioEntry?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val marketCents = product.marketPriceEurCents
        ?: ownedEntries.firstOrNull()?.unitMarketValueCents?.takeIf { it > 0L }
        ?: 0L
    // Sans cote, le prix affiché est la valeur relevée à l'import du catalogue.
    val isEstimate = product.marketPriceIsEstimate
    val ownedTotal = ownedEntries.sumOf { it.quantity.toInt() }

    // Courbe seulement sur un vrai historique : pas de tendance inventée.
    val sparklinePoints = remember(priceHistory) {
        if (priceHistory.size >= 2) priceHistory.map { it.priceCents / 100f } else emptyList()
    }

    fun openExternalUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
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
                .fillMaxHeight(0.92f)
        ) {
            // 1. En-tête fixe : Nom + Catégorie / Langue + bouton Alerte
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = product.nameFr,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(categoryLabel)
                            if (product.language.isNotBlank()) append(" · ${product.language}")
                            if (product.id.startsWith("pkmn-jp-sealed-") && product.language != "JP") append(" · JP")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Surface(
                    onClick = { onCreateAlert(product.id) },
                    shape = RoundedCornerShape(10.dp),
                    color = ObsidianPalette.SurfaceElevated,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddAlert,
                        contentDescription = stringResource(R.string.price_alert),
                        tint = ObsidianPalette.ChampagneGold,
                        modifier = Modifier.padding(9.dp).size(18.dp)
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 2. Switch 2 onglets identique à CardDetailSheet
            HairlineCard(
                cornerRadius = 11.dp,
                backgroundColor = ObsidianPalette.SurfaceElevated,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(0 to "Marché & Cotes", 1 to "Ma Collection ($ownedTotal)").forEach { (idx, label) ->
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
                    // Grande image du produit scellé (tap pour agrandir plein écran)
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .widthIn(max = 288.dp)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(18.dp))
                                .background(ObsidianPalette.SurfaceElevated)
                                .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
                                .clickable { showFullscreenImage = true }
                        ) {
                            CardArtworkImage(
                                imageUrl = imageUrl,
                                cardName = product.nameFr,
                                cardNumber = "BOX",
                                thumbnail = false,
                                modifier = Modifier.fillMaxSize()
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.Background.copy(alpha = 0.8f),
                                border = BorderStroke(0.5.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.5f)),
                                modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sealed_caps),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                    color = ObsidianPalette.ChampagneGold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    // Cote Marché + Courbe
                    HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom
                            ) {
                                Column {
                                    Text(
                                        text = if (isEstimate) "VALEUR ESTIMÉE (SCELLÉ NEUF)" else "COTE MARCHÉ (SCELLÉ NEUF)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted,
                                        letterSpacing = 1.sp
                                    )
                                    Text(
                                        text = if (marketCents > 0L) formatSealedEuroCents(marketCents) else "Cote non dispo",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                                        color = when {
                                            marketCents <= 0L -> ObsidianPalette.TextSecondary
                                            isEstimate -> ObsidianPalette.TextPrimary
                                            else -> ObsidianPalette.EmeraldBright
                                        },
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (isEstimate && marketCents > 0L) {
                                        Text(
                                            text = stringResource(R.string.sealed_no_recent_price),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ObsidianPalette.TextMuted
                                        )
                                    }
                                }
                                StatusPill(
                                    text = categoryLabel.substringBefore(" ("),
                                    textColor = ObsidianPalette.ChampagneGold,
                                    backgroundColor = ObsidianPalette.ChampagneTint
                                )
                            }

                            if (sparklinePoints.size >= 2) {
                                PortfolioSparkline(
                                    points = sparklinePoints,
                                    modifier = Modifier.fillMaxWidth().height(64.dp),
                                    lineColor = ObsidianPalette.Emerald
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = formatIsoShortDate(priceHistory.first().recordedAtIso),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                    Text(
                                        text = stringResource(R.string.market_trend),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                    Text(
                                        text = formatIsoShortDate(priceHistory.last().recordedAtIso),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                }
                            }
                        }
                    }

                    // Liens directs marchés (Cardmarket, eBay Vendus, Vinted)
                    val encodedQuery = Uri.encode(product.nameFr)
                    val cmGameSegment = when {
                        product.id.startsWith("op-sealed-") || product.id.startsWith("sealed-op") -> "OnePiece"
                        product.id.startsWith("lorcana-sealed-") || product.id.startsWith("sealed-lorcana") -> "Lorcana"
                        else -> "Pokemon"
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SealedMarketLinkChip("Cardmarket", ObsidianPalette.EmeraldBright, Modifier.weight(1f)) {
                            openExternalUrl("https://www.cardmarket.com/fr/$cmGameSegment/Products/Search?searchString=$encodedQuery")
                        }
                        SealedMarketLinkChip("eBay Vendus", ObsidianPalette.ChampagneGold, Modifier.weight(1f)) {
                            openExternalUrl("https://www.ebay.fr/sch/i.html?_nkw=$encodedQuery&LH_Sold=1&LH_Complete=1")
                        }
                        SealedMarketLinkChip("Vinted", ObsidianPalette.Sky, Modifier.weight(1f)) {
                            openExternalUrl("https://www.vinted.fr/catalog?search_text=$encodedQuery")
                        }
                    }

                    // Détails produit scellé
                    HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.product_info_caps),
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.TextMuted,
                                letterSpacing = 1.sp
                            )
                            SealedInfoRow("Catégorie", categoryLabel)
                            SealedInfoRow("Langue catalogue", product.language.ifBlank { "FR" })
                            if (product.nameEn.isNotBlank() && product.nameEn != product.nameFr) {
                                SealedInfoRow("Nom EN", product.nameEn)
                            }
                            product.eanBarcode?.takeIf { it.isNotBlank() }?.let { ean ->
                                SealedInfoRow("Code-barres EAN", ean)
                            }
                        }
                    }
                } else {
                    // Onglet 2 : Ma Collection
                    if (ownedEntries.isEmpty()) {
                        HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.no_copy_saved),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ObsidianPalette.TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.add_sealed_help),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    } else {
                        ownedEntries.forEach { entry ->
                            HairlineCard(backgroundColor = ObsidianPalette.SurfaceElevated, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "×${entry.quantity} · Scellé Neuf · ${formatSealedEuroCents(entry.totalMarketValueCents)}",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                            color = ObsidianPalette.TextPrimary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        val pnl = entry.unrealizedPnlCents
                                        val purchaseEst = pnl?.let { entry.totalMarketValueCents - it }
                                        val subParts = buildList {
                                            purchaseEst?.takeIf { it >= 0L }?.let { add("Payé ${formatSealedEuroCents(it)}") }
                                            pnl?.let {
                                                val sign = if (it >= 0L) "+" else ""
                                                add("P&L $sign${formatSealedEuroCents(it)}")
                                            }
                                            if (entry.liquidityLabel.isNotBlank()) add(entry.liquidityLabel)
                                        }
                                        if (subParts.isNotEmpty()) {
                                            Text(
                                                text = subParts.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if ((pnl ?: 0L) >= 0L) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger
                                            )
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            onClick = {
                                                soldDialogEntry = entry
                                                soldPriceText = String.format("%.2f", entry.totalMarketValueCents / 100.0)
                                                soldFeesText = "0.00"
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.Rounded.Sell, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObsidianPalette.ChampagneGold)
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.sold_m), color = ObsidianPalette.ChampagneGold, fontSize = 12.sp)
                                        }
                                        IconButton(onClick = { pendingRemoveEntry = entry }) {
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

            // 4. Barre d'action collée en bas — identique à CardDetailSheet
            HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianPalette.Surface)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Button(
                    onClick = {
                        purchaseEurText = if (marketCents > 0L) String.format("%.2f", marketCents / 100.0) else ""
                        selectedQty = 1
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
                        text = if (ownedTotal > 0) "Ajouter un autre exemplaire" else "Ajouter à ma collection",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }
    }

    // Dialogue d'ajout d'un exemplaire scellé avec prix payé réel
    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.add_item, product.nameFr), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = purchaseEurText,
                        onValueChange = { purchaseEurText = it },
                        label = { Text(stringResource(R.string.unit_price_paid_eur)) },
                        placeholder = { Text(stringResource(R.string.price_paid_sealed_hint), fontSize = 12.sp) },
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
                                Text(stringResource(R.string.zero_gift), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.EmeraldBright)
                            }
                        }
                        if (marketCents > 0L) {
                            Surface(
                                onClick = { purchaseEurText = String.format("%.2f", marketCents / 100.0) },
                                shape = RoundedCornerShape(8.dp),
                                color = ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, ObsidianPalette.Border),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        "${if (isEstimate) "Estimation" else "Cote"} (${formatSealedEuroCents(marketCents)})",
                                        fontSize = 11.sp,
                                        color = ObsidianPalette.TextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Text(stringResource(R.string.sealed_language), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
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

                    Text(stringResource(R.string.quantity), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 6).forEach { q ->
                            val active = selectedQty == q
                            Surface(
                                onClick = { selectedQty = q },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text("×$q", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cents = purchaseEurText.trim().takeIf { it.isNotEmpty() }
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                        val request = FfiAddSealedRequest(
                            catalogId = product.id,
                            language = selectedLang,
                            quantity = selectedQty.toUInt(),
                            purchasePriceCents = cents,
                            purchaseCurrency = currency,
                            notes = null
                        )
                        showAddDialog = false
                        scope.launch {
                            runCatching { onEngine { engine.addSealedToCollection(request) } }
                                .onSuccess {
                                    activeTab = 1
                                    feedback = "✓ Ajouté (×${request.quantity} · ${request.language})"
                                    onCollectionChanged()
                                }
                                .onFailure { feedback = "Ajout impossible : ${it.message ?: it.javaClass.simpleName}" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.ChampagneGold,
                        contentColor = ObsidianPalette.Background
                    )
                ) { Text(stringResource(R.string.add), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    // Confirmation de suppression d'un exemplaire dans l'onglet Ma Collection
    pendingRemoveEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingRemoveEntry = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.remove_copy_q)) },
            text = { Text(stringResource(R.string.remove_sealed_q, entry.quantity.toString(), product.nameFr)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoveEntry = null
                        scope.launch {
                            runCatching { onEngine { engine.removeCollectionEntry(entry.entryId) } }
                                .onSuccess {
                                    feedback = "Exemplaire retiré de la collection"
                                    onCollectionChanged()
                                }
                                .onFailure { feedback = "Suppression impossible : ${it.message ?: it.javaClass.simpleName}" }
                        }
                    }
                ) { Text(stringResource(R.string.delete), color = ObsidianPalette.Danger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveEntry = null }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    // Dialogue « Marquer comme vendu » avec frais réels
    soldDialogEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { soldDialogEntry = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.mark_sold_m)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.sold_dialog_help))
                    OutlinedTextField(
                        value = soldPriceText,
                        onValueChange = { soldPriceText = it },
                        label = { Text(stringResource(R.string.sold_price_eur)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = soldFeesText,
                        onValueChange = { soldFeesText = it },
                        label = { Text(stringResource(R.string.fees_short_eur)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val soldCents = soldPriceText.replace(',', '.').toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                            ?: entry.totalMarketValueCents
                        val feesCents = soldFeesText.replace(',', '.').toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                            ?: 0L
                        soldDialogEntry = null
                        scope.launch {
                            runCatching { onEngine { engine.markEntrySoldWithFees(entry.entryId, soldCents, feesCents, "EUR") } }
                                .onSuccess {
                                    val sign = if (it.realizedProfitCents >= 0) "+" else ""
                                    feedback = "✓ Vendu ! Profit net : $sign${formatSealedEuroCents(it.realizedProfitCents)}"
                                    onCollectionChanged()
                                }
                                .onFailure { feedback = "Vente non enregistrée : ${it.message ?: it.javaClass.simpleName}" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.Emerald,
                        contentColor = ObsidianPalette.OnEmerald
                    )
                ) { Text(stringResource(R.string.confirm_sale), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { soldDialogEntry = null }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    // Zoom plein écran au tap sur l'image du scellé
    if (showFullscreenImage) {
        Dialog(
            onDismissRequest = { showFullscreenImage = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ObsidianPalette.Background.copy(alpha = 0.93f))
                    .clickable { showFullscreenImage = false }
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(ObsidianPalette.SurfaceElevated)
                        .border(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                ) {
                    CardArtworkImage(
                        imageUrl = imageUrl,
                        cardName = product.nameFr,
                        cardNumber = "BOX",
                        thumbnail = false,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                IconButton(
                    onClick = { showFullscreenImage = false },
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
private fun SealedMarketLinkChip(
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
private fun SealedInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = ObsidianPalette.TextPrimary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun buildSealedArtworkUrl(sealedId: String): String? {
    val tail = sealedId.substringAfterLast('-', "")
    return if (tail.length >= 4 && tail.all { it.isDigit() }) {
        "https://tcgplayer-cdn.tcgplayer.com/product/${tail}_in_400x400.jpg"
    } else null
}

private fun buildSealedCategoryLabel(code: String): String = when (code) {
    "booster_box" -> "Display Boosters"
    "elite_trainer_box" -> "Coffret Dresseur d'Élite (ETB)"
    "booster_bundle" -> "Bundle 6 Boosters"
    "collection_box" -> "Coffret Collection"
    "tin" -> "Pokébox / Tin"
    "blister" -> "Booster / Blister / Deck"
    "case" -> "Case Scellée"
    else -> "Produit Scellé"
}

private fun formatSealedEuroCents(cents: Long): String = String.format("%.2f €", cents / 100.0)

private fun formatIsoShortDate(iso: String): String {
    val datePart = iso.substringBefore('T')
    val parts = datePart.split('-')
    return if (parts.size == 3) "${parts[2]}/${parts[1]}" else datePart.take(10)
}
