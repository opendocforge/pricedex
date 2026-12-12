package fr.pricedex.app.ui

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

    val ownedCount = slots.count { it.ownedQuantity > 0u }
    val totalCount = slots.size.coerceAtLeast(1)
    val progress = ownedCount.toFloat() / totalCount.toFloat()
    val visibleSlots = if (onlyMissing) slots.filter { it.ownedQuantity == 0u } else slots

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Text("Classeur Visuel 3×3", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))

        // Sélecteur d'extension horizontal
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(sets) { set ->
                FilterChip(
                    selected = selectedSetId == set.id,
                    onClick = { selectedSetId = set.id },
                    label = { Text(set.code) }
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "$ownedCount / ${slots.size} cartes (${(progress * 100).toInt()}%)",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            FilterChip(
                selected = onlyMissing,
                onClick = { onlyMissing = !onlyMissing },
                label = { Text("Manquantes") }
            )
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        )

        // Grille réaliste 3 colonnes façon page de classeur 9 pochettes
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(visibleSlots, key = { it.cardId }) { slot ->
                BinderPocketCard(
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
private fun BinderPocketCard(slot: FfiBinderSlot, onQuickAdd: () -> Unit) {
    val owned = slot.ownedQuantity > 0u
    val borderColor = if (owned) Color(0xFF38BDF8) else Color(0xFF334155)

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E293B))
            .border(if (owned) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable { onQuickAdd() }
            .padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(63f / 88f)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF0F172A))
        ) {
            if (!slot.imageUrl.isNullOrBlank()) {
                AsyncImage(
                    model = slot.imageUrl,
                    contentDescription = slot.nameFr,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (owned) 1f else 0.35f)
                )
            } else {
                Text(
                    text = slot.number,
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            if (owned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xDD0284C7))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text("×${slot.ownedQuantity}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = slot.nameFr,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(slot.number, fontSize = 9.sp, color = Color(0xFF94A3B8))
            slot.marketPriceEurCents?.let {
                Text(String.format("%.0f€", it / 100.0), fontSize = 9.sp, color = Color(0xFF34D399))
            }
        }
    }
}
