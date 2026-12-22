package fr.pepite.app.ui

import android.content.Context
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCardSet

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
        minorUnits < 1_000L -> String.format("%.2f %s", minorUnits / 100.0, sym)
        else -> String.format("%,.0f %s", minorUnits / 100.0, sym)
    }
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
        Triple(R.string.allocation_graded, gradedCents, ObsidianPalette.Accent.copy(alpha = 0.5f)),
        Triple(R.string.allocation_sealed, sealedCents, ObsidianPalette.Accent.copy(alpha = 0.22f))
    )
    val total = parts.sumOf { it.second.coerceAtLeast(0L) }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Une seule barre, découpée par part de valeur.
        if (total > 0L) {
            Row(
                modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                parts.filter { it.second > 0L }.forEach { (_, cents, color) ->
                    Box(Modifier.weight(cents.toFloat() / total).fillMaxHeight().background(color))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            AllocationFigure(parts[0], currency, privacyMode, Modifier.weight(1f))
            AllocationFigure(parts[1], currency, privacyMode, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            AllocationFigure(parts[2], currency, privacyMode, Modifier.weight(1f))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.allocation_realized), style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary)
                Text(
                    text = if (privacyMode) formatMoney(0L, currency, true) else formatGain(realizedCents, currency),
                    style = allocationFigureStyle(),
                    color = if (privacyMode) ObsidianPalette.TextPrimary else gainColor(realizedCents),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun allocationFigureStyle() =
    MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")

@Composable
private fun AllocationFigure(part: Triple<Int, Long, Color>, currency: String, privacyMode: Boolean, modifier: Modifier) {
    val (label, cents, color) = part
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(color))
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary)
        }
        Text(formatMoney(cents, currency, privacyMode), style = allocationFigureStyle(), color = ObsidianPalette.TextPrimary, maxLines = 1)
    }
}

internal const val PINNED_BINDER_KEY = "pinned_binder_id"

internal data class HomeCounts(
    val wishlist: Int = 0,
    val duplicates: Int = 0,
    val alerts: Int = 0,
    val pinnedBinder: Pair<String, String>? = null,
    val pinnedSet: FfiCardSet? = null
)

private enum class HomeShortcut { POKEDEX, WISHLIST, DUPLICATES, BINDER, SET, TRADES, ALERTS }

/** Raccourcis sous la valeur, dans l'ordre des objectifs choisis à la prise en main. */
@Composable
internal fun HomeShortcuts(
    goals: Set<CardGoal>,
    counts: HomeCounts,
    /** « 42/1025 » espèces possédées. */
    pokedex: String,
    onOpenPokedex: () -> Unit,
    onOpenWishlist: () -> Unit,
    onOpenDuplicates: () -> Unit,
    onOpenBinder: (String) -> Unit,
    onOpenSet: (String) -> Unit,
    onOpenTrade: () -> Unit,
    onOpenAlerts: () -> Unit
) {
    val order = buildList {
        if (CardGoal.COLLECT in goals) addAll(listOf(HomeShortcut.WISHLIST, HomeShortcut.SET, HomeShortcut.BINDER, HomeShortcut.DUPLICATES))
        if (CardGoal.PLAY in goals) addAll(listOf(HomeShortcut.DUPLICATES, HomeShortcut.TRADES))
        if (CardGoal.INVEST in goals) add(HomeShortcut.ALERTS)
        if (CardGoal.SELL in goals) addAll(listOf(HomeShortcut.ALERTS, HomeShortcut.DUPLICATES))
        addAll(listOf(HomeShortcut.POKEDEX, HomeShortcut.DUPLICATES, HomeShortcut.WISHLIST, HomeShortcut.SET, HomeShortcut.BINDER, HomeShortcut.ALERTS))
    }.distinct().filter {
        (it != HomeShortcut.BINDER || counts.pinnedBinder != null) && (it != HomeShortcut.SET || counts.pinnedSet != null)
    }

    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(order) { shortcut ->
            when (shortcut) {
                HomeShortcut.POKEDEX -> ShortcutChip(Icons.Rounded.Pets, "${stringResource(R.string.shortcut_pokedex)} $pokedex", onOpenPokedex)
                HomeShortcut.WISHLIST -> ShortcutChip(Icons.Rounded.Favorite, "${stringResource(R.string.wishlist)} ${counts.wishlist}", onOpenWishlist)
                HomeShortcut.DUPLICATES -> ShortcutChip(Icons.Rounded.ContentCopy, "${stringResource(R.string.duplicates)} ${counts.duplicates}", onOpenDuplicates)
                HomeShortcut.BINDER -> counts.pinnedBinder?.let { (id, name) ->
                    ShortcutChip(Icons.Rounded.Folder, stringResource(R.string.shortcut_pinned_binder, name)) { onOpenBinder(id) }
                }
                HomeShortcut.SET -> counts.pinnedSet?.let { set ->
                    ShortcutChip(Icons.Filled.PushPin, stringResource(R.string.shortcut_pinned_binder, set.name)) { onOpenSet(set.id) }
                }
                HomeShortcut.TRADES -> ShortcutChip(Icons.Rounded.SwapHoriz, stringResource(R.string.shortcut_trades), onOpenTrade)
                HomeShortcut.ALERTS -> ShortcutChip(Icons.Rounded.NotificationsNone, "${stringResource(R.string.shortcut_alerts)} ${counts.alerts}", onOpenAlerts)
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
            modifier = Modifier.heightIn(min = 44.dp).padding(horizontal = 14.dp),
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

private fun homePrefs(context: Context) = context.getSharedPreferences("pricedex_prefs", Context.MODE_PRIVATE)

internal fun loadHomeSort(context: Context): HomeSort = HomeSort.fromKey(homePrefs(context).getString(HOME_SORT_KEY, null))

internal fun saveHomeSort(context: Context, sort: HomeSort) {
    homePrefs(context).edit().putString(HOME_SORT_KEY, sort.key).apply()
}

internal fun sortedForHome(items: List<OwnedItem>, mode: HomeSort): List<OwnedItem> {
    val value = { item: OwnedItem -> item.entry.totalMarketValueCents }
    return when (mode) {
        HomeSort.VALUE_DESC -> items.sortedByDescending(value)
        // Les objets sans cote (0) passent après les autres, pas en tête.
        HomeSort.VALUE_ASC -> items.sortedWith(compareBy({ value(it) <= 0L }, { value(it) }))
        HomeSort.RECENT -> items.sortedWith(compareByDescending<OwnedItem> { it.entry.addedAtUnix }.thenByDescending(value))
        HomeSort.OLDEST -> items.sortedWith(compareBy<OwnedItem> { it.entry.addedAtUnix }.thenByDescending(value))
        HomeSort.NAME -> {
            val collator = java.text.Collator.getInstance(java.util.Locale.FRENCH).apply { strength = java.text.Collator.PRIMARY }
            items.sortedWith(compareBy(collator) { it.name })
        }
        // Sans prix d'achat, pas de plus-value connue : ces lignes passent en dernier.
        HomeSort.GAIN -> items.sortedWith(compareBy<OwnedItem> { it.entry.unrealizedPnlCents == null }.thenByDescending { it.entry.unrealizedPnlCents ?: 0L })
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
