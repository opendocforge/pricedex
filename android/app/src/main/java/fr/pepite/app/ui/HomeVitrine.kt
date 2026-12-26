package fr.pepite.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.VitrineDisplayFont
import kotlinx.coroutines.launch

/** Accueil « Vitrine » : une carte en grand, son prix géant derrière, et l'app dans sa couleur. */
@Composable
internal fun VitrineHome(data: HomeData, actions: HomeActions) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Le premier écran est la vitrine entière ; le reste de l'accueil vient en dessous.
        val showcase = maxOf(maxHeight, 560.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().height(showcase)) {
                HomeHeader(actions, data.alerts.size)
                TotalLine(data, actions.onTogglePrivacy)
                if (data.items.isEmpty()) {
                    Box(Modifier.weight(1f).padding(24.dp), contentAlignment = Alignment.Center) { EmptyCollection(actions.onSearch, actions.onImport) }
                } else {
                    Showcase(data, actions, Modifier.weight(1f))
                }
                if (data.history.isNotEmpty()) {
                    Box(Modifier.fillMaxWidth().height(104.dp)) {
                        ValueCurve(
                            points = data.history,
                            description = data.curveDescription(),
                            lineColor = Color.White,
                            fillAlpha = 0.14f,
                            bottomInset = 38.dp,
                            modifier = Modifier.fillMaxSize()
                        )
                        Text(
                            data.changeText(),
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .clickable(onClickLabel = stringResource(R.string.change_period)) { actions.onRange(data.range.next()) }
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                    }
                }
            }
            HomeNotices(data, actions, Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))
            HomeFooter(data, actions, Modifier.padding(horizontal = 20.dp, vertical = 24.dp))
        }
    }
}

@Composable
private fun TotalLine(data: HomeData, onTogglePrivacy: () -> Unit) {
    val whole = stringResource(R.string.total_in_collection, data.total)
    Text(
        text = buildAnnotatedString {
            append(whole.substringBefore(data.total))
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(data.total) }
            append(whole.substringAfter(data.total))
        },
        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontFeatureSettings = "tnum"),
        color = Color.White,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.privacy_mode), onClick = onTogglePrivacy)
            .padding(vertical = 6.dp)
    )
}

@Composable
private fun Showcase(data: HomeData, actions: HomeActions, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = data.items
    val pager = rememberPagerState { items.size }
    val current = items[pager.currentPage.coerceIn(items.indices)]

    // La couleur de la carte en vue, puis celles de ses voisines pour qu'elles soient prêtes.
    LaunchedEffect(current.imageUrl) {
        CardTones.load(context, current.imageUrl)?.let { ObsidianPalette.showHomeTone(context, it) }
        listOf(pager.currentPage + 1, pager.currentPage - 1).forEach { CardTones.load(context, items.getOrNull(it)?.imageUrl) }
    }

    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(
                state = pager,
                key = { items[it].entry.entryId },
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = items[page]
                val price = if (data.privacy) "•••" else formatGalleryPrice(item.entry.totalMarketValueCents, data.currency)
                val offset = { (pager.currentPage - page) + pager.currentPageOffsetFraction }
                if (item.isCard) {
                    ShowcasePage(item, price, leansLeft = page % 2 == 0, offset = offset, onOpen = { actions.onOpenItem(item) })
                } else {
                    ShelfPage(item, price, slide = offset, onOpen = { actions.onOpenItem(item) })
                }
            }
            // Pour qui ne balaie pas (lecteur d'écran, tremblements) : deux flèches.
            ArrowButton(true, pager.currentPage > 0, Modifier.align(Alignment.CenterStart)) {
                scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
            }
            ArrowButton(false, pager.currentPage < items.lastIndex, Modifier.align(Alignment.CenterEnd)) {
                scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            }
        }
        // Le nom d'un scellé est long : deux lignes, réservées d'avance pour que la vitrine ne bouge pas en balayant.
        val titleHeight = with(LocalDensity.current) { (if (items.all { it.isCard }) 30.sp else 52.sp).toDp() }
        Box(Modifier.fillMaxWidth().height(titleHeight).padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
            Text(
                current.title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = if (current.isCard) 26.sp else 21.sp,
                    lineHeight = if (current.isCard) 30.sp else 25.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = if (current.isCard) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
        }
        Text(
            showcaseLine(current, data),
            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
            color = ObsidianPalette.TextSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 8.dp)
        )
    }
}

/** « 406,23 €, +12,4 % en 7 jours », ou le prix et l'extension sans variation relevée. */
@Composable
private fun showcaseLine(item: OwnedItem, data: HomeData): String {
    val price = formatMoney(item.entry.totalMarketValueCents, data.currency, data.privacy)
    val span = item.change?.spanDays?.toInt() ?: 0
    val change = item.deltaPercent?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.percent_over_days, span, formatPercent(it), span) }
    return listOfNotNull(
        if (item.entry.totalMarketValueCents > 0L || data.privacy) price else stringResource(R.string.no_quote_short),
        change ?: item.subtitle.ifBlank { null }
    ).joinToString(", ")
}

@Composable
private fun ArrowButton(back: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.padding(horizontal = 4.dp).size(48.dp)) {
        Icon(
            if (back) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            stringResource(if (back) R.string.previous_card else R.string.next_card),
            tint = if (enabled) Color.White else Color.White.copy(alpha = 0.3f),
            modifier = Modifier.size(30.dp)
        )
    }
}

@Composable
private fun ShowcasePage(item: OwnedItem, price: String, leansLeft: Boolean, offset: () -> Float, onOpen: () -> Unit) {
    val tone = CardTones[item.imageUrl] ?: ObsidianPalette.tone
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cardHeight = min(maxHeight * 0.72f, maxWidth * 0.66f * CARD_RATIO)
        GiantPrice(
            text = price,
            color = tone.glow(ObsidianPalette.darkMode),
            maxHeight = maxHeight * 0.46f,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .graphicsLayer { slidePrice(offset()) }
        )
        CardArtworkImage(
            imageUrl = item.imageUrl,
            cardName = item.name,
            cardNumber = item.number,
            thumbnail = false,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp)
                .size(cardHeight / CARD_RATIO, cardHeight)
                .graphicsLayer { rotationZ = if (leansLeft) -4f else 3f }
                .shadow(22.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpen)
        )
    }
}

/** Le prix glisse moins vite que l'objet : il reste derrière lui. */
internal fun GraphicsLayerScope.slidePrice(offset: Float) {
    translationX = offset * size.width * 0.35f
    alpha = (1f - kotlin.math.abs(offset)).coerceIn(0f, 1f)
}

internal const val CARD_RATIO = 88f / 63f

/** Prix géant derrière la carte, ajusté à la largeur ; le même prix est écrit en dessous. */
@Composable
internal fun GiantPrice(text: String, color: Color, maxHeight: Dp, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val size = remember(text, maxWidth, maxHeight, density) {
            val reference = 100f
            val measured = measurer.measure(text, giantStyle(with(density) { reference.toSp() }), softWrap = false, maxLines = 1)
            val byWidth = reference * with(density) { (maxWidth - 24.dp).toPx() } / measured.size.width.coerceAtLeast(1)
            val byHeight = with(density) { maxHeight.toPx() }
            with(density) { minOf(byWidth, byHeight).toSp() }
        }
        Text(
            text,
            style = giantStyle(size),
            color = color,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {}
        )
    }
}

private fun giantStyle(size: androidx.compose.ui.unit.TextUnit) =
    TextStyle(fontFamily = VitrineDisplayFont, fontWeight = FontWeight.ExtraBold, fontSize = size, lineHeight = size)
