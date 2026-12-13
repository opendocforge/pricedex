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
import androidx.compose.material.icons.rounded.Check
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

@Composable
fun BinderGridScreen(
    engine: PriceDexEngine,
    sets: List<FfiCardSet>,
    onCollectionUpdated: () -> Unit
) {
    var selectedSetId by remember(sets) { mutableStateOf(sets.firstOrNull()?.id ?: "pkmn-sv3pt5") }
    var slots by remember(selectedSetId) { mutableStateOf(engine.getBinderGrid(selectedSetId)) }
    var onlyMissing by remember { mutableStateOf(false) }

    fun reloadSlots() {
        slots = engine.getBinderGrid(selectedSetId)
    }

    val currentSet = sets.find { it.id == selectedSetId }
    val ownedCount = slots.count { it.ownedQuantity > 0u }
    val totalCount = slots.size.coerceAtLeast(1)
    val progress = ownedCount.toFloat() / totalCount.toFloat()
    val visibleSlots = if (onlyMissing) slots.filter { it.ownedQuantity == 0u } else slots
    val missingValueCents = slots
        .filter { it.ownedQuantity == 0u }
        .sumOf { it.marketPriceEurCents ?: 0L }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Header editorial
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MASTER SET · FR",
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    letterSpacing = 1.2.sp
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = currentSet?.nameFr ?: "Classeur 3×3",
                    style = MaterialTheme.typography.headlineSmall,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusPill(
                text = "$ownedCount / ${slots.size}",
                textColor = ObsidianPalette.EmeraldBright,
                backgroundColor = ObsidianPalette.EmeraldTint
            )
        }

        Spacer(Modifier.height(10.dp))

        // Barre de progression fine émeraude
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

        Spacer(Modifier.height(12.dp))

        // Sélecteur d'extensions horizontal (pills hairline)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sets) { set ->
                val selected = selectedSetId == set.id
                Surface(
                    onClick = { selectedSetId = set.id },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) ObsidianPalette.SurfaceElevated else ObsidianPalette.Surface,
                    border = BorderStroke(
                        1.dp,
                        if (selected) ObsidianPalette.Emerald else ObsidianPalette.Border
                    )
                ) {
                    Text(
                        text = set.code,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Barre de synthèse + filtre Manquantes
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (missingValueCents > 0L)
                    "Reste estimé : ${String.format("%.0f €", missingValueCents / 100.0)}"
                else
                    "${(progress * 100).toInt()} % complété · Tape +1",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextSecondary
            )

            Surface(
                onClick = { onlyMissing = !onlyMissing },
                shape = RoundedCornerShape(50),
                color = if (onlyMissing) ObsidianPalette.ChampagneTint else ObsidianPalette.Surface,
                border = BorderStroke(
                    1.dp,
                    if (onlyMissing) ObsidianPalette.ChampagneGold else ObsidianPalette.Border
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (onlyMissing) Icons.Rounded.Check else Icons.Rounded.FilterList,
                        contentDescription = null,
                        tint = if (onlyMissing) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Manquantes",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (onlyMissing) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Grille 3 colonnes façon classeur de prestige
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(visibleSlots, key = { it.cardId }) { slot ->
                ObsidianBinderPocket(
                    slot = slot,
                    onQuickAdd = {
                        engine.addCardToCollection(
                            FfiAddCardRequest(
                                catalogId = slot.cardId,
                                binderId = "binder-default-151-fr",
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
                        reloadSlots()
                        onCollectionUpdated()
                    }
                )
            }
        }
    }
}

@Composable
private fun ObsidianBinderPocket(slot: FfiBinderSlot, onQuickAdd: () -> Unit) {
    val owned = slot.ownedQuantity > 0u
    val isHighEnd = (slot.marketPriceEurCents ?: 0L) >= 10000L
    val borderColor = when {
        owned && isHighEnd -> ObsidianPalette.ChampagneGold
        owned -> ObsidianPalette.Emerald
        else -> ObsidianPalette.Border
    }

    HairlineCard(
        cornerRadius = 12.dp,
        borderColor = borderColor,
        backgroundColor = ObsidianPalette.Surface,
        modifier = Modifier.clickable { onQuickAdd() }
    ) {
        Column(modifier = Modifier.padding(5.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(63f / 88f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ObsidianPalette.Background)
            ) {
                if (!slot.imageUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = slot.imageUrl,
                        contentDescription = slot.nameFr,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (owned) 1f else 0.28f)
                    )
                } else {
                    Text(
                        text = slot.number,
                        color = ObsidianPalette.TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                if (owned) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isHighEnd) ObsidianPalette.ChampagneGold else ObsidianPalette.Emerald
                            )
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = "×${slot.ownedQuantity}",
                            color = Color(0xFF09090B),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(Modifier.height(5.dp))
            Text(
                text = slot.nameFr,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = slot.number,
                    fontSize = 9.sp,
                    color = ObsidianPalette.TextMuted
                )
                slot.marketPriceEurCents?.let {
                    Text(
                        text = String.format("%.0f €", it / 100.0),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isHighEnd) ObsidianPalette.ChampagneGold else ObsidianPalette.EmeraldBright
                    )
                }
            }
        }
    }
}
