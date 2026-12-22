package fr.pepite.app.ui.theme

import android.content.Context
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Couleurs d'un style dans un mode. Ci-dessous celles de la Bourse : noir et blanc, la couleur
 * étant réservée aux hausses et aux baisses. Les autres styles sont dans `AppStyle.kt`.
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
    /** Couleur des boutons, de l'onglet actif et de la sélection. */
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
 * Palette du style et de la luminosité choisis (Vitrine, clair par défaut). Lire une couleur
 * pendant l'affichage abonne l'écran au choix : en changer redessine toute l'app.
 */
object ObsidianPalette {
    private const val PREFS = "pricedex_prefs"
    private const val KEY_DARK = "theme_dark"
    private const val KEY_STYLE = "app_style"
    private const val KEY_TONE = "vitrine_tone"

    var style: AppStyle by mutableStateOf(AppStyle.fromKey(null))
        private set

    /** Le choix « Clair » ou « Sombre » de la personne. */
    var darkMode: Boolean by mutableStateOf(false)
        private set

    /** Vitrine : la carte en vue sur l'accueil, puis celle de la fiche ouverte par-dessus. */
    private var homeTone: VitrineTone by mutableStateOf(VitrineTone.Default)
    private var openCardTone: VitrineTone? by mutableStateOf(null)

    val tone: VitrineTone get() = openCardTone ?: homeTone

    val colors: PriceDexColors by derivedStateOf { paletteFor(style, darkMode, tone) }

    /** Fond foncé : icônes du téléphone claires. Vrai aussi pour la Vitrine en mode clair. */
    val isDark: Boolean get() = colors.isDark

    /** Applique le choix enregistré ; à appeler avant le premier affichage. */
    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        darkMode = prefs.getBoolean(KEY_DARK, false)
        style = AppStyle.fromKey(prefs.getString(KEY_STYLE, null))
        homeTone = parseTone(prefs.getString(KEY_TONE, null)) ?: VitrineTone.Default
        openCardTone = null
    }

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DARK, dark).apply()
        darkMode = dark
    }

    fun setStyle(context: Context, next: AppStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STYLE, next.key).apply()
        style = next
    }

    /** La carte en vue sur l'accueil Vitrine ; mémorisée pour rouvrir l'app dans la même couleur. */
    fun showHomeTone(context: Context, tone: VitrineTone) {
        if (tone == homeTone) return
        homeTone = tone
        val saved = listOf(tone.lightGround, tone.lightGlow, tone.darkGround, tone.darkGlow).joinToString(",") { it.toArgb().toString() }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TONE, saved).apply()
    }

    /** Fiche ouverte : l'app prend sa couleur, puis revient à celle de l'accueil avec `null`. */
    fun showOpenCardTone(tone: VitrineTone?) {
        openCardTone = tone
    }

    private fun parseTone(saved: String?): VitrineTone? {
        val c = saved?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 } ?: return null
        return VitrineTone(Color(c[0]), Color(c[1]), Color(c[2]), Color(c[3]))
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

/** La typographie commune dans la police du style ; l'espacement serré ne va qu'à la Bourse. */
private fun typographyFor(style: AppStyle): Typography {
    val font = fontFor(style)
    fun TextStyle.styled() = copy(
        fontFamily = font,
        // Geist se resserre dans les titres ; ailleurs, l'espacement naturel de la police.
        letterSpacing = if (style == AppStyle.BOURSE && letterSpacing.value < 0f) letterSpacing else 0.sp
    )
    return with(ObsidianTypography) {
        Typography(
            displayLarge = displayLarge.styled(), displayMedium = displayMedium.styled(), displaySmall = displaySmall.styled(),
            headlineLarge = headlineLarge.styled(), headlineMedium = headlineMedium.styled(), headlineSmall = headlineSmall.styled(),
            titleLarge = titleLarge.styled(), titleMedium = titleMedium.styled(), titleSmall = titleSmall.styled(),
            bodyLarge = bodyLarge.styled(), bodyMedium = bodyMedium.styled(), bodySmall = bodySmall.styled(),
            labelLarge = labelLarge.styled(), labelMedium = labelMedium.styled(), labelSmall = labelSmall.styled()
        )
    }
}

@Composable
fun PriceDexObsidianTheme(content: @Composable () -> Unit) {
    val palette = ObsidianPalette.colors
    val style = ObsidianPalette.style
    MaterialTheme(
        colorScheme = remember(palette) { materialColors(palette) },
        typography = remember(style) { typographyFor(style) },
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
