package fr.pricedex.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Option 1 — Obsidienne & Or Champagne (Finary / Linear / Trade Republic inspired).
 */
object ObsidianPalette {
    val Background = Color(0xFF09090B)
    val Surface = Color(0xFF111115)
    val SurfaceElevated = Color(0xFF18181E)
    val NavBackground = Color(0xFF0D0D11)
    val Border = Color(0xFF23232C)
    val BorderSubtle = Color(0xFF1B1B22)

    val TextPrimary = Color(0xFFFAFAFA)
    val TextSecondary = Color(0xFFA1A1AA)
    // #85858F : contraste ≥ 4,5:1 (WCAG AA) sur le fond, les surfaces et les cartes.
    val TextMuted = Color(0xFF85858F)

    val Emerald = Color(0xFF10B981)
    val EmeraldBright = Color(0xFF34D399)
    val EmeraldTint = Color(0x2410B981)

    // Or champagne (#D4AF6A) plutôt que le jaune vif de Tailwind, qui évoquait une alerte.
    val ChampagneGold = Color(0xFFD4AF6A)
    val ChampagneTint = Color(0x24D4AF6A)

    /** Text and icons drawn on an emerald button. */
    val OnEmerald = Color(0xFF042F1E)
    /** Secondary accent (Vinted, duplicates). */
    val Sky = Color(0xFF38BDF8)
    val SkyTint = Color(0x3038BDF8)
    /** Full-screen backdrop behind zoomed artwork. */
    val Backdrop = Color(0xFF050507)

    val Danger = Color(0xFFEF4444)
    val DangerTint = Color(0x24EF4444)
}

private val ObsidianColorScheme = darkColorScheme(
    primary = ObsidianPalette.Emerald,
    onPrimary = Color(0xFF042F1E),
    secondary = ObsidianPalette.ChampagneGold,
    onSecondary = Color(0xFF291D00),
    background = ObsidianPalette.Background,
    onBackground = ObsidianPalette.TextPrimary,
    surface = ObsidianPalette.Surface,
    onSurface = ObsidianPalette.TextPrimary,
    surfaceVariant = ObsidianPalette.SurfaceElevated,
    onSurfaceVariant = ObsidianPalette.TextSecondary,
    outline = ObsidianPalette.Border,
    error = ObsidianPalette.Danger,
    onError = Color.White
)

private val ObsidianTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.8).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun PriceDexObsidianTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ObsidianColorScheme,
        typography = ObsidianTypography,
        content = content
    )
}

@Composable
fun HairlineCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    borderColor: Color = ObsidianPalette.Border,
    backgroundColor: Color = ObsidianPalette.Surface,
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Box(content = content)
    }
}

@Composable
fun StatusPill(
    text: String,
    textColor: Color,
    backgroundColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(backgroundColor)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        androidx.compose.material3.Text(
            text = text,
            color = textColor,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum"
            )
        )
    }
}

/**
 * Smooth fintech sparkline curve with gradient fill and terminal dot (Finary / Trade Republic style).
 */
@Composable
fun PortfolioSparkline(
    points: List<Float>,
    lineColor: Color = ObsidianPalette.Emerald,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    // Moins de 2 points : rien à tracer (pas de courbe de démonstration inventée).
    if (points.size < 2) return
    val safePoints = points

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val minV = safePoints.minOrNull() ?: 0f
        val maxV = safePoints.maxOrNull() ?: 1f
        val range = (maxV - minV).takeIf { it > 0.0001f } ?: 1f
        val padTop = (if (compact) 4.dp else 8.dp).toPx()
        val padBottom = (if (compact) 3.dp else 6.dp).toPx()
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)
        val stepX = w / (safePoints.size - 1).coerceAtLeast(1)

        val coords = safePoints.mapIndexed { idx, value ->
            val x = idx * stepX
            val normalized = (value - minV) / range
            val y = padTop + usableH * (1f - normalized)
            Offset(x, y)
        }

        val strokePath = Path().apply {
            moveTo(coords.first().x, coords.first().y)
            for (i in 1 until coords.size) {
                val prev = coords[i - 1]
                val curr = coords[i]
                val midX = (prev.x + curr.x) / 2f
                cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
            }
        }

        val fillPath = Path().apply {
            addPath(strokePath)
            lineTo(coords.last().x, h)
            lineTo(coords.first().x, h)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = if (compact) 0.20f else 0.28f), Color.Transparent),
                startY = 0f,
                endY = h
            )
        )

        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(
                width = (if (compact) 1.7.dp else 2.4.dp).toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        val last = coords.last()
        drawCircle(color = lineColor.copy(alpha = 0.25f), radius = (if (compact) 4.8.dp else 7.dp).toPx(), center = last)
        drawCircle(color = lineColor, radius = (if (compact) 2.5.dp else 3.5.dp).toPx(), center = last)
    }
}
