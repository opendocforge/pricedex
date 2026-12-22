package fr.pepite.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import java.text.Normalizer
import uniffi.pricedex_ffi.FfiPokedexSlot

/** Tri de l'index des espèces ; même logique que `SpeciesIndex.swift` sur iPhone. */
internal enum class SpeciesFilter(val label: Int) {
    ALL(R.string.filter_all_species), OWNED(R.string.filter_owned_species), MISSING(R.string.missing_label)
}

/** Espèces à montrer : par nom français ou anglais sans se soucier des accents, ou par numéro. */
internal fun filterSpecies(slots: List<FfiPokedexSlot>, filter: SpeciesFilter, query: String): List<FfiPokedexSlot> {
    val wanted = plainText(query)
    val number = wanted.trimStart('#', '0').toUIntOrNull()
    return slots.filter { slot ->
        val kept = when (filter) {
            SpeciesFilter.ALL -> true
            SpeciesFilter.OWNED -> slot.ownedQuantity > 0u
            SpeciesFilter.MISSING -> slot.ownedQuantity == 0u
        }
        kept && when {
            wanted.isEmpty() -> true
            number != null -> slot.pokedexNumber == number
            else -> wanted in plainText(slot.name) || wanted in plainText(slot.nameEn)
        }
    }
}

private val ACCENTS = Regex("\\p{Mn}+")

private fun plainText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase().trim()

/** Une case par espèce, en couleur dès qu'une de ses cartes est dans la collection. */
@Composable
internal fun ColumnScope.SpeciesIndex(slots: List<FfiPokedexSlot>, gridCols: Int, onOpenCard: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(SpeciesFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    val visible = remember(slots, filter, query) { filterSpecies(slots, filter, query) }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(R.string.species_search_hint)) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SpeciesFilter.entries.forEach { f -> Choice(stringResource(f.label), filter == f) { filter = f } }
    }
    Spacer(Modifier.height(10.dp))
    if (visible.isEmpty() && slots.isNotEmpty()) {
        Text(
            stringResource(if (filter == SpeciesFilter.OWNED && query.isBlank()) R.string.species_none_owned else R.string.species_none),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary
        )
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(gridCols),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        modifier = Modifier.weight(1f)
    ) {
        // Clé en Int : un UInt n'entre pas dans un Bundle et fait planter la grille à l'affichage.
        items(visible, key = { it.pokedexNumber.toInt() }) { slot -> SpeciesTile(slot) { onOpenCard(slot.representativeCardId) } }
    }
}

@Composable
private fun SpeciesTile(slot: FfiPokedexSlot, onOpen: () -> Unit) {
    val owned = slot.ownedQuantity > 0u
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianPalette.Surface)
            .border(1.dp, if (owned) ObsidianPalette.Accent.copy(alpha = 0.6f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
            .clickable(onClick = onOpen)
            .padding(5.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated)
        ) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.name,
                cardNumber = "#${slot.pokedexNumber}",
                imageAlpha = if (owned) 1f else 0.30f,
                thumbnail = true,
                modifier = Modifier.fillMaxSize()
            )
            Text(
                text = "#${slot.pokedexNumber}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = ObsidianPalette.TextPrimary,
                modifier = Modifier.align(Alignment.TopStart).padding(3.dp).background(ObsidianPalette.Background.copy(alpha = 0.78f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
            )
            if (owned) {
                Text(
                    text = "×${slot.ownedQuantity}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.Background,
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = slot.name,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
