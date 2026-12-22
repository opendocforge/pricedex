package fr.pepite.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCatalogStats
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.FfiCardSet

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
    onAddSealed: (FfiSealedProduct, String, UInt, Long?) -> Unit,
    sets: List<FfiCardSet> = emptyList(),
    /** Intégré à Collection : le champ de recherche et le titre sont ceux de Collection. */
    embedded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var sealedBySeries by remember { mutableStateOf(false) } // Scellés : par type (catégories) ou par série
    var expandedSealedFamilies by remember { mutableStateOf(emptySet<String>()) }
    var searchScope by remember { mutableIntStateOf(0) } // 0 = Tout (Cartes + Scellés), 1 = Cartes, 2 = Scellés
    var selectedSealedCategory by remember { mutableStateOf<String?>(null) }
    var pendingAddSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var sealedLang by remember { mutableStateOf("FR") }
    var sealedQty by remember { mutableIntStateOf(1) }
    var sealedPriceText by remember { mutableStateOf("") }

    // Table produit scellé -> extension, calculée une fois dès l'ouverture de Recherche (en tâche
    // de fond) : la vue « Par série » est prête quand on la choisit, et la frappe reste fluide.
    val sealedSetOf by produceState<Map<String, String>?>(initialValue = null, sealedProducts, sets) {
        value = withContext(Dispatchers.Default) { matchSealedSets(sealedProducts, sets) }
    }

    val filteredSealed = remember(sealedProducts, query, selectedGame, selectedSealedCategory, searchScope, sealedBySeries) {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val activeCategory = if (searchScope == 2 && !sealedBySeries) selectedSealedCategory else null
        val base = sealedProducts.asSequence()
            .filter { p -> selectedGame == null || sealedGameCode(p.id) == selectedGame }
            .filter { p -> activeCategory == null || p.category == activeCategory }
            .filter { p ->
                if (terms.isEmpty()) true
                else {
                    val hay = "${p.name} ${p.nameEn} ${sealedCategoryLabel(context, p.category)} ${p.eanBarcode.orEmpty()}".lowercase()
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
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .then(if (embedded) Modifier else Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    ) {
        if (!embedded) {
        Text(stringResource(R.string.tab_search), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = {
                Text(
                    when (searchScope) {
                        1 -> stringResource(R.string.search_hint_cards)
                        2 -> stringResource(R.string.search_hint_sealed)
                        else -> stringResource(R.string.search_hint_all)
                    },
                    color = ObsidianPalette.TextMuted
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.clear), tint = ObsidianPalette.TextMuted)
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ObsidianPalette.Surface,
                unfocusedContainerColor = ObsidianPalette.Surface,
                focusedBorderColor = ObsidianPalette.Accent,
                unfocusedBorderColor = ObsidianPalette.Border,
                focusedTextColor = ObsidianPalette.TextPrimary,
                unfocusedTextColor = ObsidianPalette.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))
        }

        // Switch 3 modes : Tout (Cartes + Scellés en même temps) / Cartes / Scellés
        HairlineCard(cornerRadius = 11.dp, modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    0 to stringResource(R.string.search_scope_all),
                    1 to stringResource(R.string.search_scope_cards, catalogStats.totalCards.toInt()),
                    2 to stringResource(R.string.search_scope_sealed, sealedProducts.size)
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
                    null to context.getString(R.string.filter_all_games),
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
                    color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (searchScope == 2) {
            // Scellés rangés par type de produit ou par série (extension reconnue dans le nom)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                listOf(false to stringResource(R.string.sealed_by_type), true to stringResource(R.string.sealed_by_series)).forEach { (bySeries, label) ->
                    val active = sealedBySeries == bySeries
                    Surface(
                        onClick = { sealedBySeries = bySeries },
                        shape = RoundedCornerShape(50),
                        color = if (active) ObsidianPalette.Accent else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
            // Filtres par catégorie de scellé (Display, ETB, Bundle, Coffret, Pokébox, Booster, Case)
            if (!sealedBySeries) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(
                    listOf<Pair<String?, String>>(
                        null to context.getString(R.string.search_scope_all),
                        "booster_box" to context.getString(R.string.sealed_filter_displays),
                        "elite_trainer_box" to "ETB",
                        "booster_bundle" to context.getString(R.string.sealed_filter_bundles),
                        "collection_box" to context.getString(R.string.sealed_filter_boxes),
                        "tin" to context.getString(R.string.sealed_filter_tins),
                        "blister" to context.getString(R.string.sealed_filter_blisters),
                        "case" to context.getString(R.string.sealed_filter_cases)
                    )
                ) { (catCode, label) ->
                    val active = selectedSealedCategory == catCode
                    Surface(
                        onClick = { selectedSealedCategory = catCode },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary,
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
                            Text(stringResource(R.string.no_results), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = stringResource(R.string.search_empty_help),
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
                                    title = stringResource(R.string.search_sealed_header, filteredSealed.size),
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) stringResource(R.string.see_all_arrow) else null,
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
                                    title = stringResource(R.string.search_sealed_header, filteredSealed.size),
                                    actionLabel = if (filteredSealed.size > sealedSlice.size) stringResource(R.string.see_all_arrow) else null,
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
                                    title = stringResource(R.string.search_cards_header, "${cards.size}${if (cards.size >= 300) "+" else ""}"),
                                    actionLabel = if (cards.size >= 20) stringResource(R.string.cards_only_arrow) else null,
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
                            Text(stringResource(R.string.no_card_found), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = stringResource(R.string.search_no_card_help),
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
                    text = pluralStringResource(R.plurals.sealed_products_count, filteredSealed.size, filteredSealed.size),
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
                            Text(stringResource(R.string.no_sealed_found), style = MaterialTheme.typography.titleMedium, color = ObsidianPalette.TextPrimary)
                            Text(
                                text = stringResource(R.string.search_no_sealed_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                } else if (sealedBySeries) {
                    val otherLabel = stringResource(R.string.sealed_other_products)
                    // null tant que la table produit -> extension n'est pas prête : indicateur plutôt qu'écran vide.
                    val groups = remember(filteredSealed, sealedSetOf, sets, otherLabel) {
                        sealedSetOf?.let { groupSealedBySet(filteredSealed, it, sets, otherLabel) }
                    }
                    // Par famille (XY, McDonald's…) puis par extension : les familles sont repliées,
                    // un tap les ouvre ; pendant une recherche, tout est ouvert.
                    val japanLabel = stringResource(R.string.family_section_japan)
                    val familyOfSet = remember(sets, otherLabel, japanLabel) {
                        sets.associate { set ->
                            val family = seriesFamily(set.series, set.id, otherLabel)
                            set.id to if (family.section == FamilySection.JAPAN) "${family.name} · $japanLabel" else family.name
                        }
                    }
                    val byFamily = remember(groups, familyOfSet) { groups.orEmpty().groupBy { familyOfSet[it.key] ?: otherLabel } }
                    if (groups == null) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 48.dp), contentAlignment = Alignment.TopCenter) {
                            CircularProgressIndicator(color = ObsidianPalette.Accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                        }
                    } else LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        byFamily.forEach { (familyName, familyGroups) ->
                            val expanded = query.isNotBlank() || familyName in expandedSealedFamilies
                            val productCount = familyGroups.sumOf { it.products.size }
                            item(key = "sf_$familyName") {
                                HairlineCard(
                                    cornerRadius = 14.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedSealedFamilies = if (familyName in expandedSealedFamilies) expandedSealedFamilies - familyName else expandedSealedFamilies + familyName
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = familyName,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = ObsidianPalette.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = pluralStringResource(R.plurals.sealed_family_count, productCount, productCount, familyGroups.size),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ObsidianPalette.TextMuted
                                            )
                                        }
                                        Icon(
                                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = stringResource(if (expanded) R.string.section_collapse else R.string.section_expand),
                                            tint = ObsidianPalette.TextMuted,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                            if (expanded) familyGroups.forEach { group ->
                                item(key = "sg_${group.key}") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = group.title.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ObsidianPalette.Accent,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 1.1.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = listOfNotNull(group.subtitle, group.products.size.toString()).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ObsidianPalette.TextMuted
                                        )
                                    }
                                }
                                items(group.products, key = { "sg_${group.key}_${it.id}" }) { product ->
                                    SearchSealedRow(product = product, onOpen = { onOpenSealed(product.id) }, onAdd = { openAddSealedDialog(product) })
                                }
                            }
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

    // Dialogue d'ajout d'un produit scellé (langue, quantité, Prix d'achat)
    pendingAddSealed?.let { prod ->
        AlertDialog(
            onDismissRequest = { pendingAddSealed = null },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(prod.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.sealed_language), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CARD_LANGUAGES.forEach { code ->
                            val active = sealedLang == code
                            Surface(
                                onClick = { sealedLang = code },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text(code, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    Text(stringResource(R.string.quantity), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 6).forEach { q ->
                            val active = sealedQty == q
                            Surface(
                                onClick = { sealedQty = q },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text("×$q", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = sealedPriceText,
                        onValueChange = { sealedPriceText = it },
                        label = { Text(stringResource(R.string.unit_purchase_price_eur)) },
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
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.Background)
                ) { Text(stringResource(R.string.add), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { pendingAddSealed = null }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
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
            color = ObsidianPalette.Accent,
            letterSpacing = 1.0.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!actionLabel.isNullOrBlank()) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.Accent,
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
                cardName = card.name,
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
                    text = card.name,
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
                        if (card.rarity.isNotEmpty()) append(" · ${card.rarity}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                card.marketPriceEurCents?.let {
                    Text(
                        text = "${priceFlag(card.id)} ${formatCents(it)}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = ObsidianPalette.Gain,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Surface(
                onClick = onQuickAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.AccentTint,
                border = BorderStroke(1.dp, ObsidianPalette.Accent.copy(alpha = 0.6f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.add),
                    tint = ObsidianPalette.Accent,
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
    val context = LocalContext.current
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
                cardName = product.name,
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
                    text = product.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(sealedCategoryLabel(context, product.category))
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
                        text = languageFlag(product.language) + " " +
                            if (product.marketPriceIsEstimate) stringResource(R.string.estimated_price, formatCents(priceCents)) else formatCents(priceCents),
                        color = if (product.marketPriceIsEstimate) ObsidianPalette.TextSecondary else ObsidianPalette.Gain,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = stringResource(R.string.price_unavailable),
                        color = ObsidianPalette.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Surface(
                onClick = onAdd,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.AccentTint,
                border = BorderStroke(1.dp, ObsidianPalette.Accent.copy(alpha = 0.6f))
            ) {
                Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.add_sealed), tint = ObsidianPalette.Accent, modifier = Modifier.padding(9.dp).size(18.dp))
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

internal data class SealedGroup(val key: String, val title: String, val subtitle: String?, val products: List<FfiSealedProduct>)

private fun normalizeForMatch(text: String): String =
    " " + text.lowercase().replace(Regex("[^\\p{L}\\p{N}&]+"), " ").trim() + " "

/**
 * Associe chaque produit scellé à l'extension dont le nom (FR ou EN) apparaît dans son nom ;
 * quand plusieurs noms conviennent, le plus long l'emporte (« Évolutions à Paldea » avant
 * « Paldea »). Les produits sans extension reconnue sont absents de la table.
 *
 * Les noms d'extension sont rangés par suite de mots, avec tous leurs débuts : pour chaque mot du
 * nom du produit, on prolonge la suite tant qu'elle peut encore devenir un nom d'extension. On ne
 * compare donc plus chaque produit aux ~900 noms (4 000 produits × 900 noms laissaient l'écran
 * vide plusieurs secondes).
 */
internal fun matchSealedSets(products: List<FfiSealedProduct>, sets: List<FfiCardSet>): Map<String, String> {
    val ranked = sets.flatMap { set ->
        listOf(set.name, set.nameEn).distinct()
            .filter { it.length >= 4 || (it.length >= 3 && it.any(Char::isDigit)) }
            .map { normalizeForMatch(it).trim() to set.id }
    }.filter { it.first.isNotEmpty() }.sortedByDescending { it.first.length }
    // Nom complet -> (rang, extension) ; le rang le plus petit est le nom le plus long.
    val names = HashMap<String, Pair<Int, String>>(ranked.size * 2)
    val prefixes = HashSet<String>(ranked.size * 4)
    ranked.forEachIndexed { rank, (name, setId) ->
        names.putIfAbsent(name, rank to setId)
        var cut = name.indexOf(' ')
        while (cut > 0) {
            prefixes += name.substring(0, cut)
            cut = name.indexOf(' ', cut + 1)
        }
    }
    val result = HashMap<String, String>(products.size * 2)
    for (product in products) {
        var best: Pair<Int, String>? = null
        for (text in listOf(product.name, product.nameEn).distinct()) {
            val words = normalizeForMatch(text).trim().split(' ').filter { it.isNotEmpty() }
            for (start in words.indices) {
                val phrase = StringBuilder()
                for (end in start until words.size) {
                    if (end > start) phrase.append(' ')
                    phrase.append(words[end])
                    val key = phrase.toString()
                    val hit = names[key]
                    if (hit != null && (best == null || hit.first < best.first)) best = hit
                    if (key !in prefixes) break
                }
            }
        }
        best?.let { result[product.id] = it.second }
    }
    return result
}

/**
 * Range les produits sous leur extension (table de [matchSealedSets]), de la plus récente à la
 * plus ancienne ; le reste va dans « Autres produits ».
 */
internal fun groupSealedBySet(
    products: List<FfiSealedProduct>,
    setOfProduct: Map<String, String>,
    sets: List<FfiCardSet>,
    otherLabel: String
): List<SealedGroup> {
    val setById = sets.associateBy { it.id }
    val bySet = LinkedHashMap<String, MutableList<FfiSealedProduct>>()
    val others = mutableListOf<FfiSealedProduct>()
    for (product in products) {
        val setId = setOfProduct[product.id]?.takeIf { it in setById }
        if (setId == null) others += product else bySet.getOrPut(setId) { mutableListOf() } += product
    }
    val groups = bySet.entries
        .sortedByDescending { setById[it.key]?.releaseDate.orEmpty() }
        .map { (id, list) ->
            val set = setById.getValue(id)
            SealedGroup(id, set.name, formatReleaseMonth(set.releaseDate), list)
        }
    return if (others.isEmpty()) groups else groups + SealedGroup("other", otherLabel, null, others)
}

/** Langues proposées pour une carte ou un scellé, dans l'ordre des choix. */
internal val CARD_LANGUAGES = listOf("FR", "EN", "JP", "DE", "IT", "ES")

/** Drapeau d'une langue de carte ou de produit. */
internal fun languageFlag(code: String): String = when (code.uppercase()) {
    "JP", "JA" -> "🇯🇵"
    "EN" -> "🇬🇧"
    "FR" -> "🇫🇷"
    "DE" -> "🇩🇪"
    "IT" -> "🇮🇹"
    "ES" -> "🇪🇸"
    else -> code.uppercase()
}
