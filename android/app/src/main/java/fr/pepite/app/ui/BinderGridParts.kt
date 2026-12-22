package fr.pepite.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.FfiPokedexSummary
import uniffi.pricedex_ffi.FfiWishlistItem
import uniffi.pricedex_ffi.PriceDexEngine

// Éléments de l'onglet Collection : barres, tuiles de cartes et d'extensions, collections en cours.

@Composable
internal fun DetailTopBar(
    title: String,
    subtitle: String,
    badge: String,
    gridCols: Int,
    onToggleCols: () -> Unit,
    onBack: () -> Unit,
    /** null : cet écran n'a pas d'affichage en liste. */
    listMode: Boolean? = null,
    onToggleList: () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, ObsidianPalette.Border)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = ObsidianPalette.TextPrimary,
                    modifier = Modifier.padding(8.dp).size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (listMode != null) {
                Surface(
                    onClick = onToggleList,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(
                        imageVector = if (listMode) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                        contentDescription = stringResource(if (listMode) R.string.view_as_grid else R.string.view_as_list),
                        tint = ObsidianPalette.Accent,
                        modifier = Modifier.padding(6.dp).size(16.dp)
                    )
                }
            }
            if (listMode != true) {
                Surface(
                    onClick = onToggleCols,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.Surface,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Rounded.GridView, contentDescription = null, tint = ObsidianPalette.Accent, modifier = Modifier.size(13.dp))
                        Text(
                            text = stringResource(R.string.grid_columns, gridCols),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.Accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            StatusPill(text = badge, textColor = ObsidianPalette.Gain, backgroundColor = ObsidianPalette.GainTint)
        }
    }
}

@Composable
internal fun ListTileCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    HairlineCard(
        cornerRadius = 16.dp,
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = RoundedCornerShape(10.dp), color = accent.copy(alpha = 0.14f)) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.padding(8.dp).size(20.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary, maxLines = 1)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun EmptyBinderState(text: String) {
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
            .border(1.dp, if (owned) ObsidianPalette.Accent.copy(alpha = 0.55f) else ObsidianPalette.Border, RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenDetail)
            .padding(5.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.nameFr,
                cardNumber = slot.number,
                imageAlpha = if (owned) 1f else 0.42f,
                thumbnail = true,
                modifier = Modifier.fillMaxSize()
            )
            if (owned) {
                Text(
                    text = "×${slot.ownedQuantity}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.Background,
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(ObsidianPalette.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
                )
            } else {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(6.dp),
                    color = ObsidianPalette.Background.copy(alpha = 0.78f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.quick_add), tint = ObsidianPalette.Accent, modifier = Modifier.padding(3.dp).size(13.dp))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = slot.nameFr,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // En 4 colonnes, « 001 » au lieu de « 001/165 » : le prix garde sa place.
            Text(
                if (compact) slot.number.substringBefore('/') else slot.number,
                fontSize = 11.sp,
                color = ObsidianPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            slot.marketPriceEurCents?.let {
                Text(
                    if (compact) formatCompactEuroCents(it) else "${priceFlag(slot.cardId)} ${formatCompactEuroCents(it)}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.Gain,
                    maxLines = 1
                )
            }
        }
    }
}

internal fun gameLabel(code: String): String = when (code) {
    "one_piece" -> "One Piece"
    "lorcana" -> "Lorcana"
    else -> "Pokémon"
}

/** Logo de l'extension (TCGdex, en français puis en anglais), sinon une pastille neutre. */
@Composable
internal fun SetLogo(set: FfiCardSet, modifier: Modifier = Modifier.width(64.dp).height(34.dp)) {
    var model by remember(set.logoUrl) { mutableStateOf(set.logoUrl) }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val url = model
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = set.nameFr,
                contentScale = ContentScale.Fit,
                onError = { model = if ("/fr/" in url) url.replace("/fr/", "/en/") else null },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Sans logo : pastille neutre (le code de l'extension est déjà écrit à côté).
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = ObsidianPalette.SurfaceElevated,
                border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Style, contentDescription = null, tint = ObsidianPalette.TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Collections en cours : grandes tuiles sur deux colonnes, logo, progression et pourcentage. */
@Composable
internal fun InProgressSets(
    sets: List<FfiCardSet>,
    ownedBySet: Map<String, Int>,
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    onOpenSet: (FfiCardSet) -> Unit
) {
    val previewCount = 4
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.in_progress_title).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.Accent,
                letterSpacing = 1.1.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = pluralStringResource(R.plurals.series_set_count, sets.size, sets.size),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.TextMuted
            )
        }
        val visible = if (showAll) sets else sets.take(previewCount)
        visible.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { set ->
                    InProgressTile(set, ownedBySet[set.id] ?: 0, Modifier.weight(1f)) { onOpenSet(set) }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (sets.size > previewCount) {
            TextButton(onClick = onToggleShowAll, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(
                    text = if (showAll) stringResource(R.string.in_progress_show_less) else stringResource(R.string.in_progress_show_all, sets.size),
                    color = ObsidianPalette.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun InProgressTile(set: FfiCardSet, owned: Int, modifier: Modifier, onClick: () -> Unit) {
    val total = set.totalCards.toInt().coerceAtLeast(1)
    val pct = (owned.toFloat() / total).coerceIn(0f, 1f)
    val complete = owned >= total
    val barColor = if (complete) ObsidianPalette.Gain else ObsidianPalette.Accent
    HairlineCard(
        cornerRadius = 16.dp,
        borderColor = if (complete) ObsidianPalette.Gain.copy(alpha = 0.6f) else ObsidianPalette.Accent.copy(alpha = 0.45f),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            SetLogo(set, Modifier.fillMaxWidth().height(58.dp))
            Spacer(Modifier.height(10.dp))
            Text(
                text = set.nameFr,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = "$owned/${set.totalCards}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = ObsidianPalette.TextSecondary
                )
                Text(
                    text = stringResource(R.string.in_progress_percent, (pct * 100).roundToInt()),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = if (complete) ObsidianPalette.Gain else ObsidianPalette.TextPrimary
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ObsidianPalette.SurfaceElevated)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(pct)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(barColor)
                )
            }
        }
    }
}

/** « 2023-09-22 » → « sept. 2023 » dans la langue de l'appareil. */
internal fun formatReleaseMonth(isoDate: String?): String? = isoDate?.let {
    runCatching {
        java.time.LocalDate.parse(it.take(10))
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.getDefault()))
    }.getOrNull()
}

/** Drapeau de la langue d'impression dont la cote est affichée. */
internal fun priceFlag(cardId: String): String = if (cardId.startsWith("pkmn-jp-")) "🇯🇵" else "🇫🇷"

/** Cartes d'un classeur, en grille (2 à 4 colonnes) ou en liste. */
@Composable
internal fun SlotCollection(
    slots: List<FfiBinderSlot>,
    gridCols: Int,
    listMode: Boolean,
    onOpen: (FfiBinderSlot) -> Unit,
    onQuickAdd: (FfiBinderSlot) -> Unit,
    modifier: Modifier = Modifier
) {
    if (listMode) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = modifier
        ) {
            items(slots, key = { it.cardId }) { slot ->
                BinderCardRow(slot, onOpenDetail = { onOpen(slot) }, onQuickAdd = { onQuickAdd(slot) })
            }
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridCols),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = modifier
        ) {
            items(slots, key = { it.cardId }) { slot ->
                BinderCardTile(
                    slot = slot,
                    compact = gridCols == 4,
                    onOpenDetail = { onOpen(slot) },
                    onQuickAdd = { onQuickAdd(slot) }
                )
            }
        }
    }
}

@Composable
private fun BinderCardRow(slot: FfiBinderSlot, onOpenDetail: () -> Unit, onQuickAdd: () -> Unit) {
    val owned = slot.ownedQuantity > 0u
    HairlineCard(
        cornerRadius = 12.dp,
        borderColor = if (owned) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenDetail)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.nameFr,
                cardNumber = slot.number,
                imageAlpha = if (owned) 1f else 0.45f,
                compactPlaceholder = true,
                modifier = Modifier.width(36.dp).aspectRatio(63f / 88f).clip(RoundedCornerShape(4.dp))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    slot.nameFr,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (owned) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    listOf(slot.number, slot.rarity).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                slot.marketPriceEurCents?.let {
                    Text("${priceFlag(slot.cardId)} ${formatCompactEuroCents(it)}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.Gain, maxLines = 1)
                }
                if (owned) {
                    Text("×${slot.ownedQuantity}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = ObsidianPalette.Accent)
                }
            }
            if (!owned) {
                Surface(
                    onClick = onQuickAdd,
                    shape = RoundedCornerShape(8.dp),
                    color = ObsidianPalette.SurfaceElevated,
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.quick_add), tint = ObsidianPalette.Accent, modifier = Modifier.padding(5.dp).size(16.dp))
                }
            }
        }
    }
}

/** Une extension dans une liste : logo, nom, code, nombre de cartes, date, progression. */
@Composable
internal fun SetListRow(set: FfiCardSet, ownedInSet: Int, onClick: () -> Unit) {
    val totalInSet = set.totalCards.toInt().coerceAtLeast(1)
    val pct = (ownedInSet.toFloat() / totalInSet.toFloat()).coerceIn(0f, 1f)
    HairlineCard(
        cornerRadius = 14.dp,
        borderColor = if (ownedInSet > 0) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SetLogo(set)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = set.nameFr,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = set.code.take(8),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianPalette.TextSecondary,
                            modifier = Modifier
                                .border(1.dp, ObsidianPalette.Border, RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                        val details = listOfNotNull(
                            pluralStringResource(R.plurals.set_card_count, set.totalCards.toInt(), set.totalCards.toInt()),
                            formatReleaseMonth(set.releaseDate),
                            if (set.id.startsWith("pkmn-jp-")) "🇯🇵" else null
                        ).joinToString(" · ")
                        Text(
                            text = details,
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (ownedInSet > 0) {
                    StatusPill(
                        text = "$ownedInSet/${set.totalCards}",
                        textColor = ObsidianPalette.Gain,
                        backgroundColor = ObsidianPalette.GainTint
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = ObsidianPalette.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (ownedInSet > 0) {
                Spacer(Modifier.height(7.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(pct)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianPalette.Accent)
                    )
                }
            }
        }
    }
}

/** Une famille d'extensions (XY, McDonald's…) : logo de sa dernière extension, nombre, années, progression. */
@Composable
internal fun FamilyRow(group: FamilyGroup, ownedBySet: Map<String, Int>, onClick: () -> Unit) {
    val owned = group.sets.sumOf { ownedBySet[it.id] ?: 0 }
    val total = group.sets.sumOf { it.totalCards.toInt() }.coerceAtLeast(1)
    HairlineCard(
        cornerRadius = 16.dp,
        borderColor = if (owned > 0) ObsidianPalette.Accent.copy(alpha = 0.45f) else ObsidianPalette.Border,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SetLogo(group.sets.first(), Modifier.width(84.dp).height(46.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.family.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            pluralStringResource(R.plurals.series_set_count, group.sets.size, group.sets.size),
                            familyYears(group.sets)
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted,
                        maxLines = 1
                    )
                }
                if (owned > 0) {
                    StatusPill(
                        text = pluralStringResource(R.plurals.family_owned_cards, owned, owned),
                        textColor = ObsidianPalette.Gain,
                        backgroundColor = ObsidianPalette.GainTint
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = ObsidianPalette.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (owned > 0) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.SurfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((owned.toFloat() / total).coerceIn(0.01f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianPalette.Accent)
                    )
                }
            }
        }
    }
}
