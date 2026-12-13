package fr.pricedex.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.PriceDexEngine

private enum class BinderViewMode(val label: String) {
    SETS("Sets"),
    MASTER("Master"),
    POKEDEX("Pokédex"),
    WISHLIST("Wishlist"),
    DUPLICATES("Doublons")
}

@Composable
fun BinderGridScreen(
    engine: PriceDexEngine,
    sets: List<FfiCardSet>,
    initialCustomBinderId: String? = null,
    onOpenCard: (String) -> Unit,
    onCollectionUpdated: () -> Unit
) {
    var viewMode by remember { mutableStateOf(BinderViewMode.SETS) }
    var gridCols by remember { mutableIntStateOf(3) }
    var selectedGame by remember { mutableStateOf<String?>(null) }
    val filteredSets = remember(sets, selectedGame) {
        if (selectedGame == null) sets else runCatching { engine.listSetsByGame(selectedGame) }.getOrDefault(sets)
    }
    var selectedSetId by remember(sets) { mutableStateOf(sets.firstOrNull()?.id ?: "pkmn-sv03.5") }
    var slots by remember(selectedSetId) { mutableStateOf(engine.getBinderGrid(selectedSetId)) }
    var customBinders by remember { mutableStateOf(runCatching { engine.listBinders() }.getOrDefault(emptyList())) }
    var activeCustomBinderId by remember(initialCustomBinderId) { mutableStateOf(initialCustomBinderId) }
    var customBinderSlots by remember(activeCustomBinderId) {
        mutableStateOf(
            activeCustomBinderId?.let { runCatching { engine.getCustomBinderGrid(it) }.getOrDefault(emptyList()) }
                ?: emptyList()
        )
    }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var masterQuery by remember { mutableStateOf("Dracaufeu") }
    var masterSlots by remember { mutableStateOf(engine.getPokemonMasterSet("Dracaufeu")) }
    var pokedex by remember { mutableStateOf(engine.getPokedexSummary()) }
    var wishlist by remember { mutableStateOf(engine.listWishlist()) }
    var duplicates by remember { mutableStateOf(engine.listDuplicates()) }
    var onlyMissing by remember { mutableStateOf(false) }
    var showCreateBinder by remember { mutableStateOf(false) }
    var newBinderName by remember { mutableStateOf("") }
    var newBinderGame by remember { mutableStateOf("pokemon") }
    var newBinderLang by remember { mutableStateOf("FR") }

    LaunchedEffect(filteredSets) {
        if (filteredSets.none { it.id == selectedSetId }) {
            filteredSets.firstOrNull()?.let { selectedSetId = it.id }
        }
    }

    fun reloadCurrent() {
        customBinders = runCatching { engine.listBinders() }.getOrDefault(emptyList())
        activeCustomBinderId?.let { id ->
            customBinderSlots = runCatching { engine.getCustomBinderGrid(id) }.getOrDefault(emptyList())
        }
        when (viewMode) {
            BinderViewMode.SETS -> slots = engine.getBinderGrid(selectedSetId)
            BinderViewMode.MASTER -> masterSlots = if (masterQuery.isBlank()) emptyList() else engine.getPokemonMasterSet(masterQuery.trim())
            BinderViewMode.POKEDEX -> pokedex = engine.getPokedexSummary()
            BinderViewMode.WISHLIST -> wishlist = engine.listWishlist()
            BinderViewMode.DUPLICATES -> duplicates = engine.listDuplicates()
        }
    }

    LaunchedEffect(viewMode, selectedSetId, masterQuery, activeCustomBinderId) {
        reloadCurrent()
    }

    val currentSet = filteredSets.find { it.id == selectedSetId } ?: sets.find { it.id == selectedSetId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Sélecteur 5 vues (Sets / Master / Pokédex / Wishlist / Doublons)
        HairlineCard(
            cornerRadius = 12.dp,
            backgroundColor = ObsidianPalette.Surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                BinderViewMode.entries.forEach { m ->
                    val active = viewMode == m
                    Surface(
                        onClick = { viewMode = m },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.SurfaceElevated else Color.Transparent,
                        border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                    ) {
                        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = m.label,
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Header + sélecteur densité grille (3×3 / 4×4)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val (eyebrow, title) = when (viewMode) {
                    BinderViewMode.SETS -> "CLASSEUR MULTI-TCG · FR/EN/JP" to (currentSet?.nameFr ?: "Classeur")
                    BinderViewMode.MASTER -> "MASTER SET PAR PERSONNAGE" to (masterQuery.ifBlank { "Recherche" })
                    BinderViewMode.POKEDEX -> "POKÉDEX NATIONAL" to "Espèces uniques"
                    BinderViewMode.WISHLIST -> "LISTE DE SOUHAITS" to "Cartes recherchées"
                    BinderViewMode.DUPLICATES -> "CARTES EN DOUBLE" to "Prêtes à l'échange"
                }
                Text(
                    text = eyebrow,
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = { gridCols = if (gridCols == 3) 4 else 3 },
                    shape = RoundedCornerShape(9.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Text(
                        text = if (gridCols == 3) "3×3" else "4×4",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.ChampagneGold,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val badge = when (viewMode) {
                    BinderViewMode.SETS -> "${slots.count { it.ownedQuantity > 0u }}/${slots.size}"
                    BinderViewMode.MASTER -> "${masterSlots.count { it.ownedQuantity > 0u }}/${masterSlots.size}"
                    BinderViewMode.POKEDEX -> "${pokedex.ownedSpecies}/1025"
                    BinderViewMode.WISHLIST -> "${wishlist.size}"
                    BinderViewMode.DUPLICATES -> "${duplicates.size}"
                }
                StatusPill(
                    text = badge,
                    textColor = ObsidianPalette.EmeraldBright,
                    backgroundColor = ObsidianPalette.EmeraldTint
                )
            }
        }

        if (viewMode == BinderViewMode.SETS) {
            val ownedCount = slots.count { it.ownedQuantity > 0u }
            val progress = ownedCount.toFloat() / slots.size.coerceAtLeast(1).toFloat()
            val missingValueCents = slots.filter { it.ownedQuantity == 0u }.sumOf { it.marketPriceEurCents ?: 0L }

            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ObsidianPalette.SurfaceElevated)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.Emerald)
                )
            }

            Spacer(Modifier.height(10.dp))
            // Filtre Multi-TCG + bouton "+ Classeur"
            val gameFilters = listOf<Pair<String?, String>>(
                null to "Tous",
                "pokemon" to "Pokémon",
                "one_piece" to "One Piece",
                "lorcana" to "Lorcana"
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(gameFilters) { (code, label) ->
                    val active = selectedGame == code
                    Surface(
                        onClick = { selectedGame = code },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
                item {
                    Surface(
                        onClick = {
                            newBinderName = ""
                            newBinderGame = selectedGame ?: "pokemon"
                            newBinderLang = "FR"
                            showCreateBinder = true
                        },
                        shape = RoundedCornerShape(9.dp),
                        color = ObsidianPalette.ChampagneTint,
                        border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.7f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(13.dp))
                            Text(
                                text = "Classeur",
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianPalette.ChampagneGold,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(customBinders, key = { "cb_${it.id}" }) { cb ->
                    val selected = activeCustomBinderId == cb.id
                    Surface(
                        onClick = {
                            activeCustomBinderId = if (selected) null else cb.id
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (selected) ObsidianPalette.Emerald else ObsidianPalette.ChampagneGold.copy(alpha = 0.4f)
                        )
                    ) {
                        Text(
                            text = "★ ${cb.name}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) ObsidianPalette.EmeraldBright else ObsidianPalette.ChampagneGold,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                items(filteredSets, key = { it.id }) { set ->
                    val selected = activeCustomBinderId == null && selectedSetId == set.id
                    Surface(
                        onClick = {
                            activeCustomBinderId = null
                            selectedSetId = set.id
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(
                            1.dp,
                            if (selected) ObsidianPalette.ChampagneGold else ObsidianPalette.Border
                        )
                    ) {
                        Text(
                            text = set.code,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }

            val activeBinderObj = activeCustomBinderId?.let { id -> customBinders.firstOrNull { it.id == id } }
            if (activeBinderObj != null) {
                Spacer(Modifier.height(8.dp))
                HairlineCard(
                    cornerRadius = 10.dp,
                    borderColor = ObsidianPalette.Emerald.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(activeBinderObj.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = ObsidianPalette.TextPrimary)
                            Text("${customBinderSlots.size} carte(s) rangée(s) · ${activeBinderObj.language}", fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    renameText = activeBinderObj.name
                                    showRenameDialog = true
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Renommer", fontSize = 11.sp, color = ObsidianPalette.ChampagneGold)
                            }
                            TextButton(
                                onClick = {
                                    engine.deleteBinder(activeBinderObj.id)
                                    activeCustomBinderId = null
                                    reloadCurrent()
                                    onCollectionUpdated()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Supprimer", fontSize = 11.sp, color = ObsidianPalette.Danger)
                            }
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Reste à compléter : ${String.format("%.2f €", missingValueCents / 100.0)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextMuted
                    )
                    Surface(
                        onClick = { onlyMissing = !onlyMissing },
                        shape = RoundedCornerShape(8.dp),
                        color = if (onlyMissing) ObsidianPalette.EmeraldTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (onlyMissing) ObsidianPalette.Emerald else ObsidianPalette.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (onlyMissing) Icons.Rounded.Check else Icons.Rounded.FilterList,
                                contentDescription = null,
                                tint = if (onlyMissing) ObsidianPalette.EmeraldBright else ObsidianPalette.TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Manquantes",
                                fontSize = 11.sp,
                                color = if (onlyMissing) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            val visibleSlots = when {
                activeBinderObj != null -> customBinderSlots
                onlyMissing -> slots.filter { it.ownedQuantity == 0u }
                else -> slots
            }
            if (activeBinderObj != null && visibleSlots.isEmpty()) {
                EmptyBinderState("Ce classeur est vide. Ouvre une carte et sélectionne « ${activeBinderObj.name} » pour la ranger ici.")
            } else {
                LazyVerticalGrid(
                columns = GridCells.Fixed(gridCols),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(visibleSlots, key = { it.cardId }) { slot ->
                    BinderCardTile(
                        slot = slot,
                        compact = gridCols == 4,
                        onOpenDetail = { onOpenCard(slot.cardId) },
                        onQuickAdd = {
                            engine.addCardToCollection(
                                FfiAddCardRequest(
                                    catalogId = slot.cardId,
                                    binderId = null,
                                    language = "FR",
                                    finish = "normal",
                                    condition = "NM",
                                    gradedCompany = null,
                                    gradedScore = null,
                                    gradedCert = null,
                                    quantity = 1u,
                                    purchasePriceCents = slot.marketPriceEurCents,
                                    purchaseCurrency = "EUR",
                                    notes = null
                                )
                            )
                            reloadCurrent()
                            onCollectionUpdated()
                        }
                    )
                }
            }
            }
        } else if (viewMode == BinderViewMode.MASTER) {
            val masterOwned = masterSlots.count { it.ownedQuantity > 0u }
            val masterProgress = masterOwned.toFloat() / masterSlots.size.coerceAtLeast(1).toFloat()
            val masterMissingCents = masterSlots.filter { it.ownedQuantity == 0u }.sumOf { it.marketPriceEurCents ?: 0L }
            val suggestions = listOf("Dracaufeu", "Pikachu", "Noctali", "Mew", "Ectoplasma", "Luffy", "Elsa")

            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ObsidianPalette.SurfaceElevated)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(masterProgress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.ChampagneGold)
                )
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = masterQuery,
                onValueChange = { masterQuery = it },
                placeholder = { Text("Nom du Pokémon ou personnage…", color = ObsidianPalette.TextMuted) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianPalette.TextMuted) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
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

            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(suggestions) { name ->
                    val active = masterQuery.equals(name, ignoreCase = true)
                    Surface(
                        onClick = { masterQuery = name },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Text(
                            text = name,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "Reste pour ce Master Set : ${String.format("%.2f €", masterMissingCents / 100.0)}",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextMuted
            )

            Spacer(Modifier.height(8.dp))
            if (masterSlots.isEmpty()) {
                EmptyBinderState("Aucune carte trouvée pour « $masterQuery ».")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(masterSlots, key = { it.cardId }) { slot ->
                        BinderCardTile(
                            slot = slot,
                            compact = gridCols == 4,
                            onOpenDetail = { onOpenCard(slot.cardId) },
                            onQuickAdd = {
                                engine.addCardToCollection(
                                    FfiAddCardRequest(
                                        catalogId = slot.cardId,
                                        binderId = null,
                                        language = "FR",
                                        finish = "normal",
                                        condition = "NM",
                                        gradedCompany = null,
                                        gradedScore = null,
                                        gradedCert = null,
                                        quantity = 1u,
                                        purchasePriceCents = slot.marketPriceEurCents,
                                        purchaseCurrency = "EUR",
                                        notes = "Master Set $masterQuery"
                                    )
                                )
                                reloadCurrent()
                                onCollectionUpdated()
                            }
                        )
                    }
                }
            }
        } else if (viewMode == BinderViewMode.POKEDEX) {
            Spacer(Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridCols),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(pokedex.slots, key = { it.pokedexNumber }) { slot ->
                    val owned = slot.ownedQuantity > 0u
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianPalette.Surface)
                            .border(
                                1.dp,
                                if (owned) ObsidianPalette.Emerald.copy(alpha = 0.6f) else ObsidianPalette.Border,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { onOpenCard(slot.representativeCardId) }
                            .padding(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(63f / 88f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(ObsidianPalette.SurfaceElevated)
                        ) {
                            AsyncImage(
                                model = slot.imageUrl,
                                contentDescription = slot.nameFr,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(if (owned) 1f else 0.25f)
                            )
                            Text(
                                text = "#${slot.pokedexNumber}",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianPalette.TextPrimary,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(3.dp)
                                    .background(ObsidianPalette.Background.copy(alpha = 0.78f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                            if (owned) {
                                Text(
                                    text = "×${slot.ownedQuantity}",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ObsidianPalette.Background,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .background(ObsidianPalette.Emerald, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = slot.nameFr,
                            fontSize = if (gridCols == 4) 10.sp else 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        } else if (viewMode == BinderViewMode.WISHLIST) {
            Spacer(Modifier.height(10.dp))
            if (wishlist.isEmpty()) {
                EmptyBinderState("Ta Wishlist est vide. Tape sur une carte puis sur le cœur pour la suivre.")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(wishlist, key = { "${it.card.id}_${it.language}" }) { item ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianPalette.Surface)
                                .border(1.dp, ObsidianPalette.Danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .clickable { onOpenCard(item.card.id) }
                                .padding(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(63f / 88f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ObsidianPalette.SurfaceElevated)
                            ) {
                                AsyncImage(
                                    model = item.card.imageUrl,
                                    contentDescription = item.card.nameFr,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Favorite,
                                    contentDescription = null,
                                    tint = ObsidianPalette.Danger,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(15.dp)
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(item.card.nameFr, fontSize = 11.sp, color = ObsidianPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            item.card.marketPriceEurCents?.let {
                                Text(String.format("%.2f €", it / 100.0), fontSize = 10.sp, color = ObsidianPalette.EmeraldBright)
                            }
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(10.dp))
            if (duplicates.isEmpty()) {
                EmptyBinderState("Aucun doublon pour le moment (les cartes possédées en 2+ exemplaires apparaissent ici).")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(duplicates, key = { it.cardId }) { slot ->
                        BinderCardTile(
                            slot = slot,
                            compact = gridCols == 4,
                            onOpenDetail = { onOpenCard(slot.cardId) },
                            onQuickAdd = { onOpenCard(slot.cardId) }
                        )
                    }
                }
            }
        }
    }

    if (showCreateBinder) {
        AlertDialog(
            onDismissRequest = { showCreateBinder = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text("Nouveau classeur") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newBinderName,
                        onValueChange = { newBinderName = it },
                        label = { Text("Nom (ex. Master Set OP-05)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("pokemon" to "Pokémon", "one_piece" to "One Piece", "lorcana" to "Lorcana").forEach { (code, label) ->
                            val active = newBinderGame == code
                            Surface(
                                onClick = { newBinderGame = code },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                            ) {
                                Text(
                                    label,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    fontSize = 11.sp,
                                    color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("FR", "EN", "JP").forEach { lang ->
                            val active = newBinderLang == lang
                            Surface(
                                onClick = { newBinderLang = lang },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(
                                    lang,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    fontSize = 11.sp,
                                    color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = newBinderName.isNotBlank(),
                    onClick = {
                        val createdId = engine.createCustomBinder(
                            name = newBinderName.trim(),
                            game = newBinderGame,
                            language = newBinderLang,
                            targetSetId = currentSet?.takeIf { it.game == newBinderGame }?.id
                        )
                        showCreateBinder = false
                        activeCustomBinderId = createdId
                        reloadCurrent()
                        onCollectionUpdated()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.Emerald,
                        contentColor = Color(0xFF042F1E)
                    )
                ) { Text("Créer") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateBinder = false }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    if (showRenameDialog && activeCustomBinderId != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text("Renommer le classeur") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Nouveau nom") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        engine.renameBinder(activeCustomBinderId!!, renameText.trim())
                        showRenameDialog = false
                        reloadCurrent()
                        onCollectionUpdated()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.ChampagneGold,
                        contentColor = ObsidianPalette.Background
                    )
                ) { Text("Enregistrer") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Annuler", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }
}

@Composable
private fun EmptyBinderState(text: String) {
    HairlineCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            modifier = Modifier.padding(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary
        )
    }
}

@Composable
private fun BinderCardTile(
    slot: FfiBinderSlot,
    compact: Boolean,
    onOpenDetail: () -> Unit,
    onQuickAdd: () -> Unit
) {
    val owned = slot.ownedQuantity > 0u
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianPalette.Surface)
            .border(
                width = 1.dp,
                color = if (owned) ObsidianPalette.ChampagneGold.copy(alpha = 0.55f) else ObsidianPalette.Border,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onOpenDetail)
            .padding(5.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(63f / 88f)
                .clip(RoundedCornerShape(6.dp))
                .background(ObsidianPalette.SurfaceElevated)
        ) {
            AsyncImage(
                model = slot.imageUrl,
                contentDescription = slot.nameFr,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (owned) 1f else 0.30f)
            )
            if (owned) {
                Text(
                    text = "×${slot.ownedQuantity}",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.Background,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .background(ObsidianPalette.ChampagneGold, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            } else {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(6.dp),
                    color = ObsidianPalette.Background.copy(alpha = 0.75f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Ajout rapide",
                        tint = ObsidianPalette.ChampagneGold,
                        modifier = Modifier.padding(3.dp).size(13.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = slot.nameFr,
            fontSize = if (compact) 10.sp else 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(slot.number, fontSize = 9.sp, color = ObsidianPalette.TextMuted)
            slot.marketPriceEurCents?.let {
                Text(
                    text = String.format("%.0f€", it / 100.0),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.EmeraldBright
                )
            }
        }
    }
}
