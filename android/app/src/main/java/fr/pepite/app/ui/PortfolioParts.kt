package fr.pepite.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.PortfolioSparkline
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioPoint
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.FfiPriceAlert
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine

// Éléments de l'accueil : répartition, raccourcis, premiers pas, tri de la galerie.

internal fun formatGalleryPrice(minorUnits: Long, currency: String): String {
    if (minorUnits <= 0L) return "—"
    if (currency == "JPY") return String.format("%,d ¥", minorUnits)
    val sym = when (currency) {
        "USD" -> "$"
        "GBP" -> "£"
        "CHF" -> "CHF"
        "CAD" -> "CA$"
        else -> "€"
    }
    return when {
        minorUnits < 1_000L -> String.format("%.2f%s", minorUnits / 100.0, sym)
        minorUnits < 10_000L -> String.format("%.0f%s", minorUnits / 100.0, sym)
        else -> String.format("%.0f%s", minorUnits / 100.0, sym)
    }
}

/** Élargit un élément au-delà des marges horizontales de son parent (courbe bord à bord). */
internal fun Modifier.bleedHorizontally(bleed: Dp): Modifier = layout { measurable, constraints ->
    val extra = bleed.roundToPx()
    val width = constraints.maxWidth + extra * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

@Composable
internal fun AllocationSection(
    rawCents: Long,
    gradedCents: Long,
    sealedCents: Long,
    realizedCents: Long,
    currency: String,
    privacyMode: Boolean,
    onClick: () -> Unit
) {
    val parts = listOf(
        Triple(R.string.allocation_raw, rawCents, ObsidianPalette.Accent),
        Triple(R.string.allocation_graded, gradedCents, ObsidianPalette.Accent.copy(alpha = 0.55f)),
        Triple(R.string.allocation_sealed, sealedCents, ObsidianPalette.Accent.copy(alpha = 0.25f))
    )
    val total = parts.sumOf { it.second.coerceAtLeast(0L) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.allocation_title),
                style = MaterialTheme.typography.titleSmall,
                color = ObsidianPalette.TextSecondary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            val rpPos = realizedCents >= 0L
            Text(
                text = stringResource(R.string.allocation_realized) + "  ",
                style = MaterialTheme.typography.labelMedium,
                color = ObsidianPalette.TextMuted
            )
            Text(
                text = if (privacyMode) "••••" else "${if (rpPos) "+" else ""}${formatMoney(realizedCents, currency, false)}",
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = if (privacyMode) ObsidianPalette.TextSecondary else if (rpPos) ObsidianPalette.Gain else ObsidianPalette.Danger
            )
        }
        // Une seule barre fine, segmentée par part de valeur.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(ObsidianPalette.BorderSubtle),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (total > 0L) {
                parts.filter { it.second > 0L }.forEach { (_, cents, color) ->
                    Box(
                        modifier = Modifier
                            .weight(cents.toFloat() / total)
                            .fillMaxHeight()
                            .background(color)
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            parts.forEach { (label, cents, color) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                    Column {
                        Text(text = stringResource(label), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                        Text(
                            text = formatMoney(cents, currency, privacyMode),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = ObsidianPalette.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

internal const val PINNED_BINDER_KEY = "pinned_binder_id"

internal data class HomeCounts(
    val wishlist: Int = 0,
    val duplicates: Int = 0,
    val alerts: Int = 0,
    val pinnedBinder: Pair<String, String>? = null
)

private enum class HomeShortcut { WISHLIST, DUPLICATES, BINDER, TRADES, ALERTS }

/** Raccourcis sous la valeur, dans l'ordre des objectifs choisis à la prise en main. */
@Composable
internal fun HomeShortcuts(
    goals: Set<CardGoal>,
    counts: HomeCounts,
    onOpenWishlist: () -> Unit,
    onOpenDuplicates: () -> Unit,
    onOpenBinder: (String) -> Unit,
    onOpenTrade: () -> Unit,
    onOpenAlerts: () -> Unit
) {
    val order = buildList {
        if (CardGoal.COLLECT in goals) addAll(listOf(HomeShortcut.WISHLIST, HomeShortcut.BINDER, HomeShortcut.DUPLICATES))
        if (CardGoal.PLAY in goals) addAll(listOf(HomeShortcut.DUPLICATES, HomeShortcut.TRADES))
        if (CardGoal.INVEST in goals) add(HomeShortcut.ALERTS)
        if (CardGoal.SELL in goals) addAll(listOf(HomeShortcut.ALERTS, HomeShortcut.DUPLICATES))
        addAll(listOf(HomeShortcut.DUPLICATES, HomeShortcut.WISHLIST, HomeShortcut.BINDER, HomeShortcut.ALERTS))
    }.distinct().filter { it != HomeShortcut.BINDER || counts.pinnedBinder != null }

    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(order) { shortcut ->
            when (shortcut) {
                HomeShortcut.WISHLIST -> ShortcutChip(Icons.Rounded.Favorite, "${stringResource(R.string.wishlist)} · ${counts.wishlist}", onOpenWishlist)
                HomeShortcut.DUPLICATES -> ShortcutChip(Icons.Rounded.ContentCopy, "${stringResource(R.string.duplicates)} · ${counts.duplicates}", onOpenDuplicates)
                HomeShortcut.BINDER -> counts.pinnedBinder?.let { (id, name) ->
                    ShortcutChip(Icons.Rounded.Folder, stringResource(R.string.shortcut_pinned_binder, name)) { onOpenBinder(id) }
                }
                HomeShortcut.TRADES -> ShortcutChip(Icons.Rounded.SwapHoriz, stringResource(R.string.shortcut_trades), onOpenTrade)
                HomeShortcut.ALERTS -> ShortcutChip(Icons.Rounded.NotificationsNone, "${stringResource(R.string.shortcut_alerts)} · ${counts.alerts}", onOpenAlerts)
            }
        }
    }
}

@Composable
private fun ShortcutChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = ObsidianPalette.TextPrimary, maxLines = 1)
        }
    }
}

internal data class FirstStep(val labelRes: Int, val done: Boolean, val action: () -> Unit)

@Composable
internal fun FirstStepsCard(steps: List<FirstStep>, onHide: () -> Unit) {
    HairlineCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.first_steps_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.TextPrimary)
                    Text(
                        stringResource(R.string.first_steps_progress, steps.count { it.done }, steps.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                TextButton(onClick = onHide) {
                    Text(stringResource(R.string.first_steps_hide), color = ObsidianPalette.TextSecondary)
                }
            }
            steps.forEach { step ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !step.done, onClick = step.action)
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (step.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (step.done) ObsidianPalette.Gain else ObsidianPalette.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        stringResource(step.labelRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (step.done) ObsidianPalette.TextMuted else ObsidianPalette.TextPrimary,
                        textDecoration = if (step.done) androidx.compose.ui.text.style.TextDecoration.LineThrough else null
                    )
                }
            }
        }
    }
}

internal const val HOME_SORT_KEY = "home_sort"

/** Ordre de la galerie de l'accueil, mémorisé entre deux lancements. */
internal enum class HomeSort(val key: String, val labelRes: Int) {
    VALUE_DESC("value_desc", R.string.sort_value_desc),
    VALUE_ASC("value_asc", R.string.sort_value_asc),
    RECENT("recent", R.string.sort_recent),
    OLDEST("oldest", R.string.sort_oldest),
    NAME("name", R.string.sort_name),
    GAIN("gain", R.string.sort_gain);

    companion object {
        fun fromKey(key: String?): HomeSort = entries.firstOrNull { it.key == key } ?: VALUE_DESC
    }
}

internal fun sortPortfolioEntries(
    entries: List<uniffi.pricedex_ffi.FfiPortfolioEntry>,
    mode: HomeSort,
    nameOf: (uniffi.pricedex_ffi.FfiPortfolioEntry) -> String
): List<uniffi.pricedex_ffi.FfiPortfolioEntry> = when (mode) {
    HomeSort.VALUE_DESC -> entries.sortedByDescending { it.totalMarketValueCents }
    // Les objets sans cote (0) passent après les autres, pas en tête.
    HomeSort.VALUE_ASC -> entries.sortedWith(compareBy({ it.totalMarketValueCents <= 0L }, { it.totalMarketValueCents }))
    HomeSort.RECENT -> entries.sortedWith(compareByDescending<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.addedAtUnix }.thenByDescending { it.totalMarketValueCents })
    HomeSort.OLDEST -> entries.sortedWith(compareBy<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.addedAtUnix }.thenByDescending { it.totalMarketValueCents })
    HomeSort.NAME -> {
        val collator = java.text.Collator.getInstance(java.util.Locale.FRENCH).apply { strength = java.text.Collator.PRIMARY }
        entries.sortedWith(compareBy(collator) { nameOf(it) })
    }
    // Sans prix d'achat, pas de plus-value connue : ces lignes passent en dernier.
    HomeSort.GAIN -> entries.sortedWith(compareBy<uniffi.pricedex_ffi.FfiPortfolioEntry> { it.unrealizedPnlCents == null }.thenByDescending { it.unrealizedPnlCents ?: 0L })
}

@Composable
internal fun SortChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.sort_by), tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(18.dp))
        }
    }
}

/** Logo de l'accueil : la marque et le nom « Pépite », centrés. */
@Composable
internal fun PepiteWordmark(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_pricedex_mark),
            contentDescription = stringResource(R.string.cd_logo),
            tint = ObsidianPalette.TextPrimary,
            modifier = Modifier.size(28.dp)
        )
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.5).sp),
            color = ObsidianPalette.TextPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}
