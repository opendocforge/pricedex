package fr.pepite.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiBinderSlot
import uniffi.pricedex_ffi.PriceDexEngine

/** Texte couché, comme sur un dos de classeur (lecture de haut en bas). */
internal fun Modifier.uprightSpine(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(
        constraints.copy(minWidth = 0, maxWidth = constraints.maxHeight, minHeight = 0, maxHeight = constraints.maxWidth)
    )
    layout(placeable.height, placeable.width) {
        placeable.place((placeable.height - placeable.width) / 2, (placeable.width - placeable.height) / 2)
    }
}.rotate(90f)

/**
 * Une page de classeur : neuf cases, les anneaux à gauche, les intercalaires des autres classeurs
 * à droite. Toucher une case vide souhaite la carte (ou l'enlève des souhaits) ; un appui long
 * ouvre sa fiche.
 */
@Composable
internal fun BinderSpread(
    engine: PriceDexEngine,
    binders: List<SetBinder>,
    selected: SetBinder,
    revision: Int,
    onSelect: (SetBinder) -> Unit,
    onOpenCard: (String) -> Unit,
    onWishlistChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val setId = selected.set.id
    var pages by remember(setId) { mutableStateOf<BinderPages?>(null) }
    var pageIndex by remember(setId) { mutableIntStateOf(-1) }
    var wished by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(setId, revision) {
        val loaded = onEngine { runCatching { engine.getBinderGrid(setId) }.getOrDefault(emptyList()) }.let(::BinderPages)
        wished = onEngine { runCatching { engine.listWishlist().map { it.card.id }.toSet() }.getOrDefault(emptySet()) }
        pages = loaded
        if (pageIndex < 0 || pageIndex >= loaded.count) pageIndex = loaded.fullest()
    }
    fun toggleWish(slot: FfiBinderSlot) {
        val language = defaultAddLanguage(context, setId)
        scope.launch {
            runCatching { onEngine { engine.toggleWishlist(slot.cardId, language, slot.marketPriceEurCents?.takeIf { it > 0L }) } }
                .onSuccess { added ->
                    wished = if (added) wished + slot.cardId else wished - slot.cardId
                    onWishlistChanged()
                }
        }
    }
    val book = pages
    val page = pageIndex.coerceAtLeast(0)
    fun turn(by: Int) {
        // Lit la page du moment : le geste garde cette fonction d'une page à l'autre.
        val count = book?.count ?: return
        pageIndex = (pageIndex.coerceAtLeast(0) + by).coerceIn(0, (count - 1).coerceAtLeast(0))
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.align(Alignment.TopEnd).padding(top = 18.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Cinq intercalaires au plus, le classeur ouvert toujours parmi eux ; l'étagère montre le reste.
                val shown = binders.take(TABS).let { if (selected in it || binders.isEmpty()) it else it.dropLast(1) + selected }
                shown.forEach { binder -> DividerTab(binder, binder.set.id == setId) { onSelect(binder) } }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(end = 40.dp)
                    .shadow(8.dp, PAGE_SHAPE)
                    .clip(PAGE_SHAPE)
                    .background(ObsidianPalette.Surface)
                    .pointerInput(setId, book?.count) {
                        // Tourner la page d'un glissé ; les flèches font la même chose.
                        var travel = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { travel = 0f },
                            onDragEnd = {
                                if (travel < -40.dp.toPx()) turn(1) else if (travel > 40.dp.toPx()) turn(-1)
                            }
                        ) { change, amount ->
                            change.consume()
                            travel += amount
                        }
                    }
            ) {
                Row(Modifier.padding(top = 12.dp, end = 12.dp)) {
                    Rings()
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val slots = book?.page(page).orEmpty()
                        repeat(3) { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                repeat(3) { col ->
                                    Pocket(
                                        slot = slots.getOrNull(row * 3 + col),
                                        wished = slots.getOrNull(row * 3 + col)?.cardId in wished,
                                        onOpen = onOpenCard,
                                        onToggleWish = ::toggleWish,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
                PageFooter(selected, page, book?.count ?: 0) { turn(it) }
            }
        }
        val missing = book?.missing(page)
        if (missing != null) {
            Text(
                text = when {
                    missing.cards == 0 -> stringResource(R.string.page_complete)
                    missing.cents <= 0L -> pluralStringResource(R.plurals.page_missing_unpriced, missing.cards, missing.cards)
                    else -> pluralStringResource(
                        if (missing.unpriced > 0) R.plurals.page_missing_at_least else R.plurals.page_missing,
                        missing.cards, missing.cards, formatCents(missing.cents)
                    )
                },
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                color = ObsidianPalette.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp)
            )
            if (missing.cards > 0) {
                Text(
                    stringResource(R.string.touch_empty_pocket),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianPalette.TextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }
        }
    }
}

private const val TABS = 5
private val PAGE_SHAPE = RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)

@Composable
private fun Rings() {
    // Trois anneaux, en face des trois rangées.
    Column(Modifier.width(32.dp).padding(start = 8.dp)) {
        repeat(3) {
            Box(Modifier.height(144.dp).width(14.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(ObsidianPalette.Border))
            }
        }
    }
}

@Composable
private fun DividerTab(binder: SetBinder, active: Boolean, onSelect: () -> Unit) {
    val label = stringResource(R.string.binder_a11y, binder.set.name, binder.percent)
    Box(
        Modifier
            .width(if (active) 48.dp else 40.dp)
            .height(84.dp)
            .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
            .background(binder.color.fill)
            .clickable(onClick = onSelect)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                selected = active
            },
        // La page recouvre la moitié gauche de l'intercalaire.
        contentAlignment = Alignment.CenterEnd
    ) {
        Text(
            shortSetName(binder.set.name),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = binder.color.onFill,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 9.dp).uprightSpine()
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Pocket(
    slot: FfiBinderSlot?,
    wished: Boolean,
    onOpen: (String) -> Unit,
    onToggleWish: (FfiBinderSlot) -> Unit,
    modifier: Modifier
) {
    Box(
        modifier.height(136.dp).clip(RoundedCornerShape(6.dp)).background(ObsidianPalette.SurfaceElevated),
        contentAlignment = Alignment.Center
    ) {
        if (slot == null) return@Box
        if (slot.ownedQuantity > 0u) {
            CardArtworkImage(
                imageUrl = slot.imageUrl,
                cardName = slot.name,
                cardNumber = slot.number,
                modifier = Modifier
                    .padding(4.dp)
                    .aspectRatio(1f / CARD_RATIO)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onOpen(slot.cardId) }
            )
            if (slot.ownedQuantity > 1u) {
                Text(
                    "×${slot.ownedQuantity}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.OnAccent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(ObsidianPalette.Accent)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            return@Box
        }
        val number = slot.number.substringBefore('/')
        val label = if (number.isBlank()) stringResource(R.string.empty_pocket_no_number_a11y, slot.name)
            else stringResource(R.string.empty_pocket_a11y, slot.name, number)
        val state = if (wished) stringResource(R.string.wished) else ""
        val dash = if (wished) ObsidianPalette.Danger else ObsidianPalette.TextMuted.copy(alpha = 0.55f)
        Column(
            Modifier
                .fillMaxSize()
                .padding(4.dp)
                .clip(RoundedCornerShape(5.dp))
                .drawBehind {
                    val stroke = 2.dp.toPx()
                    drawRoundRect(
                        color = dash,
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(5.dp.toPx()),
                        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
                    )
                }
                .combinedClickable(
                    onClickLabel = stringResource(if (wished) R.string.unwish_card else R.string.wish_card),
                    onLongClickLabel = stringResource(R.string.open_card),
                    onLongClick = { onOpen(slot.cardId) },
                    onClick = { onToggleWish(slot) }
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = state
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
        ) {
            // Sans numéro (énergies, anciennes japonaises), le nom désigne la case.
            Text(
                number.ifBlank { slot.name },
                fontSize = if (number.isBlank()) 13.sp else if (number.length > 5) 15.sp else 21.sp,
                fontWeight = FontWeight.Bold,
                color = ObsidianPalette.TextPrimary,
                textAlign = TextAlign.Center,
                maxLines = if (number.isBlank()) 3 else 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                slot.marketPriceEurCents?.takeIf { it > 0L }?.let { formatCents(it) } ?: "—",
                fontSize = 14.sp,
                color = ObsidianPalette.TextPrimary,
                maxLines = 1
            )
            Text(state, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ObsidianPalette.Danger, maxLines = 1)
        }
    }
}

@Composable
private fun PageFooter(binder: SetBinder, page: Int, pageCount: Int, onTurn: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp).height(66.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TurnButton(true, page > 0) { onTurn(-1) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                binder.set.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = ObsidianPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (pageCount > 0) {
                Text(
                    stringResource(R.string.page_of, page + 1, pageCount, binder.owned, binder.total),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 1
                )
            }
        }
        TurnButton(false, page < pageCount - 1) { onTurn(1) }
    }
}

@Composable
private fun TurnButton(back: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            if (back) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            stringResource(if (back) R.string.previous_page else R.string.next_page),
            tint = if (enabled) ObsidianPalette.TextPrimary else ObsidianPalette.TextPrimary.copy(alpha = 0.3f),
            modifier = Modifier.size(28.dp)
        )
    }
}
