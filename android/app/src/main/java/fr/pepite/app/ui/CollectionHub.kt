package fr.pepite.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import fr.pepite.app.R
import fr.pepite.app.ui.theme.AppStyle
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.VitrineDisplayFont
import uniffi.pricedex_ffi.FfiCardSet
import uniffi.pricedex_ffi.PriceDexEngine

// Haut de l'onglet Collection : ce que l'on possède, présenté selon le style choisi.

/** Ce que Collection montre de tes objets, et ce qu'on peut en faire. */
internal class OwnedCollection(
    val engine: PriceDexEngine,
    /** Dans l'ordre choisi. */
    val items: List<OwnedItem>,
    val binders: List<SetBinder>,
    val currency: String,
    val privacy: Boolean,
    val sort: HomeSort,
    val revision: Int,
    val onSort: (HomeSort) -> Unit,
    val onOpen: (OwnedItem) -> Unit,
    val onRemove: (OwnedItem) -> Unit
) {
    fun money(cents: Long): String = formatMoney(cents, currency, privacy)
}

internal enum class HubView { SHELF, CARDS, SETS, SEALED, LISTS }

/** Onglets du haut, le premier ouvert d'office. Seule la Bourse sépare les scellés, les deux autres styles les montrent avec le reste. */
internal fun hubTabs(style: AppStyle): List<Pair<HubView, Int>> = when (style) {
    AppStyle.BOURSE -> listOf(
        HubView.CARDS to R.string.hub_cards,
        HubView.SETS to R.string.hub_sets,
        HubView.SEALED to R.string.hub_sealed,
        HubView.LISTS to R.string.hub_lists
    )
    AppStyle.VITRINE -> listOf(
        HubView.SHELF to R.string.hub_shelf,
        HubView.CARDS to R.string.hub_objects,
        HubView.SETS to R.string.hub_sets,
        HubView.LISTS to R.string.hub_lists
    )
    AppStyle.CLASSEUR -> listOf(HubView.SHELF to R.string.hub_shelf, HubView.SETS to R.string.hub_sets, HubView.LISTS to R.string.hub_lists)
}

@Composable
internal fun HubHeader(itemCount: Int, onSearch: () -> Unit) {
    val style = ObsidianPalette.style
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = when {
                style == AppStyle.VITRINE && itemCount > 0 -> pluralStringResource(R.plurals.object_count, itemCount, itemCount)
                style == AppStyle.CLASSEUR -> stringResource(R.string.my_shelf)
                else -> stringResource(R.string.tab_collection)
            },
            style = when (style) {
                AppStyle.BOURSE -> MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.9).sp, fontWeight = FontWeight.SemiBold)
                AppStyle.VITRINE -> TextStyle(fontFamily = VitrineDisplayFont, fontWeight = FontWeight.ExtraBold, fontSize = 46.sp, lineHeight = 48.sp)
                AppStyle.CLASSEUR -> MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
            },
            color = ObsidianPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        IconButton(onClick = onSearch) {
            Icon(Icons.Rounded.Search, stringResource(R.string.search_card_or_box_hint), tint = ObsidianPalette.TextPrimary)
        }
    }
}

@Composable
internal fun HubTabBar(selected: HubView, onSelect: (HubView) -> Unit) {
    val line = ObsidianPalette.BorderSubtle
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 9.dp)
    ) {
        hubTabs(ObsidianPalette.style).forEach { (view, label) ->
            val active = view == selected
            val mark = if (active) ObsidianPalette.TextPrimary else Color.Transparent
            Box(
                Modifier
                    .height(48.dp)
                    .selectable(selected = active, role = Role.Tab) { onSelect(view) }
                    .padding(horizontal = 11.dp)
                    .drawBehind { drawRect(mark, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                    maxLines = 1
                )
            }
        }
    }
}

/** Les objets possédés : sur l'étagère, ou dans la mise en page du style. */
@Composable
internal fun OwnedView(
    owned: OwnedCollection,
    view: HubView,
    onSearch: () -> Unit,
    onImport: () -> Unit,
    onOpenBinder: (SetBinder) -> Unit,
    onOpenLoose: (sealed: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var toRemove by remember { mutableStateOf<OwnedItem?>(null) }
    val onRemove = { item: OwnedItem -> toRemove = item }
    when {
        owned.items.isEmpty() -> Box(modifier.padding(20.dp)) { EmptyCollection(onSearch, onImport) }
        view == HubView.SHELF -> Shelf(owned, onOpenBinder, onOpenLoose, modifier)
        ObsidianPalette.style == AppStyle.VITRINE -> ShowcaseWall(owned, onRemove, modifier)
        else ->
            OwnedList(owned, owned.items.filter { it.isCard == (view != HubView.SEALED) }, onRemove, modifier)
    }
    toRemove?.let { RemoveItemDialog(it, onConfirm = { owned.onRemove(it) }, onDismiss = { toRemove = null }) }
}

// ---------- Bourse : une ligne par objet ----------

@Composable
internal fun OwnedList(owned: OwnedCollection, items: List<OwnedItem>, onRemove: (OwnedItem) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val count = items.sumOf { it.entry.quantity.toInt() }
                Text(
                    pluralStringResource(R.plurals.object_count, count, count) + ", " + owned.money(items.sumOf { it.entry.totalMarketValueCents }),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = ObsidianPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                SortMenu(owned.sort, owned.onSort)
            }
        }
        items(items, key = { it.entry.entryId }) { item -> OwnedRow(item, owned, onRemove) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OwnedRow(item: OwnedItem, owned: OwnedCollection, onRemove: (OwnedItem) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.remove),
                onLongClick = { onRemove(item) },
                onClick = { owned.onOpen(item) }
            )
            .heightIn(min = 76.dp)
            .padding(horizontal = 20.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CardArtworkImage(
            imageUrl = item.imageUrl,
            cardName = item.name,
            cardNumber = item.number,
            compactPlaceholder = true,
            product = !item.isCard,
            modifier = Modifier.size(44.dp, 61.dp).clip(RoundedCornerShape(3.dp))
        )
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                color = ObsidianPalette.TextPrimary,
                // Le nom d'un scellé commence par son extension : ce qu'il est vient après.
                maxLines = if (item.isCard) 1 else 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                item.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 13.sp,
                color = ObsidianPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val delta = item.deltaPercent
        if (item.trend.isNotEmpty()) {
            TrendLine(item.trend, if (delta == null) ObsidianPalette.TextMuted else gainColor(delta), Modifier.size(48.dp, 26.dp))
        }
        Column(Modifier.widthIn(min = 76.dp), horizontalAlignment = Alignment.End) {
            val figures = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
            val priced = item.entry.totalMarketValueCents > 0L || owned.privacy
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (priced && !owned.privacy) ConfidenceMark(item.confidence)
                Text(
                    if (priced) owned.money(item.entry.totalMarketValueCents) else stringResource(R.string.no_quote_short),
                    style = figures,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (priced) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                    maxLines = 1
                )
            }
            delta?.let { Text(formatPercent(it), style = figures, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = gainColor(it), maxLines = 1) }
        }
    }
}

// ---------- Vitrine : un mur de cartes ----------

private enum class WallFilter(val labelRes: Int) {
    ALL(R.string.filter_all_items), GRADED(R.string.allocation_graded), SEALED(R.string.hub_sealed);

    fun keeps(item: OwnedItem): Boolean = when (this) {
        ALL -> true
        GRADED -> item.isGraded
        SEALED -> !item.isCard
    }
}

@Composable
private fun ShowcaseWall(owned: OwnedCollection, onRemove: (OwnedItem) -> Unit, modifier: Modifier) {
    var filter by rememberSaveable { mutableStateOf(WallFilter.ALL) }
    var large by rememberSaveable { mutableStateOf(false) }
    val filters = WallFilter.entries.filter { f -> owned.items.any(f::keeps) }
    val active = filter.takeIf { it in filters } ?: WallFilter.ALL
    val shown = remember(owned.items, active) { owned.items.filter(active::keeps) }
    val columns = if (large) 2 else 3
    val gap = 8.dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
        modifier = modifier
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                // Sans filtre à proposer, le tri prend leur place : une ligne au lieu de deux.
                val filterable = filters.size > 1
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (filterable) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                            filters.forEach { f -> WallChip(stringResource(f.labelRes), f == active) { filter = f } }
                        }
                    } else {
                        Box(Modifier.weight(1f)) { SortMenu(owned.sort, owned.onSort) }
                    }
                    TextButton(onClick = { large = !large }) {
                        Text(
                            stringResource(if (large) R.string.view_smaller else R.string.view_larger),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                    }
                }
                if (filterable) SortMenu(owned.sort, owned.onSort)
            }
        }
        // La première carte vaut quatre cases ; en trois colonnes, deux petites la bordent.
        val lead = if (large || shown.size < 3) 1 else 3
        item(span = { GridItemSpan(maxLineSpan) }, key = "lead") {
            if (lead == 1) {
                WallCard(shown.first(), owned, onRemove, Modifier.fillMaxWidth(), big = true)
            } else {
                BoxWithConstraints {
                    val small = (maxWidth - gap * 2) / 3
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        WallCard(shown[0], owned, onRemove, Modifier.width(small * 2 + gap), big = true)
                        Column(verticalArrangement = Arrangement.spacedBy(gap * CARD_RATIO)) {
                            WallCard(shown[1], owned, onRemove, Modifier.width(small))
                            WallCard(shown[2], owned, onRemove, Modifier.width(small))
                        }
                    }
                }
            }
        }
        items(shown.drop(lead), key = { it.entry.entryId }) { item -> WallCard(item, owned, onRemove, Modifier.fillMaxWidth()) }
    }
}

@Composable
internal fun WallChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(48.dp)
            .selectable(selected = active, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(50))
            .background(if (active) ObsidianPalette.Accent else Color.Transparent)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextPrimary,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WallCard(item: OwnedItem, owned: OwnedCollection, onRemove: (OwnedItem) -> Unit, modifier: Modifier, big: Boolean = false) {
    Box(
        modifier
            .aspectRatio(1f / CARD_RATIO)
            .clip(RoundedCornerShape(if (big) 12.dp else 7.dp))
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.remove),
                onLongClick = { onRemove(item) },
                onClick = { owned.onOpen(item) }
            )
            .semantics(mergeDescendants = true) {}
    ) {
        CardArtworkImage(
            imageUrl = item.imageUrl,
            cardName = item.title,
            cardNumber = item.number,
            thumbnail = !big,
            product = !item.isCard,
            // Un produit garde sa forme, sur un fond qui l'aligne avec les cartes du mur.
            modifier = if (item.isCard) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().background(ObsidianPalette.SurfaceElevated).padding(if (big) 16.dp else 8.dp)
        )
        if (!owned.privacy && item.entry.totalMarketValueCents > 0L) {
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(ObsidianPalette.Accent)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    formatGalleryPrice(item.entry.totalMarketValueCents, owned.currency),
                    fontSize = if (big) 20.sp else 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.OnAccent,
                    maxLines = 1
                )
                ConfidenceMark(item.confidence, ObsidianPalette.OnAccent, if (big) 14.dp else 10.dp)
            }
        }
    }
}

// ---------- Vitrine et Classeur : une étagère ----------

@Composable
private fun Shelf(owned: OwnedCollection, onOpenBinder: (SetBinder) -> Unit, onOpenLoose: (Boolean) -> Unit, modifier: Modifier) {
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = owned.binders.firstOrNull { it.set.id == chosenId } ?: owned.binders.firstOrNull()
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        if (chosen != null) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                val gap = 6.dp
                val count = owned.binders.size
                val even = (maxWidth - 40.dp - gap * (count - 1)) / count
                Row(
                    Modifier.height(306.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.Bottom
                ) {
                    owned.binders.forEachIndexed { i, binder ->
                        Spine(binder, binder == chosen, i, even.coerceIn(68.dp, 80.dp)) { chosenId = binder.set.id }
                    }
                }
            }
            // La planche.
            Box(
                Modifier.fillMaxWidth().height(14.dp)
                    .background(if (ObsidianPalette.isDark) ObsidianPalette.Border else ObsidianPalette.TextPrimary)
            )
            ChosenBinder(chosen, owned, onOpenBinder, Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))
        }
        val graded = owned.items.filter { it.isGraded }
        val sealed = owned.items.filter { !it.isCard }
        if (graded.isNotEmpty() || sealed.isNotEmpty()) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp)) {
                Text(
                    stringResource(R.string.outside_binders),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary,
                    modifier = Modifier.semantics { heading() }
                )
                if (graded.isNotEmpty()) LooseRow(R.string.allocation_graded, graded, owned) { onOpenLoose(false) }
                if (sealed.isNotEmpty()) LooseRow(R.string.hub_sealed, sealed, owned) { onOpenLoose(true) }
            }
        }
    }
}

private val SpineHeights = listOf(290, 274, 282, 266, 278)

@Composable
private fun Spine(binder: SetBinder, active: Boolean, index: Int, width: Dp, onSelect: () -> Unit) {
    val label = stringResource(R.string.binder_a11y, binder.set.name, binder.percent)
    // Les classeurs des grosses extensions sont plus épais.
    val thickness = (0.86f + binder.total / 900f).coerceIn(0.86f, 1.2f)
    val (fill, pale) = binder.color.fill to binder.color.pale
    val level = binder.progress.coerceIn(0.02f, 1f)
    Box(
        Modifier
            .width(width * thickness)
            .height(if (active) 302.dp else SpineHeights[index % SpineHeights.size].dp)
            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
            .drawBehind {
                drawRect(pale)
                val filled = size.height * level
                drawRect(fill, Offset(0f, size.height - filled), Size(size.width, filled))
            }
            .selectable(selected = active, role = Role.Tab, onClick = onSelect)
            .semantics(mergeDescendants = true) { contentDescription = label }
    ) {
        Column(Modifier.fillMaxSize().padding(bottom = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SpineLogo(binder.set, width * thickness - 8.dp)
            Box(Modifier.weight(1f).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                Text(
                    shortSetName(binder.set.name, max = 15),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = PaperInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.uprightSpine().clip(RoundedCornerShape(5.dp)).background(Paper).padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        Text(
            stringResource(R.string.in_progress_percent, binder.percent),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = PaperInk,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Paper)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** Logo de l'extension, droit, en haut de la tranche. Rien sans logo ou sans réseau : le nom suffit. */
@Composable
private fun SpineLogo(set: FfiCardSet, room: Dp) {
    var url by remember(set.logoUrl) { mutableStateOf(set.logoUrl) }
    // Largeur sur hauteur du logo, une fois chargé.
    var ratio by remember(set.logoUrl) { mutableStateOf<Float?>(null) }
    val address = url ?: return
    val shape = ratio ?: 1f
    val tall = minOf(SpineLogoHeight - 6.dp, (room - 6.dp) / shape)
    Box(Modifier.padding(top = 8.dp).height(SpineLogoHeight), contentAlignment = Alignment.TopCenter) {
        AsyncImage(
            // Taille demandée d'emblée : celle de l'étiquette n'est connue qu'une fois le logo reçu.
            model = ImageRequest.Builder(LocalContext.current).data(address).size(512).build(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            onSuccess = { ratio = it.painter.intrinsicSize.run { if (isSpecified && height > 0f) width / height else 3f } },
            onError = { url = if ("/fr/" in address) address.replace("/fr/", "/en/") else null },
            modifier = Modifier
                .alpha(if (ratio == null) 0f else 1f)
                .clip(RoundedCornerShape(5.dp))
                .background(Paper)
                .padding(3.dp)
                .size(tall * shape, tall)
        )
    }
}

private val SpineLogoHeight = 46.dp

/** Étiquettes de papier : les mêmes en clair et en sombre. */
private val Paper = Color(0xFFFBFCFD)
private val PaperInk = Color(0xFF1D2A44)

/** En dessous de ce prix, une carte manquante est « facile » à ajouter. */
private const val CHEAP_CARD_CENTS = 100L

@Composable
private fun ChosenBinder(binder: SetBinder, owned: OwnedCollection, onOpen: (SetBinder) -> Unit, modifier: Modifier) {
    val cheap by produceState<Int?>(null, binder.set.id, owned.revision) {
        value = onEngine {
            runCatching {
                owned.engine.getBinderGrid(binder.set.id).count { slot ->
                    slot.ownedQuantity == 0u && (slot.marketPriceEurCents ?: 0L) in 1L until CHEAP_CARD_CENTS
                }
            }.getOrNull()
        }
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(ObsidianPalette.Surface).padding(18.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    binder.set.name,
                    style = when (ObsidianPalette.style) {
                        AppStyle.VITRINE -> TextStyle(fontFamily = VitrineDisplayFont, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, lineHeight = 32.sp)
                        else -> MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                    },
                    color = ObsidianPalette.TextPrimary
                )
                Text(
                    stringResource(R.string.cards_out_of, binder.owned, binder.total),
                    style = MaterialTheme.typography.bodyLarge,
                    color = ObsidianPalette.TextPrimary
                )
            }
            Text(
                owned.money(binder.valueCents),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                color = ObsidianPalette.TextPrimary,
                maxLines = 1
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(4) { i ->
                val item = binder.topItems.getOrNull(i)
                Box(Modifier.weight(1f).aspectRatio(1f / CARD_RATIO).clip(RoundedCornerShape(5.dp)).background(ObsidianPalette.SurfaceElevated)) {
                    if (item != null) {
                        CardArtworkImage(
                            imageUrl = item.imageUrl,
                            cardName = item.name,
                            cardNumber = item.number,
                            modifier = Modifier.fillMaxSize().clickable { owned.onOpen(item) }
                        )
                    }
                }
            }
        }
        val easy = cheap ?: 0
        Text(
            text = when {
                binder.missing == 0 -> stringResource(R.string.binder_complete)
                easy == 0 -> pluralStringResource(R.plurals.binder_missing, binder.missing, binder.missing)
                else -> pluralStringResource(R.plurals.binder_missing_cheap, binder.missing, binder.missing, easy)
            },
            style = MaterialTheme.typography.bodyLarge,
            color = ObsidianPalette.TextPrimary,
            modifier = Modifier.padding(top = 14.dp)
        )
        Button(
            onClick = { onOpen(binder) },
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(50.dp)
        ) {
            Text(stringResource(R.string.open_binder), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun LooseRow(labelRes: Int, items: List<OwnedItem>, owned: OwnedCollection, onClick: () -> Unit) {
    val line = ObsidianPalette.Border
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyLarge, color = ObsidianPalette.TextPrimary, modifier = Modifier.weight(1f))
        Text(
            owned.money(items.sumOf { it.entry.totalMarketValueCents }),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            color = ObsidianPalette.TextPrimary
        )
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = ObsidianPalette.TextMuted)
    }
}

/** Gradées ou scellés, hors classeur : la liste, avec un retour vers l'étagère. */
@Composable
internal fun LooseItems(owned: OwnedCollection, sealed: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var toRemove by remember { mutableStateOf<OwnedItem?>(null) }
    Column(modifier) {
        BackTitle(stringResource(if (sealed) R.string.hub_sealed else R.string.allocation_graded), onBack)
        OwnedList(owned, owned.items.filter { if (sealed) !it.isCard else it.isGraded }, { toRemove = it }, Modifier.weight(1f))
    }
    toRemove?.let { RemoveItemDialog(it, onConfirm = { owned.onRemove(it) }, onDismiss = { toRemove = null }) }
}

/** Un classeur ouvert, page par page ; les intercalaires passent à un autre. */
@Composable
internal fun OpenBinder(
    owned: OwnedCollection,
    setId: String,
    onSelect: (SetBinder) -> Unit,
    onOpenCard: (String) -> Unit,
    onAllCards: (SetBinder) -> Unit,
    onChanged: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val binder = owned.binders.firstOrNull { it.set.id == setId }
    // Dernière carte retirée : le classeur n'existe plus.
    LaunchedEffect(binder == null) { if (binder == null) onBack() }
    if (binder == null) return
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        BackTitle(binder.set.name, onBack)
        BinderSpread(
            engine = owned.engine,
            binders = owned.binders,
            selected = binder,
            revision = owned.revision,
            onSelect = onSelect,
            onOpenCard = onOpenCard,
            onWishlistChanged = onChanged,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        OutlinedButton(
            onClick = { onAllCards(binder) },
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, ObsidianPalette.Accent),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ObsidianPalette.TextPrimary),
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp).height(50.dp)
        ) {
            Text(stringResource(R.string.see_all_cards), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun BackTitle(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 20.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), tint = ObsidianPalette.TextPrimary)
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() }
        )
    }
}
