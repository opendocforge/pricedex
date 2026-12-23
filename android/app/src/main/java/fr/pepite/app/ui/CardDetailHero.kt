package fr.pepite.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.DividerColor
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.VitrineDisplayFont
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiPriceChart

// Le haut de la fiche carte dans les trois styles : la carte, son prix, sa place.

/** Où la carte se range dans le classeur de son extension (page et case comptées à partir de 1). */
@Immutable
internal data class BinderPlace(val page: Int, val pocket: Int, val color: DividerColor?)

/** Variation de la cote entre deux jours relevés. */
@Immutable
internal data class RecentChange(val cents: Long, val percent: Double, val days: Int)

/** Où se situe la cote entre le prix le plus bas en vente et le plus haut relevé. */
@Immutable
internal data class PriceRange(val lowCents: Long, val highCents: Long, val priceCents: Long) {
    val fraction: Float get() = ((priceCents - lowCents).toFloat() / (highCents - lowCents)).coerceIn(0f, 1f)
}

/** Ce que le haut de la fiche montre, quel que soit le style. */
@Immutable
internal data class CardPage(
    val detail: FfiCardDetail,
    val setName: String?,
    val recent: RecentChange?,
    val range: PriceRange?,
    val place: BinderPlace?
) {
    val priceCents: Long? get() = detail.card.marketPriceEurCents?.takeIf { it > 0L }
    val numberLine: String get() = listOfNotNull(detail.card.number, detail.card.illustrator).filter { it.isNotBlank() }.joinToString(", ")
    val rarity: String? get() = detail.card.rarity.takeIf { rarityTier(it) != RarityTier.UNKNOWN }
}

/** Variation sur [days] jours, seulement entre des cotes relevées (pas les moyennes d'amorce). */
internal fun recentChange(chart: FfiPriceChart?, days: Int = 7): RecentChange? {
    val points = chart?.points.orEmpty().filter { !it.estimated && (it.priceCents ?: 0L) > 0L }.sortedBy { it.epochDay }
    val last = points.lastOrNull() ?: return null
    val from = points.lastOrNull { it.epochDay <= last.epochDay - days } ?: points.first()
    val span = (last.epochDay - from.epochDay).toInt()
    if (span <= 0) return null
    val delta = last.priceCents!! - from.priceCents!!
    return RecentChange(delta, delta * 100.0 / from.priceCents!!, span)
}

/** `null` tant qu'il n'y a pas deux jours relevés, ou si la cote passe sous le prix le plus bas. */
internal fun priceRange(chart: FfiPriceChart?, priceCents: Long?, floorCents: Long?): PriceRange? {
    val prices = chart?.points.orEmpty().filter { !it.estimated }.mapNotNull { it.priceCents }.filter { it > 0L }
    if (priceCents == null || floorCents == null || floorCents <= 0L || prices.size < 2) return null
    val high = maxOf(prices.max(), priceCents)
    return if (floorCents <= priceCents && high > floorCents) PriceRange(floorCents, high, priceCents) else null
}

@Composable
private fun CardName(name: String, size: TextUnit, weight: FontWeight, spacing: TextUnit = 0.sp, lines: Int = 2) {
    Text(
        name,
        style = MaterialTheme.typography.headlineSmall.copy(fontSize = size, lineHeight = size * 1.16f, fontWeight = weight, letterSpacing = spacing),
        color = ObsidianPalette.TextPrimary,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() }
    )
}

/** La cote, réduite si elle est trop longue ; un tiret sans cote (la raison est écrite plus bas). */
@Composable
private fun Price(cents: Long?, style: TextStyle, smallest: TextUnit, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    Text(
        cents?.let { formatCents(it) } ?: "—",
        style = style.copy(fontFeatureSettings = "tnum", textAlign = align, color = if (cents == null) ObsidianPalette.TextMuted else ObsidianPalette.TextPrimary),
        autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = style.fontSize, stepSize = 1.sp),
        maxLines = 1,
        softWrap = false,
        modifier = modifier
    )
}

/** Le choix de la langue montrée, que chaque style place à sa façon. */
internal typealias LanguageBar = @Composable (Modifier, Alignment.Horizontal) -> Unit

/** Bourse : la carte à gauche, tout ce qui s'écrit à droite. */
@Composable
internal fun BourseHero(page: CardPage, languages: LanguageBar, onZoom: () -> Unit) {
    val card = page.detail.card
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        CardArtworkImage(
            imageUrl = card.imageUrl,
            cardName = card.name,
            cardNumber = card.number,
            thumbnail = false,
            modifier = Modifier
                .width(152.dp)
                .aspectRatio(1f / CARD_RATIO)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.zoom_card), onClick = onZoom)
        )
        Column(Modifier.weight(1f)) {
            CardName(card.name, 26.sp, FontWeight.SemiBold, (-0.7).sp, lines = 3)
            Text(
                listOfNotNull(page.setName, page.numberLine, page.rarity).filter { it.isNotBlank() }.joinToString("\n"),
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianPalette.TextSecondary,
                modifier = Modifier.padding(top = 6.dp)
            )
            Price(
                page.priceCents,
                MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-1.2).sp, fontWeight = FontWeight.SemiBold),
                smallest = 20.sp,
                modifier = Modifier.padding(top = 12.dp)
            )
            ConfidenceLine(card.priceConfidence)
            page.recent?.let {
                Text(
                    pluralStringResource(R.plurals.percent_over_days, it.days, formatGain(it.cents, "EUR"), it.days),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    color = gainColor(it.cents)
                )
            }
        }
    }
    languages(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp), Alignment.Start)
}

/** Vitrine : la carte en grand, qui suit l'inclinaison du téléphone, et un prix d'affiche. */
@Composable
internal fun VitrineHero(page: CardPage, languages: LanguageBar, onZoom: () -> Unit) {
    val card = page.detail.card
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), contentAlignment = Alignment.Center) {
            HoloTiltCardImage(
                imageUrl = card.imageUrl,
                contentDescription = card.name,
                cardNumber = card.number,
                gilded = rarityTier(card.rarity) == RarityTier.TOP,
                onClick = onZoom
            )
        }
        languages(Modifier.padding(bottom = 8.dp), Alignment.CenterHorizontally)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(Modifier.weight(1f)) {
                CardName(card.name, 26.sp, FontWeight.Bold)
                Text(
                    listOfNotNull(page.setName, page.numberLine, page.rarity).filter { it.isNotBlank() }.joinToString("\n"),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp),
                    color = ObsidianPalette.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Price(
                page.priceCents,
                TextStyle(fontFamily = VitrineDisplayFont, fontWeight = FontWeight.ExtraBold, fontSize = 62.sp, lineHeight = 56.sp),
                smallest = 34.sp,
                align = TextAlign.End,
                modifier = Modifier.widthIn(max = 200.dp)
            )
        }
        ConfidenceLine(card.priceConfidence, Modifier.align(Alignment.End).padding(end = 20.dp, top = 6.dp))
        page.range?.let { PriceRangeBar(it, Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp)) }
    }
}

@Composable
private fun PriceRangeBar(range: PriceRange, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.price_range_a11y, formatCents(range.priceCents), formatCents(range.lowCents), formatCents(range.highCents))
    val ink = ObsidianPalette.TextPrimary
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = label }) {
        Box(
            Modifier.fillMaxWidth().height(24.dp).drawBehind {
                val bar = Size(size.width, 6.dp.toPx())
                val top = (size.height - bar.height) / 2
                val radius = 11.dp.toPx()
                val x = radius + (size.width - 2 * radius) * range.fraction
                drawRoundRect(ink.copy(alpha = 0.3f), Offset(0f, top), bar, CornerRadius(bar.height / 2))
                drawRoundRect(ink, Offset(0f, top), Size(x, bar.height), CornerRadius(bar.height / 2))
                drawCircle(ink, radius, Offset(x, size.height / 2))
            }
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
            Text(stringResource(R.string.lowest_on_sale, formatCents(range.lowCents)), style = style, color = ink, maxLines = 1)
            Text(stringResource(R.string.highest_recorded, formatCents(range.highCents)), style = style, color = ink, maxLines = 1)
        }
    }
}

/** Classeur : la carte sort de sa pochette ; en dessous, sa page et sa case. */
@Composable
internal fun ClasseurHero(page: CardPage, languages: LanguageBar, onZoom: () -> Unit) {
    val card = page.detail.card
    val sheet = ObsidianPalette.Surface
    // En sombre, la feuille et le fond se ressemblent : le bord de la pochette prend la teinte des filets.
    val edge = if (ObsidianPalette.isDark) ObsidianPalette.Border else sheet
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(322.dp).clipToBounds()) {
            CardArtworkImage(
                imageUrl = card.imageUrl,
                cardName = card.name,
                cardNumber = card.number,
                thumbnail = false,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 4.dp)
                    .requiredSize(236.dp, 236.dp * CARD_RATIO)
                    .shadow(6.dp, RoundedCornerShape(11.dp))
                    .clip(RoundedCornerShape(11.dp))
                    .clickable(onClickLabel = stringResource(R.string.zoom_card), onClick = onZoom)
            )
            // Le plastique de la pochette, ouvert en haut, fermé par le bord de la feuille.
            Box(
                Modifier.align(Alignment.BottomCenter).width(276.dp).height(76.dp).drawBehind {
                    val corner = CornerRadius(10.dp.toPx())
                    val tall = Size(size.width, size.height + 20.dp.toPx())
                    val stroke = 2.dp.toPx()
                    drawRoundRect(sheet.copy(alpha = 0.42f), size = tall, cornerRadius = corner)
                    drawRoundRect(
                        edge.copy(alpha = 0.95f),
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(tall.width - stroke, tall.height),
                        cornerRadius = corner,
                        style = Stroke(stroke)
                    )
                }
            )
        }
        Column(Modifier.fillMaxWidth().background(sheet).padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
            languages(Modifier.padding(bottom = 8.dp), Alignment.CenterHorizontally)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    CardName(card.name, 28.sp, FontWeight.Bold)
                    Text(
                        listOfNotNull(page.rarity, page.numberLine).filter { it.isNotBlank() }.joinToString("\n"),
                        style = MaterialTheme.typography.bodyLarge,
                        color = ObsidianPalette.TextPrimary
                    )
                }
                Column(Modifier.widthIn(max = 190.dp), horizontalAlignment = Alignment.End) {
                    Price(
                        page.priceCents,
                        MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold),
                        smallest = 18.sp,
                        align = TextAlign.End
                    )
                    ConfidenceLine(card.priceConfidence)
                    page.recent?.let {
                        Text(
                            pluralStringResource(R.plurals.percent_over_days, it.days, formatPercent(it.percent), it.days),
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                            color = gainColor(it.cents),
                            maxLines = 1
                        )
                    }
                }
            }
            page.place?.let { PlaceStrip(it, page.setName.orEmpty(), Modifier.padding(top = 14.dp)) }
        }
    }
}

@Composable
private fun PlaceStrip(place: BinderPlace, setName: String, modifier: Modifier = Modifier) {
    // Sans classeur commencé pour cette extension, pas de couleur : la bande reste neutre.
    val fill = place.color?.fill ?: ObsidianPalette.SurfaceElevated
    val ink = place.color?.onFill ?: ObsidianPalette.TextPrimary
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Place, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        Column {
            val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 22.sp)
            Text(stringResource(R.string.binder_named, setName), style = style.copy(fontWeight = FontWeight.Bold), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.page_and_pocket, place.page, place.pocket), style = style, color = ink)
        }
    }
}
