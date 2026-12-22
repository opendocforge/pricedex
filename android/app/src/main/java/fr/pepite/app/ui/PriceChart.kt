package fr.pepite.app.ui

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.PriceFeedClient
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiChartPoint
import uniffi.pricedex_ffi.FfiMarketLinks
import uniffi.pricedex_ffi.FfiPriceChart
import uniffi.pricedex_ffi.PriceDexEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.max

/** Fenêtres du graphique : 1 semaine, 1, 3 et 6 mois, 1 an, tout l'historique. */
private enum class ChartRange(@StringRes val label: Int, val days: Int?) {
    WEEK(R.string.chart_range_1w, 7),
    MONTH(R.string.chart_range_1m, 30),
    QUARTER(R.string.chart_range_3m, 91),
    HALF(R.string.chart_range_6m, 182),
    YEAR(R.string.chart_range_1y, 365),
    ALL(R.string.chart_range_max, null)
}

/** Marché tracé : la cote européenne, ou les ventes américaines relevées depuis février 2024. */
private enum class ChartMarket(@StringRes val label: Int) {
    EUROPE(R.string.chart_market_europe),
    US(R.string.chart_market_us)
}

/** Relevés européens à partir desquels la courbe se suffit à elle-même. */
private const val ENOUGH_DAYS = 14

/**
 * Courbe de prix d'une carte ou d'un scellé : la cote du jour (ligne), la moyenne des ventes
 * Cardmarket du jour (points) et le prix le plus bas proposé (tirets, « à partir de »).
 *
 * Les cotes déjà en base s'affichent tout de suite ; l'historique publié chaque jour sur la
 * branche `price-feed` (`history/<extension>.json`) est lu ensuite et complète la courbe, avec les
 * prix américains (`us/<extension>.json`).
 * Les montants sont en euros, comme les cotes Cardmarket.
 */
@Composable
internal fun MarketPriceChart(
    engine: PriceDexEngine,
    itemKind: String,
    catalogId: String,
    modifier: Modifier = Modifier,
    /** Prix payé, tracé en travers de la courbe ; moyenne quand [severalBought]. */
    boughtCents: Long? = null,
    severalBought: Boolean = false,
    /** Marge des textes : la courbe, elle, va d'un bord à l'autre. */
    inset: Dp = 0.dp,
    onChart: (FfiPriceChart) -> Unit = {}
) {
    var chart by remember(itemKind, catalogId) { mutableStateOf<FfiPriceChart?>(null) }
    LaunchedEffect(itemKind, catalogId) {
        suspend fun show(daily: String?, us: String?) {
            runCatching { onEngine { engine.getPriceChart(itemKind, catalogId, daily, us) } }.getOrNull()?.let {
                chart = it
                onChart(it)
            }
        }
        show(null, null)
        val paths = runCatching {
            onEngine { engine.priceHistoryPath(itemKind, catalogId) to engine.usHistoryPath(itemKind, catalogId) }
        }.getOrNull() ?: return@LaunchedEffect
        coroutineScope {
            val us = async { PriceFeedClient.fetchFeedFile(paths.second) }
            val daily = PriceFeedClient.fetchFeedFile(paths.first)
            if (daily != null) show(daily, null)
            us.await()?.let { show(daily, it) }
        }
    }
    val data = chart ?: return
    val boughtLabel = boughtCents?.let { stringResource(if (severalBought) R.string.chart_bought_average else R.string.chart_bought, euros(it)) }
    if (data.usPoints.size < 2) {
        PriceChartBody(data, boughtCents, boughtLabel, inset, modifier)
        return
    }
    var chosen by rememberSaveable(itemKind, catalogId) { mutableStateOf<ChartMarket?>(null) }
    // La cote européenne n'est relevée que depuis peu : l'américaine montre l'évolution en attendant.
    val market = chosen ?: if (data.points.count { !it.estimated } < ENOUGH_DAYS) ChartMarket.US else ChartMarket.EUROPE
    Column(modifier) {
        Row(Modifier.padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChartMarket.entries.forEach { m -> WallChip(stringResource(m.label), market == m) { chosen = m } }
        }
        Spacer(Modifier.height(8.dp))
        if (market == ChartMarket.US) {
            // Un autre marché : ni l'offre la plus basse de Cardmarket, ni le prix payé ici.
            val us = data.copy(points = data.usPoints, lowCents = null, source = "us")
            PriceChartBody(us, null, null, inset, Modifier)
        } else {
            PriceChartBody(data, boughtCents, boughtLabel, inset, Modifier)
        }
    }
}

/** Liens Cardmarket (fiche exacte quand elle est connue, sinon recherche) et TCGplayer. */
@Composable
internal fun rememberMarketLinks(engine: PriceDexEngine, itemKind: String, catalogId: String): FfiMarketLinks? {
    var links by remember(itemKind, catalogId) { mutableStateOf<FfiMarketLinks?>(null) }
    LaunchedEffect(itemKind, catalogId) {
        links = runCatching { onEngine { engine.marketLinks(itemKind, catalogId) } }.getOrNull()
    }
    return links
}

/** Boutons « Cardmarket » et « TCGplayer » sous la courbe. */
@Composable
internal fun MarketLinkButtons(links: FfiMarketLinks?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    fun open(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
    links ?: return
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            onClick = { open(links.cardmarketUrl) },
            shape = RoundedCornerShape(12.dp),
            color = ObsidianPalette.AccentTint,
            modifier = Modifier.weight(1f).height(44.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(if (links.cardmarketExact) R.string.cardmarket_open_product else R.string.cardmarket_search_product),
                    color = ObsidianPalette.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        links.tcgplayerUrl?.let { url ->
            Surface(
                onClick = { open(url) },
                shape = RoundedCornerShape(12.dp),
                color = ObsidianPalette.Surface,
                border = BorderStroke(1.dp, ObsidianPalette.Border),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.tcgplayer_open_product),
                        color = ObsidianPalette.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun PriceChartBody(chart: FfiPriceChart, boughtCents: Long?, boughtLabel: String?, inset: Dp, modifier: Modifier) {
    var range by rememberSaveable { mutableStateOf(ChartRange.ALL) }
    val all = remember(chart) { chart.points.sortedBy { it.epochDay } }
    val lastDay = all.lastOrNull()?.epochDay
    val visible = remember(all, range) {
        val days = range.days
        if (days == null || lastDay == null) all else chartWindow(all, lastDay - days)
    }
    var selected by remember(visible) { mutableStateOf<FfiChartPoint?>(null) }
    val line = visible.filter { it.priceCents != null }
    val first = line.firstOrNull()?.priceCents
    val last = line.lastOrNull()?.priceCents
    val up = first == null || last == null || last >= first
    // La courbe garde l'encre du style ; seule la variation écrite est verte ou rouge.
    val lineColor = ObsidianPalette.TextPrimary
    val changeColor = when {
        line.size < 2 || first == last -> ObsidianPalette.TextPrimary
        up -> ObsidianPalette.Gain
        else -> ObsidianPalette.Danger
    }
    val side = Modifier.padding(horizontal = inset)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Le point touché, sinon la variation sur la période affichée.
        val sel = selected
        Row(
            modifier = side.fillMaxWidth().heightIn(min = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                sel != null -> {
                    Text(
                        text = "${dayLabel(sel.day)} · ${sel.priceCents?.let { euros(it) } ?: "—"}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianPalette.TextPrimary
                    )
                    sel.salesCents?.let {
                        Text(
                            text = stringResource(R.string.chart_sales_value, euros(it)),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextSecondary
                        )
                    }
                    if (sel.estimated) {
                        Text(stringResource(R.string.chart_estimated_short), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                    }
                }
                first != null && last != null && line.size >= 2 -> {
                    val delta = last - first
                    val pct = if (first > 0) delta * 100.0 / first else 0.0
                    Text(
                        text = "${if (delta >= 0) "+" else "−"}${euros(abs(delta))} (${String.format("%+.1f", pct)} %)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = changeColor
                    )
                    Text(
                        text = stringResource(R.string.chart_since, dayLabel(line.first().day)),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                else -> Text(
                    text = stringResource(R.string.chart_building_short),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted
                )
            }
        }

        // TalkBack ne voit pas le dessin : il lit ce résumé à la place.
        val summary = if (first != null && last != null && line.size >= 2) {
            val pct = if (first > 0) (last - first) * 100.0 / first else 0.0
            stringResource(
                R.string.chart_a11y_summary,
                String.format("%+.1f", pct),
                euros(first),
                euros(last),
                dayLabel(line.first().day)
            )
        } else {
            stringResource(R.string.chart_building_short)
        }
        PriceChartCanvas(
            points = visible,
            lowCents = chart.lowCents,
            boughtCents = boughtCents,
            boughtLabel = boughtLabel,
            inset = inset,
            lineColor = lineColor,
            selected = selected,
            onSelect = { selected = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .semantics { contentDescription = summary }
        )

        RangeRow(ChartRange.entries, range, { it.label }, { range = it }, Modifier.padding(horizontal = (inset - 12.dp).coerceAtLeast(0.dp)))

        // Légende : ce que montrent la ligne, les points et les tirets.
        Row(side, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendItem(stringResource(if (chart.source == "us") R.string.chart_legend_us else R.string.chart_legend_trend)) {
                Box(Modifier.width(14.dp).height(2.dp).background(lineColor))
            }
            if (visible.any { it.salesCents != null }) {
                LegendItem(stringResource(R.string.chart_legend_sales)) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(ObsidianPalette.TextSecondary))
                }
            }
            if (chart.lowCents != null) {
                LegendItem(stringResource(R.string.chart_legend_low)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        repeat(3) { Box(Modifier.width(3.dp).height(1.5.dp).background(ObsidianPalette.TextMuted)) }
                    }
                }
            }
        }

        Text(
            text = chartCaption(chart, all),
            style = MaterialTheme.typography.labelSmall,
            color = ObsidianPalette.TextMuted,
            modifier = side
        )
    }
}

/**
 * Points depuis [from]. Les prix américains ne sont relevés qu'une fois par semaine : sans deux points,
 * le relevé d'avant sert de départ.
 */
internal fun chartWindow(all: List<FfiChartPoint>, from: Long): List<FfiChartPoint> {
    val inside = all.filter { it.epochDay >= from }
    if (inside.count { it.priceCents != null } >= 2) return inside
    return listOfNotNull(all.lastOrNull { it.epochDay < from && it.priceCents != null }) + inside
}

@Composable
private fun LegendItem(label: String, swatch: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        swatch()
        Text(label, style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextSecondary)
    }
}

/** Légende écrite : d'où viennent les points et depuis quand la cote est relevée. */
@Composable
private fun chartCaption(chart: FfiPriceChart, points: List<FfiChartPoint>): String {
    val context = LocalContext.current
    val recorded = points.filter { !it.estimated && it.priceCents != null }
    val parts = mutableListOf<String>()
    when (chart.source) {
        "catalog" -> parts += context.getString(R.string.chart_caption_catalog)
        "none" -> parts += context.getString(R.string.chart_caption_none)
        "us", "tcgplayer" -> {
            if (chart.source == "tcgplayer") parts += context.getString(R.string.chart_caption_tcgplayer)
            if (recorded.isNotEmpty()) parts += context.getString(R.string.chart_caption_us, dayLabel(recorded.first().day))
        }
        else -> {
            parts += if (recorded.size < 2) {
                context.getString(R.string.chart_caption_building)
            } else {
                context.getString(R.string.chart_caption_daily, dayLabel(recorded.first().day))
            }
            if (points.any { it.estimated }) parts += context.getString(R.string.chart_caption_estimated)
        }
    }
    return parts.joinToString(" ")
}

@Composable
private fun PriceChartCanvas(
    points: List<FfiChartPoint>,
    lowCents: Long?,
    boughtCents: Long?,
    boughtLabel: String?,
    inset: Dp,
    lineColor: Color,
    selected: FfiChartPoint?,
    onSelect: (FfiChartPoint?) -> Unit,
    modifier: Modifier
) {
    val muted = ObsidianPalette.TextMuted
    val dots = ObsidianPalette.TextSecondary
    val grid = ObsidianPalette.BorderSubtle
    val surface = ObsidianPalette.Background
    val plate = ObsidianPalette.SurfaceElevated.copy(alpha = 0.88f)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = muted, fontSize = 11.sp)
    val lowLabel = lowCents?.let { stringResource(R.string.chart_low_label, euros(it)) }

    if (points.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.chart_caption_none), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        return
    }
    val minDay = points.first().epochDay
    val maxDay = points.last().epochDay
    val values = points.flatMap { listOfNotNull(it.priceCents, it.salesCents) } + listOfNotNull(lowCents)
    var lo = values.minOrNull() ?: 0L
    var hi = values.maxOrNull() ?: 100L
    if (hi == lo) {
        val margin = max(100L, hi / 10)
        hi += margin
        lo = max(0L, lo - margin)
    }
    // Le prix payé entre dans l'échelle, sauf s'il écraserait la courbe.
    val bought = boughtCents?.takeIf { it >= lo - (hi - lo) * 2 && it <= hi + (hi - lo) * 2 }
    if (bought != null) {
        lo = minOf(lo, bought)
        hi = maxOf(hi, bought)
    }
    val span = (hi - lo).toFloat()
    val daySpan = max(1L, maxDay - minDay).toFloat()

    fun nearest(x: Float, width: Float): FfiChartPoint? {
        if (points.size == 1) return points.first()
        val day = minDay + (x / width).coerceIn(0f, 1f) * daySpan
        return points.minByOrNull { abs(it.epochDay - day) }
    }

    Canvas(
        modifier = modifier
            .pointerInput(points) {
                detectTapGestures { offset -> onSelect(nearest(offset.x, size.width.toFloat())) }
            }
            .pointerInput(points) {
                detectHorizontalDragGestures { change, _ ->
                    onSelect(nearest(change.position.x, size.width.toFloat()))
                }
            }
    ) {
        val top = 14.dp.toPx()
        val bottom = size.height - 6.dp.toPx()
        val h = bottom - top
        fun x(day: Long): Float = if (points.size == 1) size.width / 2f else (day - minDay) / daySpan * size.width
        fun y(cents: Long): Float = bottom - ((cents - lo) / span) * h

        // Trois lignes de repère et les bornes de l'axe des prix.
        for (i in 0..2) {
            val gy = top + h * i / 2f
            drawLine(grid, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
        }
        // Prix le plus bas proposé : tirets et libellé « à partir de ».
        if (lowCents != null && lowLabel != null) {
            val ly = y(lowCents)
            drawLine(
                color = muted,
                start = Offset(0f, ly),
                end = Offset(size.width, ly),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()))
            )
        }

        // Prix payé : un trait plein et fin, la courbe passe devant.
        if (bought != null) {
            drawLine(lineColor.copy(alpha = 0.45f), Offset(0f, y(bought)), Offset(size.width, y(bought)), strokeWidth = 1.dp.toPx())
        }

        // Cote du jour : ligne et dégradé dessous.
        val linePts = points.filter { it.priceCents != null }
        if (linePts.size >= 2) {
            val path = Path()
            linePts.forEachIndexed { i, p ->
                val px = x(p.epochDay)
                val py = y(p.priceCents!!)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            val fill = Path().apply {
                addPath(path)
                lineTo(x(linePts.last().epochDay), bottom)
                lineTo(x(linePts.first().epochDay), bottom)
                close()
            }
            drawPath(fill, Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.16f), Color.Transparent), startY = top, endY = bottom))
            drawPath(path, lineColor, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        linePts.forEach { p ->
            val c = Offset(x(p.epochDay), y(p.priceCents!!))
            if (linePts.size == 1) drawCircle(lineColor, radius = 4.dp.toPx(), center = c)
            if (p.estimated) {
                // Point d'amorce (moyenne 30 ou 7 jours) : un rond creux.
                drawCircle(surface, radius = 3.5.dp.toPx(), center = c)
                drawCircle(lineColor, radius = 3.5.dp.toPx(), center = c, style = Stroke(width = 1.5.dp.toPx()))
            }
        }

        // Ventes du jour (moyenne Cardmarket) : un point par jour.
        points.forEach { p ->
            val s = p.salesCents ?: return@forEach
            // Le premier et le dernier point restent entiers au bord de l'écran.
            val r = 2.8.dp.toPx()
            drawCircle(dots.copy(alpha = 0.75f), radius = r, center = Offset(x(p.epochDay).coerceIn(r, size.width - r), y(s)))
        }

        // Étiquettes en dernier, sur un fond, à gauche : les points les plus récents sont à droite.
        fun label(text: TextLayoutResult, topY: Float, atEnd: Boolean = false) {
            val pad = 3.dp.toPx()
            val x0 = if (atEnd) size.width - inset.toPx() - text.size.width else inset.toPx()
            val y0 = topY.coerceIn(0f, size.height - text.size.height)
            drawRoundRect(
                color = plate,
                topLeft = Offset(x0 - pad, y0),
                size = Size(text.size.width + pad * 2, text.size.height.toFloat()),
                cornerRadius = CornerRadius(pad)
            )
            drawText(text, topLeft = Offset(x0, y0))
        }
        val hiText = textMeasurer.measure(euros(hi), labelStyle)
        val lineH = hiText.size.height.toFloat()
        label(hiText, 0f)
        val lowTop = if (lowCents != null) y(lowCents) - lineH - 2.dp.toPx() else null
        // « À partir de » dit déjà la borne basse quand elle est toute proche.
        if (lowTop == null || lowTop < bottom - lineH * 2.2f) {
            label(textMeasurer.measure(euros(lo), labelStyle), bottom - lineH)
        }
        if (lowTop != null && lowLabel != null) {
            // Sous le tiret quand la borne haute occupe déjà la place au-dessus.
            label(textMeasurer.measure(lowLabel, labelStyle), if (lowTop < lineH) lowTop + lineH + 4.dp.toPx() else lowTop)
        }

        if (bought != null && boughtLabel != null) {
            val text = textMeasurer.measure(boughtLabel, labelStyle.copy(color = lineColor, fontWeight = FontWeight.SemiBold))
            val above = y(bought) - text.size.height - 2.dp.toPx()
            val below = y(bought) + 3.dp.toPx()
            // Du côté du trait où la courbe ne passe pas, pour ne pas la cacher.
            val near = linePts.filter { x(it.epochDay) >= size.width - inset.toPx() * 2 - text.size.width }
            val curveAbove = near.count { it.priceCents!! > bought } * 2 > near.size
            val fitsBelow = below + text.size.height <= size.height
            label(text, if (above < 0f || (curveAbove && fitsBelow)) below else above, atEnd = true)
        }

        // Jour touché : repère vertical.
        selected?.let { p ->
            val sx = x(p.epochDay)
            drawLine(muted, Offset(sx, top), Offset(sx, bottom), strokeWidth = 1.dp.toPx())
            p.priceCents?.let { drawCircle(lineColor, radius = 5.dp.toPx(), center = Offset(sx, y(it))) }
        }
    }
}

/** « 2026-12-21 » → « 21/12/26 ». */
private fun dayLabel(day: String): String {
    val parts = day.split('-')
    return if (parts.size == 3) "${parts[2]}/${parts[1]}/${parts[0].takeLast(2)}" else day
}

private fun euros(cents: Long): String = formatMoney(cents, "EUR")
