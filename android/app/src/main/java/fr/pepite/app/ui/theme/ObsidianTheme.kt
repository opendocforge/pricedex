package fr.pepite.app.ui.theme

import android.content.Context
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
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Couleurs d'un mode de la direction « Monochrome » (inspirée de Trade Republic) :
 * noir et blanc, la couleur étant réservée aux hausses et aux baisses.
 */
@Immutable
data class PriceDexColors(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val navBackground: Color,
    val border: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    /** Couleur de marque : boutons, onglet actif, sélection. Noir en clair, blanc en sombre. */
    val accent: Color,
    val accentTint: Color,
    val onAccent: Color,
    /** Hausses et gains seulement. */
    val gain: Color,
    val gainTint: Color,
    /** Baisses, pertes et suppressions. */
    val danger: Color,
    val dangerTint: Color,
    /** Accent secondaire (Vinted, doublons). */
    val sky: Color,
    val skyTint: Color
)

// Contrastes (WCAG AA, 4,5:1 pour le petit texte) vérifiés sur le fond et les surfaces de chaque mode.
val LightPriceDexColors = PriceDexColors(
    isDark = false,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF6F6F7),
    surfaceElevated = Color(0xFFEEEEF0),
    navBackground = Color(0xFFFFFFFF),
    border = Color(0xFFE4E4E7),
    borderSubtle = Color(0xFFEEEEF0),
    textPrimary = Color(0xFF0A0A0A),
    textSecondary = Color(0xFF52525B),
    textMuted = Color(0xFF63636B),
    accent = Color(0xFF0A0A0A),
    accentTint = Color(0x140A0A0A),
    onAccent = Color(0xFFFFFFFF),
    gain = Color(0xFF067A46),
    gainTint = Color(0x1A067A46),
    danger = Color(0xFFC62828),
    dangerTint = Color(0x1AC62828),
    sky = Color(0xFF0369A1),
    skyTint = Color(0x1A0369A1)
)

val DarkPriceDexColors = PriceDexColors(
    isDark = true,
    background = Color(0xFF000000),
    surface = Color(0xFF111113),
    surfaceElevated = Color(0xFF1C1C1E),
    navBackground = Color(0xFF000000),
    border = Color(0xFF2C2C2E),
    borderSubtle = Color(0xFF1C1C1E),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFA1A1AA),
    textMuted = Color(0xFF8E8E93),
    accent = Color(0xFFFFFFFF),
    accentTint = Color(0x1FFFFFFF),
    onAccent = Color(0xFF000000),
    gain = Color(0xFF34D399),
    gainTint = Color(0x2434D399),
    danger = Color(0xFFF87171),
    dangerTint = Color(0x24F87171),
    sky = Color(0xFF38BDF8),
    skyTint = Color(0x3038BDF8)
)

/**
 * Palette du mode choisi (clair par défaut). Lire une couleur pendant l'affichage abonne
 * l'écran au mode : changer de mode redessine toute l'app.
 */
object ObsidianPalette {
    private const val PREFS = "pricedex_prefs"
    private const val KEY_DARK = "theme_dark"

    var colors: PriceDexColors by mutableStateOf(LightPriceDexColors)
        private set

    val isDark: Boolean get() = colors.isDark

    /** Applique le mode enregistré ; à appeler avant le premier affichage. */
    fun load(context: Context) {
        val dark = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DARK, false)
        colors = if (dark) DarkPriceDexColors else LightPriceDexColors
    }

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DARK, dark).apply()
        colors = if (dark) DarkPriceDexColors else LightPriceDexColors
    }

    val Background: Color get() = colors.background
    val Surface: Color get() = colors.surface
    val SurfaceElevated: Color get() = colors.surfaceElevated
    val NavBackground: Color get() = colors.navBackground
    val Border: Color get() = colors.border
    val BorderSubtle: Color get() = colors.borderSubtle

    val TextPrimary: Color get() = colors.textPrimary
    val TextSecondary: Color get() = colors.textSecondary
    val TextMuted: Color get() = colors.textMuted

    val Accent: Color get() = colors.accent
    val AccentTint: Color get() = colors.accentTint
    /** Texte et icônes posés sur un bouton de couleur Accent. */
    val OnAccent: Color get() = colors.onAccent

    val Gain: Color get() = colors.gain
    val GainTint: Color get() = colors.gainTint

    val Danger: Color get() = colors.danger
    val DangerTint: Color get() = colors.dangerTint

    val Sky: Color get() = colors.sky
    val SkyTint: Color get() = colors.skyTint

    /** Fond derrière une illustration agrandie : noir dans les deux modes. */
    val Backdrop: Color = Color(0xFF050507)
}

private fun materialColors(c: PriceDexColors) = if (c.isDark) {
    darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent,
        primaryContainer = c.surfaceElevated, onPrimaryContainer = c.textPrimary,
        secondary = c.accent, onSecondary = c.onAccent,
        secondaryContainer = c.surfaceElevated, onSecondaryContainer = c.textPrimary,
        tertiary = c.gain, onTertiary = c.onAccent,
        background = c.background, onBackground = c.textPrimary,
        surface = c.surface, onSurface = c.textPrimary,
        surfaceVariant = c.surfaceElevated, onSurfaceVariant = c.textSecondary,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.surface,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceElevated,
        surfaceContainerHighest = c.surfaceElevated,
        outline = c.border, outlineVariant = c.borderSubtle,
        error = c.danger, onError = c.onAccent
    )
} else {
    lightColorScheme(
        primary = c.accent, onPrimary = c.onAccent,
        primaryContainer = c.surfaceElevated, onPrimaryContainer = c.textPrimary,
        secondary = c.accent, onSecondary = c.onAccent,
        secondaryContainer = c.surfaceElevated, onSecondaryContainer = c.textPrimary,
        tertiary = c.gain, onTertiary = c.onAccent,
        background = c.background, onBackground = c.textPrimary,
        surface = c.surface, onSurface = c.textPrimary,
        surfaceVariant = c.surfaceElevated, onSurfaceVariant = c.textSecondary,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.background,
        surfaceContainer = c.surface, surfaceContainerHigh = c.background,
        surfaceContainerHighest = c.surfaceElevated,
        outline = c.border, outlineVariant = c.borderSubtle,
        error = c.danger, onError = c.onAccent
    )
}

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
    val palette = ObsidianPalette.colors
    MaterialTheme(
        colorScheme = remember(palette) { materialColors(palette) },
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
 * Courbe lissée, sans aplat, terminée par un point ; ligne de départ pointillée en option.
 * Avec [endInset], le dernier point s'arrête un peu avant le bord droit et la ligne se prolonge,
 * plus pâle, jusqu'au bord : la courbe touche les deux côtés sans couper le point.
 */
@Composable
fun PortfolioSparkline(
    points: List<Float>,
    lineColor: Color = ObsidianPalette.Accent,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    baselineColor: Color? = null,
    endInset: Dp = 0.dp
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
        val endPx = endInset.toPx().coerceIn(0f, w / 3f)
        val stepX = (w - endPx) / (safePoints.size - 1).coerceAtLeast(1)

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

        // Ligne pointillée à la valeur de départ de la période : on lit d'un coup d'œil si l'on est au-dessus ou en dessous.
        if (baselineColor != null) {
            val y0 = coords.first().y
            drawLine(
                color = baselineColor,
                start = Offset(0f, y0),
                end = Offset(w, y0),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()))
            )
        }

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
        if (endPx > 0f) {
            drawLine(
                color = lineColor.copy(alpha = 0.35f),
                start = last,
                end = Offset(w, last.y),
                strokeWidth = (if (compact) 1.7.dp else 2.4.dp).toPx(),
                cap = StrokeCap.Round
            )
        }
        drawCircle(color = lineColor.copy(alpha = 0.25f), radius = (if (compact) 4.8.dp else 7.dp).toPx(), center = last)
        drawCircle(color = lineColor, radius = (if (compact) 2.5.dp else 3.5.dp).toPx(), center = last)
    }
}
