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
    SETS("Extensions"),
    POKEDEX("Pokédex"),
    WISHLIST("Wishlist"),
    DUPLICATES("Doublons")
}

@Composable
fun BinderGridScreen(
    engine: PriceDexEngine,
    sets: List<FfiCardSet>,
    onOpenCard: (String) -> Unit,
    onCollectionUpdated: () -> Unit
) {
    var viewMode by remember { mutableStateOf(BinderViewMode.SETS) }
    var gridCols by remember { mutableIntStateOf(3) }
    var selectedSetId by remember(sets) { mutableStateOf(sets.firstOrNull()?.id ?: "pkmn-sv03.5") }
    var slots by remember(selectedSetId) { mutableStateOf(engine.getBinderGrid(selectedSetId)) }
    var pokedex by remember { mutableStateOf(engine.getPokedexSummary()) }
    var wishlist by remember { mutableStateOf(engine.listWishlist()) }
    var duplicates by remember { mutableStateOf(engine.listDuplicates()) }
    var onlyMissing by remember { mutableStateOf(false) }

    fun reloadCurrent() {
        when (viewMode) {
            BinderViewMode.SETS -> slots = engine.getBinderGrid(selectedSetId)
            BinderViewMode.POKEDEX -> pokedex = engine.getPokedexSummary()
            BinderViewMode.WISHLIST -> wishlist = engine.listWishlist()
            BinderViewMode.DUPLICATES -> duplicates = engine.listDuplicates()
        }
    }

    LaunchedEffect(viewMode, selectedSetId) {
        reloadCurrent()
    }

    val currentSet = sets.find { it.id == selectedSetId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Sélecteur 4 vues (Extensions / Pokédex / Wishlist / Doublons)
        HairlineCard(
            cornerRadius = 12.dp,
            backgroundColor = ObsidianPalette.Surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                                fontSize = 11.sp,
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
                val (eyebrow, title, pill) = when (viewMode) {
                    BinderViewMode.SETS -> {
                        val owned = slots.count { it.ownedQuantity > 0u }
                        Triple(
                            "MASTER SET · FR/EN/JP",
                            currentSet?.nameFr ?: "Classeur",
                            "$owned / ${slots.size}"
                        )
                    }
                    BinderViewMode.POKEDEX -> Triple(
                        "POKÉDEX NATIONAL",
                        "Espèces uniques",
                        "${pokedex.ownedSpecies} / ${pokedex.nationalTotal}"
                    )
                    BinderViewMode.WISHLIST -> Triple(
                        "LISTE DE SOUHAITS",
                        "Cartes recherchées",
                        "${wishlist.size}"
                    )
                    BinderViewMode.DUPLICATES -> Triple(
                        "CARTES EN DOUBLE",
                        "Prêtes à l'échange",
                        "${duplicates.size}"
                    )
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
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sets) { set ->
                    val selected = selectedSetId == set.id
                    Surface(
                        onClick = { selectedSetId = set.id },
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

            Spacer(Modifier.height(8.dp))
            val visibleSlots = if (onlyMissing) slots.filter { it.ownedQuantity == 0u } else slots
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
