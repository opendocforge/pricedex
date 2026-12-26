package fr.pepite.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import uniffi.pricedex_ffi.FfiPortfolioPoint

/**
 * Courbe de la valeur, placée selon les vraies dates (les relevés ne sont pas à intervalle
 * régulier). Coordonnées en pixels, l'axe vertical vers le bas.
 */
internal class CurveShape(points: List<FfiPortfolioPoint>, width: Float, top: Float, bottom: Float) {
    private val firstDay = points.firstOrNull()?.epochDay ?: 0L
    private val lastDay = points.lastOrNull()?.epochDay ?: 0L
    private val daySpan = (lastDay - firstDay).coerceAtLeast(1L).toFloat()
    private val fullWidth = width

    val coords: List<Offset> = run {
        val low = points.minOfOrNull { it.marketValueCents } ?: 0L
        val high = points.maxOfOrNull { it.marketValueCents } ?: 0L
        val span = (high - low).toFloat()
        points.map { p ->
            // Valeur constante : une ligne à mi-hauteur, pas collée en bas.
            val level = if (span > 0f) (p.marketValueCents - low) / span else 0.5f
            Offset(xAt(p.epochDay), bottom - level * (bottom - top))
        }
    }

    fun covers(epochDay: Long): Boolean = epochDay in firstDay..lastDay

    fun xAt(epochDay: Long): Float = (epochDay - firstDay) / daySpan * fullWidth

    fun path(): Path = Path().apply {
        val start = coords.firstOrNull() ?: return@apply
        moveTo(start.x, start.y)
        coords.zipWithNext { a, b ->
            val mid = (a.x + b.x) / 2f
            cubicTo(mid, a.y, mid, b.y, b.x, b.y)
        }
    }

    /** Hauteur de la courbe lissée à cette abscisse. */
    fun yAt(x: Float): Float {
        val end = coords.indexOfFirst { it.x >= x }
        if (end <= 0) return (if (end == 0) coords.firstOrNull() else coords.lastOrNull())?.y ?: 0f
        val (a, b) = coords[end - 1] to coords[end]
        val wanted = (x - a.x) / (b.x - a.x).coerceAtLeast(0.001f)
        var (low, high) = 0f to 1f
        repeat(16) {
            val t = (low + high) / 2f
            if (1.5f * t * (1 - t) + t * t * t < wanted) low = t else high = t
        }
        val t = (low + high) / 2f
        return a.y + (b.y - a.y) * (3 - 2 * t) * t * t
    }
}

private const val SECONDS_PER_DAY = 86_400L

/**
 * Cartes à épingler sur la courbe, là où elles ont été ajoutées : les plus chères de la période,
 * trois au plus, assez espacées pour ne pas se couvrir.
 */
internal fun pinnedItems(items: List<OwnedItem>, shape: CurveShape, spacing: Float, max: Int = 3): List<Pair<OwnedItem, Float>> {
    val kept = mutableListOf<Pair<OwnedItem, Float>>()
    items.filter { it.imageUrl != null && it.entry.totalMarketValueCents > 0L }
        .sortedByDescending { it.entry.totalMarketValueCents }
        .forEach { item ->
            val day = item.entry.addedAtUnix.floorDiv(SECONDS_PER_DAY)
            if (kept.size == max || !shape.covers(day)) return@forEach
            val x = shape.xAt(day)
            if (kept.all { abs(it.second - x) >= spacing }) kept += item to x
        }
    return kept
}

@Composable
internal fun ValueCurve(
    points: List<FfiPortfolioPoint>,
    description: String,
    modifier: Modifier = Modifier,
    lineColor: Color = ObsidianPalette.Accent,
    strokeWidth: Dp = 2.dp,
    fillAlpha: Float = 0f,
    pins: List<OwnedItem> = emptyList(),
    bottomInset: Dp = 10.dp
) {
    val pinWidth = 30.dp
    val pinHeight = 42.dp
    val stem = 12.dp
    val density = LocalDensity.current
    BoxWithConstraints(modifier.clearAndSetSemantics { contentDescription = description }) {
        val (w, h) = with(density) { maxWidth.toPx() to maxHeight.toPx() }
        val placed: Pair<CurveShape, List<Pair<OwnedItem, Float>>> = remember(points, pins, w, h) {
            with(density) {
                // Sans carte épinglée, la courbe prend toute la hauteur.
                fun shape(top: Dp) = CurveShape(points, w, top.toPx(), h - bottomInset.toPx())
                val room = shape(pinHeight + stem + 4.dp)
                val chosen = pinnedItems(pins, room, (pinWidth + 8.dp).toPx())
                if (chosen.isEmpty()) shape(10.dp) to chosen else room to chosen
            }
        }
        val (shape, pinned) = placed
        val spots = with(density) {
            pinned.map { (item, x) ->
                // Le centre reste à l'écran ; la tige part du point réel de la courbe.
                val center = x.coerceIn((pinWidth / 2 + 4.dp).toPx(), w - (pinWidth / 2 + 4.dp).toPx())
                Triple(item, center, shape.yAt(center))
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val path = shape.path()
            if (fillAlpha > 0f) {
                val area = Path().apply {
                    addPath(path)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(area, lineColor.copy(alpha = fillAlpha))
            }
            drawPath(path, lineColor, style = Stroke(strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            spots.forEach { (_, x, y) ->
                drawLine(lineColor, Offset(x, y - stem.toPx()), Offset(x, y), strokeWidth = 1.2.dp.toPx())
                drawCircle(lineColor, radius = 2.6.dp.toPx(), center = Offset(x, y))
            }
        }
        spots.forEach { (item, x, y) ->
            CardArtworkImage(
                imageUrl = item.imageUrl,
                cardName = item.name,
                cardNumber = item.number,
                compactPlaceholder = true,
                product = !item.isCard,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (x - pinWidth.toPx() / 2).roundToInt(),
                            (y - stem.toPx() - pinHeight.toPx()).roundToInt()
                        )
                    }
                    .size(pinWidth, pinHeight)
                    .clip(RoundedCornerShape(3.dp))
                    .then(if (item.isCard) Modifier.border(1.dp, ObsidianPalette.Background, RoundedCornerShape(3.dp)) else Modifier)
            )
        }
    }
}

/** Mini-courbe d'une ligne de la collection ; rien avec moins de deux relevés. */
@Composable
internal fun TrendLine(values: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val low = values.min()
        val span = (values.max() - low).takeIf { it > 0f }
        val inset = 2.dp.toPx()
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * size.width / (values.size - 1)
            val level = if (span == null) 0.5f else (v - low) / span
            val y = size.height - inset - level * (size.height - inset * 2)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
