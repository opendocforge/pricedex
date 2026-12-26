package fr.pepite.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette

/** Accueil « Bourse » : la valeur, sa courbe avec les cartes là où elles sont arrivées, puis les cartes. */
@Composable
internal fun BourseHome(data: HomeData, actions: HomeActions) {
    var toRemove by remember { mutableStateOf<OwnedItem?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { HomeHeader(actions, data.alerts.size) }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = data.total,
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 42.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.2).sp
                        ),
                        color = ObsidianPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = data.changeText(),
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium),
                        color = if (data.privacy) ObsidianPalette.TextMuted else gainColor(data.change.first),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                PrivacyButton(data.privacy, actions.onTogglePrivacy)
            }
        }
        item {
            if (data.history.isEmpty()) {
                if (data.summary.totalItems > 0u) {
                    Text(
                        stringResource(R.string.portfolio_no_history),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ObsidianPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                    )
                }
            } else {
                ValueCurve(
                    points = data.history,
                    description = data.curveDescription(),
                    pins = data.items,
                    fillAlpha = 0.05f,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(152.dp)
                )
                RangeRow(HomeRange.entries, data.range, { it.labelRes }, actions.onRange)
            }
        }
        item { HomeNotices(data, actions, Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) }

        if (data.items.isEmpty()) {
            item { EmptyCollection(actions.onSearch, actions.onImport, Modifier.padding(20.dp)) }
        } else {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.collection_preview),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ObsidianPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    SortMenu(data.sort, actions.onSort)
                }
            }
            item {
                val count = data.summary.totalItems.toInt()
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(data.items.take(HOME_CARDS), key = { it.entry.entryId }) { item ->
                        LargeCard(item, data, onOpen = { actions.onOpenItem(item) }, onRemove = { toRemove = item })
                    }
                    item(key = "all") { AllCardsTile(count, actions.onOpenCollection) }
                }
            }
        }
        item { HomeFooter(data, actions, Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp)) }
    }
    toRemove?.let { RemoveItemDialog(it, onConfirm = { actions.onRemoveItem(it) }, onDismiss = { toRemove = null }) }
}

/** Cartes montrées sur l'accueil ; les autres sont dans Collection. */
private const val HOME_CARDS = 30

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LargeCard(item: OwnedItem, data: HomeData, onOpen: () -> Unit, onRemove: () -> Unit) {
    val price = formatMoney(item.entry.totalMarketValueCents, data.currency, data.privacy)
    Column(
        Modifier
            .width(160.dp)
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.remove),
                onLongClick = onRemove,
                onClick = onOpen
            )
    ) {
        CardArtworkImage(
            imageUrl = item.imageUrl,
            cardName = item.name,
            cardNumber = item.number,
            thumbnail = false,
            product = !item.isCard,
            modifier = Modifier.size(160.dp, 223.dp).clip(RoundedCornerShape(8.dp))
                .then(if (item.isCard) Modifier else Modifier.background(ObsidianPalette.SurfaceElevated).padding(12.dp))
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
            Text(
                if (item.entry.totalMarketValueCents > 0L || data.privacy) price else stringResource(R.string.no_quote_short),
                style = style,
                color = ObsidianPalette.TextPrimary,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            // Variation relevée sur la semaine ; rien tant qu'il n'y a pas deux jours de cotes.
            item.deltaPercent?.let { Text(formatPercent(it), style = style, color = gainColor(it), maxLines = 1) }
        }
    }
}

@Composable
private fun AllCardsTile(count: Int, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(8.dp),
        color = ObsidianPalette.Surface,
        modifier = Modifier.size(120.dp, 223.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                pluralStringResource(R.plurals.see_all_items, count, count),
                style = MaterialTheme.typography.titleMedium,
                color = ObsidianPalette.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

/** Périodes en texte simple, la choisie en gras ; toute la case est touchable. */
@Composable
internal fun <T> RangeRow(options: List<T>, selected: T, label: (T) -> Int, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        options.forEach { option ->
            val active = option == selected
            Surface(
                selected = active,
                onClick = { onSelect(option) },
                color = Color.Transparent,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(label(option)),
                        style = TextStyle(fontFamily = MaterialTheme.typography.bodyMedium.fontFamily),
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
