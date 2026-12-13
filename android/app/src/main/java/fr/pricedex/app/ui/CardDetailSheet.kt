package fr.pricedex.app.ui

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddAlert
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OpenInNew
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.PortfolioSparkline
import fr.pricedex.app.ui.theme.StatusPill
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
    var detail by remember(cardId) { mutableStateOf(runCatching { engine.getCardDetail(cardId) }.getOrNull()) }
    val binders = remember(cardId) { runCatching { engine.listBinders() }.getOrDefault(emptyList()) }
    var selectedBinderId by remember(cardId) { mutableStateOf<String?>(null) }
    var selectedLang by remember(cardId) { mutableStateOf("FR") }
    var selectedFinish by remember(cardId) { mutableStateOf("normal") }
    var selectedCondition by remember(cardId) { mutableStateOf("NM") }
    var selectedGrade by remember(cardId) { mutableStateOf("Brute") }
    var purchaseEurText by remember(cardId) {
        val base = detail?.card?.marketPriceEurCents
        mutableStateOf(base?.let { String.format("%.2f", it / 100.0) } ?: "")
    }
    var soldDialogCopy by remember { mutableStateOf<FfiOwnedCopy?>(null) }
    var soldPriceText by remember { mutableStateOf("") }
    var soldFeesText by remember { mutableStateOf("0.00") }
    var feedback by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = detail
    if (current == null) {
        onDismiss()
        return
    }

    val selectedCondPrice = current.conditionPrices
        .firstOrNull { it.condition == selectedCondition }
        ?.priceCents ?: current.card.marketPriceEurCents ?: 0L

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // En-tête carte + boutons Alerte & Wishlist
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = current.card.nameFr,
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                    val meta = buildList {
                        add("#${current.card.number}")
                        add(current.card.rarity)
                        current.card.illustrator?.let { add("Illus. $it") }
                        current.card.pokedexNumber?.let { add("Pokédex #$it") }
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = { onCreateAlert(cardId) },
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.5f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AddAlert,
                            contentDescription = "Créer une alerte",
                            tint = ObsidianPalette.ChampagneGold,
                            modifier = Modifier.padding(10.dp).size(19.dp)
                        )
                    }
                    Surface(
                        onClick = {
                            engine.toggleWishlist(cardId, selectedLang, selectedCondPrice.takeIf { it > 0 })
                            detail = runCatching { engine.getCardDetail(cardId) }.getOrNull()
                            onCollectionChanged()
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (current.inWishlist) ObsidianPalette.DangerTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (current.inWishlist) ObsidianPalette.Danger.copy(alpha = 0.6f) else ObsidianPalette.Border
                        )
                    ) {
                        Icon(
                            imageVector = if (current.inWishlist) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Wishlist",
                            tint = if (current.inWishlist) ObsidianPalette.Danger else ObsidianPalette.TextSecondary,
                            modifier = Modifier.padding(10.dp).size(19.dp)
                        )
                    }
                }
            }

            // Carte HD avec effet holo réactif à l'inclinaison (accéléromètre + glisser)
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                HoloTiltCardImage(
                    imageUrl = current.card.imageUrl,
                    contentDescription = current.card.nameFr
                )
            }

            // Liens directs marchés (Cardmarket · eBay ventes réussies · Vinted)
            val encodedQuery = Uri.encode("${current.card.nameFr} ${current.card.number.substringBefore("/")}")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MarketLinkChip(
                    label = "Cardmarket",
                    accent = ObsidianPalette.EmeraldBright,
                    modifier = Modifier.weight(1f),
                    onClick = { openExternalUrl("https://www.cardmarket.com/fr/Pokemon/Products/Search?searchString=$encodedQuery") }
                )
                MarketLinkChip(
                    label = "eBay Vendus",
                    accent = ObsidianPalette.ChampagneGold,
                    modifier = Modifier.weight(1f),
                    onClick = { openExternalUrl("https://www.ebay.fr/sch/i.html?_nkw=$encodedQuery&LH_Sold=1&LH_Complete=1") }
                )
                MarketLinkChip(
                    label = "Vinted",
                    accent = Color(0xFF38BDF8),
                    modifier = Modifier.weight(1f),
                    onClick = { openExternalUrl("https://www.vinted.fr/catalog?search_text=$encodedQuery") }
                )
            }

            // Bloc Cotes Multi-marchés + Courbe historique réelle
            HairlineCard(
                backgroundColor = ObsidianPalette.SurfaceElevated,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column {
                            Text(
                                text = "COTE ESTIMÉE ($selectedCondition)",
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.TextMuted,
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = formatEuroCents(selectedCondPrice),
                                style = MaterialTheme.typography.headlineMedium,
                                color = ObsidianPalette.EmeraldBright,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            current.floorEurCents?.let {
                                StatusPill(
                                    text = "Bas ${formatEuroCents(it)}",
                                    textColor = ObsidianPalette.TextSecondary,
                                    backgroundColor = ObsidianPalette.Surface
                                )
                            }
                            current.usdMarketCents?.let {
                                StatusPill(
                                    text = String.format("US $%.2f", it / 100.0),
                                    textColor = ObsidianPalette.ChampagneGold,
                                    backgroundColor = ObsidianPalette.ChampagneTint
                                )
                            }
                        }
                    }

                    if (current.history.size >= 2) {
                        PortfolioSparkline(
                            points = current.history.map { it.priceCents / 100f },
                            modifier = Modifier.fillMaxWidth().height(72.dp),
                            lineColor = ObsidianPalette.Emerald
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(current.history.first().dateLabel, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                            Text("Historique Cardmarket réel", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                            Text(current.history.last().dateLabel, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        }
                    }
                }
            }

            // Cotes par variante (Reverse, Poké Ball, Master Ball, 1ère Édition)
            if (current.variantPrices.isNotEmpty()) {
                Text("COTES PAR VARIANTE", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(current.variantPrices) { vp ->
                        val active = selectedFinish == vp.finish
                        Surface(
                            onClick = {
                                selectedFinish = vp.finish
                                purchaseEurText = String.format("%.2f", vp.priceCents / 100.0)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(vp.label, fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary, fontWeight = FontWeight.Medium)
                                Text(formatEuroCents(vp.priceCents), fontSize = 12.sp, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Estimations cartes gradées (PSA / PCA / BGS / CGC)
            if (current.gradedEstimates.isNotEmpty()) {
                Text("ESTIMATIONS GRADÉES (PSA · PCA · BGS · CGC)", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(current.gradedEstimates) { g ->
                        val active = selectedGrade == g.label
                        Surface(
                            onClick = {
                                selectedGrade = if (active) "Brute" else g.label
                                if (!active) purchaseEurText = String.format("%.2f", g.estimatedEurCents / 100.0)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(g.label, fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.ChampagneGold, fontWeight = FontWeight.Bold)
                                Text(formatEuroCents(g.estimatedEurCents), fontSize = 12.sp, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Sélecteur d'État (barème Cardmarket)
            Text("ÉTAT (BARÈME CARDMARKET)", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                current.conditionPrices.forEach { cp ->
                    val active = selectedCondition == cp.condition
                    Surface(
                        onClick = {
                            selectedCondition = cp.condition
                            purchaseEurText = String.format("%.2f", cp.priceCents / 100.0)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(cp.condition, style = MaterialTheme.typography.labelMedium, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextPrimary, fontWeight = FontWeight.Bold)
                            Text("${cp.multiplierPercent}%", fontSize = 10.sp, color = ObsidianPalette.TextMuted)
                        }
                    }
                }
            }

            // Sélecteur Langue (FR / EN / JP gratuit !)
            Text("LANGUE (100 % GRATUIT, JAPONAIS INCLUS)", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("FR" to "🇫🇷 FR", "EN" to "🇬🇧 EN", "JP" to "🇯🇵 JP").forEach { (code, label) ->
                    val active = selectedLang == code
                    Surface(
                        onClick = { selectedLang = code },
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary
                        )
                    }
                }
            }

            // Sélecteur de classeur de destination
            if (binders.isNotEmpty()) {
                Text("RANGER DANS UN CLASSEUR", style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, letterSpacing = 1.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        val active = selectedBinderId == null
                        Surface(
                            onClick = { selectedBinderId = null },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                        ) {
                            Text("Aucun", modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                        }
                    }
                    items(binders) { b ->
                        val active = selectedBinderId == b.id
                        Surface(
                            onClick = { selectedBinderId = b.id },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                        ) {
                            Text(b.name, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 11.sp, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                        }
                    }
                }
            }

            // Prix d'achat + Bouton Ajouter
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = purchaseEurText,
                    onValueChange = { purchaseEurText = it },
                    label = { Text("Prix achat (€)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianPalette.ChampagneGold,
                        unfocusedBorderColor = ObsidianPalette.Border,
                        focusedTextColor = ObsidianPalette.TextPrimary,
                        unfocusedTextColor = ObsidianPalette.TextPrimary
                    )
                )
                Button(
                    onClick = {
                        val matchedGrade = current.gradedEstimates.firstOrNull { it.label == selectedGrade }
                        val cents = purchaseEurText.replace(',', '.').toDoubleOrNull()
                            ?.let { (it * 100.0).toLong() }
                        engine.addCardToCollection(
                            FfiAddCardRequest(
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
                        )
                        detail = runCatching { engine.getCardDetail(cardId) }.getOrNull()
                        feedback = "Ajoutée à ta collection ($selectedLang · $selectedCondition)"
                        onCollectionChanged()
                    },
                    modifier = Modifier.height(54.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.ChampagneGold,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ajouter", fontWeight = FontWeight.SemiBold)
                }
            }

            if (!feedback.isNullOrBlank()) {
                Text(feedback ?: "", style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.EmeraldBright)
            }

            // Exemplaires possédés + Marquer comme vendue (avec frais réels)
            if (current.ownedCopies.isNotEmpty()) {
                Text(
                    text = "MES EXEMPLAIRES (${current.ownedCopies.sumOf { it.quantity.toInt() }})",
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    letterSpacing = 1.sp
                )
                current.ownedCopies.forEach { copy ->
                    HairlineCard(
                        backgroundColor = ObsidianPalette.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "×${copy.quantity} · ${copy.language} · ${copy.gradedLabel ?: copy.condition} · ${copy.finish}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ObsidianPalette.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                copy.purchasePriceCents?.let {
                                    Text(
                                        text = "Achetée ${formatEuroCents(it)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    soldDialogCopy = copy
                                    soldPriceText = String.format("%.2f", selectedCondPrice / 100.0)
                                    soldFeesText = "0.00"
                                }
                            ) {
                                Icon(Icons.Rounded.Sell, contentDescription = null, modifier = Modifier.size(16.dp), tint = ObsidianPalette.ChampagneGold)
                                Spacer(Modifier.width(4.dp))
                                Text("Vendue", color = ObsidianPalette.ChampagneGold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogue « Marquer comme vendue » avec frais de port & commissions -> profit net réel
    soldDialogCopy?.let { copy ->
        AlertDialog(
            onDismissRequest = { soldDialogCopy = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text("Marquer comme vendue") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Indique le prix vendu et les frais éventuels (port, commission Cardmarket/eBay/Vinted) pour calculer ton profit net réel.")
                    OutlinedTextField(
                        value = soldPriceText,
                        onValueChange = { soldPriceText = it },
                        label = { Text("Prix vendu (€)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    OutlinedTextField(
                        value = soldFeesText,
                        onValueChange = { soldFeesText = it },
                        label = { Text("Frais port & commissions (€)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val soldCents = soldPriceText.replace(',', '.').toDoubleOrNull()
                            ?.let { (it * 100.0).toLong() } ?: selectedCondPrice
                        val feesCents = soldFeesText.replace(',', '.').toDoubleOrNull()
                            ?.let { (it * 100.0).toLong() } ?: 0L
                        val rec = engine.markEntrySoldWithFees(copy.entryId, soldCents, feesCents, "EUR")
                        soldDialogCopy = null
                        detail = runCatching { engine.getCardDetail(cardId) }.getOrNull()
                        feedback = "Vendue · Profit net : ${formatEuroCents(rec.realizedProfitCents)} (frais ${formatEuroCents(rec.feesCents)})"
                        onCollectionChanged()
                    }
                ) {
                    Text("Valider la vente", color = ObsidianPalette.ChampagneGold)
                }
            },
            dismissButton = {
                TextButton(onClick = { soldDialogCopy = null }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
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
            Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = accent, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun HoloTiltCardImage(imageUrl: String?, contentDescription: String) {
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
            .width(196.dp)
            .aspectRatio(63f / 88f)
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
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianPalette.SurfaceElevated)
            .drawWithContent {
                drawContent()
                val shiftX = (0.5f + tiltX * 0.55f) * size.width
                val shiftY = (0.5f + tiltY * 0.55f) * size.height
                val holoBrush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color(0x38EAB308),
                        Color(0x4510B981),
                        Color(0x3038BDF8),
                        Color.Transparent
                    ),
                    start = Offset(shiftX - size.width * 0.5f, shiftY - size.height * 0.5f),
                    end = Offset(shiftX + size.width * 0.5f, shiftY + size.height * 0.5f)
                )
                drawRect(brush = holoBrush, blendMode = BlendMode.Screen)
            }
    ) {
        AsyncImage(
            model = imageUrl,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

private fun formatEuroCents(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = kotlin.math.abs(cents)
    return "$sign${String.format("%.2f €", abs / 100.0)}"
}
