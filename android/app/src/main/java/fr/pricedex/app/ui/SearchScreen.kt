package fr.pricedex.app.ui

import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiSealedProduct

@Composable
internal fun ObsidianSearchScreen(
    query: String,
    selectedGame: String?,
    catalogStats: FfiCatalogStats,
    cards: List<FfiCard>,
    sealedProducts: List<FfiSealedProduct>,
    onGameChange: (String?) -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit,
    onQuickAddCard: (FfiCard) -> Unit,
    onAddSealed: (FfiSealedProduct, String, UInt, Long?) -> Unit
) {
    var searchScope by remember { mutableIntStateOf(0) } // 0 = Tout (Cartes + Scellés), 1 = Cartes, 2 = Scellés
    var selectedSealedCategory by remember { mutableStateOf<String?>(null) }
    var pendingAddSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var sealedLang by remember { mutableStateOf("FR") }
    var sealedQty by remember { mutableIntStateOf(1) }
    var sealedPriceText by remember { mutableStateOf("") }

    val filteredSealed = remember(sealedProducts, query, selectedGame, selectedSealedCategory, searchScope) {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val activeCategory = if (searchScope == 2) selectedSealedCategory else null
        val base = sealedProducts.asSequence()
            .filter { p -> selectedGame == null || sealedGameCode(p.id) == selectedGame }
            .filter { p -> activeCategory == null || p.category == activeCategory }
            .filter { p ->
                if (terms.isEmpty()) true
                else {
                    val hay = "${p.nameFr} ${p.nameEn} ${sealedCategoryLabel(p.category)} ${p.eanBarcode.orEmpty()}".lowercase()
                    terms.all { hay.contains(it) }
                }
            }
        val ordered = if (activeCategory == null && terms.isEmpty()) {
            base.sortedWith(
                compareBy<FfiSealedProduct> { if (it.id.startsWith("pkmn-jp-sealed-")) 1 else 0 }
                    .thenBy { if (it.category == "case") 1 else 0 }
            )
        } else {
            base
        }
        ordered.toList()
    }

    val sealedFirstInUnified = remember(query) {
        val q = query.trim().lowercase()
        q.isNotEmpty() && listOf(
            "etb", "display", "demi-display", "coffret", "bundle", "tin", "pokébox", "pokebox",
            "booster", "case", "tripack", "duopack", "box", "upc", "spc", "scellé", "scelle",
            "trove", "deck", "blister", "valisette", "calendrier"
        ).any { q.contains(it) }
    }

    fun openAddSealedDialog(product: FfiSealedProduct) {
        pendingAddSealed = product
        sealedLang = product.language.ifBlank { "FR" }
        sealedQty = 1
        sealedPriceText = product.marketPriceEurCents?.let { String.format("%.2f", it / 100.0) } ?: ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text("Recherche", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = {
                Text(
                    when (searchScope) {
                        1 -> "Dracaufeu, 199/165, Luffy, Elsa…"
                        2 -> "ETB 151, Display Évolution Céleste, Coffret…"
                        else -> "Carte ou coffret : 151, Dracaufeu, ETB, Pikachu…"
                    },
                    color = ObsidianPalette.TextMuted
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Effacer", tint = ObsidianPalette.TextMuted)
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ObsidianPalette.Surface,
                unfocusedContainerColor = ObsidianPalette.Surface,
                focusedBorderColor = ObsidianPalette.ChampagneGold,
                unfocusedBorderColor = ObsidianPalette.Border,
                focusedTextColor = ObsidianPalette.TextPrimary,
                unfocusedTextColor = ObsidianPalette.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        // Switch 3 modes : Tout (Cartes + Scellés en même temps) / Cartes / Scellés
        HairlineCard(cornerRadius = 11.dp, modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    0 to "Tout",
                    1 to "Cartes (${catalogStats.totalCards})",
                    2 to "Scellés (${sealedProducts.size})"
                ).forEach { (scopeIdx, label) ->
                    val active = searchScope == scopeIdx
                    Surface(
                        onClick = { searchScope = scopeIdx },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                        border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                    ) {
                        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Filtres par jeu (actifs pour Tout, Cartes ET Scellés)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(
                listOf<Pair<String?, String>>(
                    null to "Tous",
                    "pokemon" to "Pokémon",
                    "pokemon_jp" to "Pokémon JP",
                    "one_piece" to "One Piece",
                    "lorcana" to "Lorcana"
                )
            ) { (code, label) ->
                val active = selectedGame == code
                Surface(
                    onClick = { onGameChange(code) },
                    shape = RoundedCornerShape(9.dp),
                    color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (searchScope == 2) {
            // Filtres par catégorie de scellé (Display, ETB, Bundle, Coffret, Pokébox, Booster, Case)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(
                    listOf<Pair<String?, String>>(
                        null to "Tout",
                        "booster_box" to "Displays",
                        "elite_trainer_box" to "ETB",
                        "booster_bundle" to "Bundles",
                        "collection_box" to "Coffrets",
                        "tin" to "Pokébox / Tins",
                        "blister" to "Boosters / Decks",
                        "case" to "Cases"
                    )
                ) { (catCode, label) ->
                    val active = selectedSealedCategory == catCode
                    Surface(
                        onClick = { selectedSealedCategory = catCode },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        when (searchScope) {
            // ===== MODE UNIFIÉ : CARTES + SCELLÉS SIMULTANÉMENT =====
            0 -> {
                if (cards.isEmpty() && filteredSealed.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucun résultat", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie un nom de carte (FR/EN/JP), un numéro (199/165) ou un coffret (ETB 151, Display…).",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    val sealedPreviewLimit = if (sealedFirstInUnified || cards.isEmpty()) 20 else if (query.isBlank()) 3 else 6
                    val sealedSlice = filteredSealed.take(sealedPreviewLimit)

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (sealedFirstInUnified && sealedSlice.isNotEmpty()) {
                            item(key = "hdr_sealed_top") {
                                UnifiedSectionHeader(
                                    title = "COFFRETS & SCELLÉS (${filteredSealed.size})",
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) "Voir tout →" else null,
                                    onAction = { searchScope = 2 }
                                )
                            }
                            items(sealedSlice, key = { "u_s_${it.id}" }) { product ->
                                SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                            }
                        }

                        if (!sealedFirstInUnified && sealedSlice.isNotEmpty()) {
                            item(key = "hdr_sealed_mid") {
                                UnifiedSectionHeader(
                                    title = "COFFRETS & SCELLÉS (${filteredSealed.size})",
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) "Voir tout →" else null,
                                    onAction = { searchScope = 2 }
                                )
                            }
                            items(sealedSlice, key = { "u_s2_${it.id}" }) { product ->
                                SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                            }
                        }

                        if (cards.isNotEmpty()) {
                            item(key = "hdr_cards") {
                                UnifiedSectionHeader(
                                    title = "CARTES (${cards.size}${if (cards.size >= 300) "+" else ""})",
                                    actionLabel = if (cards.size >= 20) "Cartes seules →" else null,
                                    onAction = { searchScope = 1 }
                                )
                            }
                            items(cards, key = { "u_c_${it.id}" }) { card ->
                                SearchCardRow(
                                    card = card,
                                    onOpen = { onOpenCard(card.id) },
                                    onQuickAdd = { onQuickAddCard(card) }
                                )
                            }
                        }
                    }
                }
            }

            // ===== MODE CARTES UNIQUEMENT =====
            1 -> {
                if (cards.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucune carte trouvée", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie un autre nom (FR/EN/JP), un numéro (ex. 199/165) ou change le filtre de jeu.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(cards, key = { it.id }) { card ->
                            SearchCardRow(
                                card = card,
                                onOpen = { onOpenCard(card.id) },
                                onQuickAdd = { onQuickAddCard(card) }
                            )
                        }
                    }
                }
            }

            // ===== MODE SCELLÉS UNIQUEMENT =====
            else -> {
                Text(
                    text = "${filteredSealed.size} produit(s) scellé(s)",
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                if (filteredSealed.isEmpty()) {
                    HairlineCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Aucun produit scellé trouvé", style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = "Essaie « ETB », « Display », « Demi-Display », « 30e Anniversaire », « 151 », « Bundle » ou réinitialise les filtres.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(filteredSealed, key = { it.id }) { product ->
                            SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                        }
                    }
                }
            }
        }
    }

    // Dialogue d'ajout d'un produit scellé (Langue FR/EN/JP, Quantité, Prix d'achat)
    pendingAddSealed?.let { prod ->
        AlertDialog(
            onDismissRequest = { pendingAddSealed = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(prod.nameFr, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Langue du scellé", fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { code ->
                            val active = sealedLang == code
                            Surface(
                                onClick = { sealedLang = code },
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

                    Text("Quantité", fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 6).forEach { q ->
                            val active = sealedQty == q
                            Surface(
                                onClick = { sealedQty = q },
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

                    OutlinedTextField(
                        value = sealedPriceText,
                        onValueChange = { sealedPriceText = it },
                        label = { Text("Prix d'achat unitaire (€)") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cents = sealedPriceText.trim().takeIf { it.isNotEmpty() }
                            ?.replace(',', '.')
                            ?.toDoubleOrNull()
                            ?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                        onAddSealed(prod, sealedLang, sealedQty.toUInt(), cents)
                        pendingAddSealed = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.ChampagneGold, contentColor = ObsidianPalette.Background)
                ) { Text("Ajouter", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingAddSealed = null }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }
}

@Composable
private fun UnifiedSectionHeader(
    title: String,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = ObsidianPalette.ChampagneGold,
            letterSpacing = 1.0.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!actionLabel.isNullOrBlank()) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.EmeraldBright,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onAction).padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun SearchCardRow(
    card: FfiCard,
    onOpen: () -> Unit,
    onQuickAdd: () -> Unit
) {
    HairlineCard(
        cornerRadius = 14.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = card.imageUrl,
                cardName = card.nameFr,
                cardNumber = card.number,
                thumbnail = true,
                compactPlaceholder = true,
                modifier = Modifier
                    .width(48.dp)
                    .height(67.dp)
                    .clip(RoundedCornerShape(7.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = card.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("#${card.number}")
                        if (card.setId.startsWith("pkmn-jp-")) append(" · JP")
                        append(" · ${card.rarity}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                card.marketPriceEurCents?.let {
                    Text(
                        text = formatCents(it),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = ObsidianPalette.EmeraldBright,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Surface(
                onClick = onQuickAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.ChampagneTint,
                border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Ajouter",
                    tint = ObsidianPalette.ChampagneGold,
                    modifier = Modifier.padding(9.dp).size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SearchSealedRow(
    product: FfiSealedProduct,
    onOpen: () -> Unit,
    onAdd: () -> Unit
) {
    HairlineCard(
        cornerRadius = 14.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = sealedImageUrl(product.id),
                cardName = product.nameFr,
                cardNumber = "BOX",
                thumbnail = true,
                compactPlaceholder = true,
                modifier = Modifier
                    .width(56.dp)
                    .height(64.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = product.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(sealedCategoryLabel(product.category))
                        if (product.id.startsWith("pkmn-jp-sealed-")) append(" · JP")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1
                )
                val priceCents = product.marketPriceEurCents
                if (priceCents != null) {
                    // Sans cote : valeur relevée à l'import du catalogue, signalée comme estimation.
                    Text(
                        text = if (product.marketPriceIsEstimate) "≈ ${formatCents(priceCents)} · estimé" else formatCents(priceCents),
                        color = if (product.marketPriceIsEstimate) ObsidianPalette.TextSecondary else ObsidianPalette.EmeraldBright,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = "Cote non dispo",
                        color = ObsidianPalette.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Surface(
                onClick = onAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.ChampagneTint,
                border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.6f))
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Ajouter scellé", tint = ObsidianPalette.ChampagneGold, modifier = Modifier.padding(9.dp).size(18.dp))
            }
        }
    }
}


private fun sealedGameCode(sealedId: String): String = when {
    sealedId.startsWith("pkmn-jp-sealed-") -> "pokemon_jp"
    sealedId.startsWith("op-sealed-") || sealedId.startsWith("sealed-op") -> "one_piece"
    sealedId.startsWith("lorcana-sealed-") || sealedId.startsWith("sealed-lorcana") -> "lorcana"
    else -> "pokemon"
}
