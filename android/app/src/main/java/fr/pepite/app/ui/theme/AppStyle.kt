package fr.pepite.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import fr.pepite.app.R

/**
 * Les trois présentations de l'app, au choix en haut de « Plus ». Chacune a ses
 * couleurs (claires et sombres), sa police et ses écrans d'accueil, de collection et de carte.
 */
enum class AppStyle(val key: String, val nameRes: Int, val pitchRes: Int) {
    /** Noir et blanc : la valeur et la courbe d'abord. */
    BOURSE("bourse", R.string.style_bourse, R.string.style_bourse_pitch),

    /** Une carte en grand ; l'app prend ses couleurs. */
    VITRINE("vitrine", R.string.style_vitrine, R.string.style_vitrine_pitch),

    /** Les pages et les cases vides d'un vrai classeur. */
    CLASSEUR("classeur", R.string.style_classeur, R.string.style_classeur_pitch);

    companion object {
        /** Vitrine tant que rien n'est choisi. */
        fun fromKey(key: String?): AppStyle = entries.firstOrNull { it.key == key } ?: VITRINE
    }
}

/** Teinte tirée d'une carte pour le style Vitrine, en clair et en sombre (voir `cardTone` du moteur). */
@Immutable
data class VitrineTone(
    val lightGround: Color,
    val lightGlow: Color,
    val darkGround: Color,
    val darkGlow: Color
) {
    fun ground(dark: Boolean): Color = if (dark) darkGround else lightGround
    fun glow(dark: Boolean): Color = if (dark) darkGlow else lightGlow

    companion object {
        /** Avant la première carte. */
        val Default = VitrineTone(Color(0xFF0F4F5C), Color(0xFF2B7F8D), Color(0xFF062A32), Color(0xFF185563))
    }
}

/** Palette Vitrine : du blanc sur la couleur de la carte, des surfaces plus foncées que le fond. */
internal fun vitrineColors(tone: VitrineTone, dark: Boolean): PriceDexColors {
    val ground = tone.ground(dark)
    fun light(amount: Float) = lerp(ground, Color.White, amount)
    fun deep(amount: Float) = lerp(ground, Color.Black, amount)
    return PriceDexColors(
        isDark = true,
        background = ground,
        surface = deep(0.20f),
        surfaceElevated = deep(0.36f),
        navBackground = deep(0.20f),
        border = light(0.30f),
        borderSubtle = light(0.14f),
        textPrimary = Color.White,
        textSecondary = light(0.88f),
        textMuted = light(0.80f),
        accent = Color.White,
        accentTint = Color(0x29FFFFFF),
        onAccent = ground,
        gain = Color(0xFFA6F5CF),
        gainTint = deep(0.30f),
        danger = Color(0xFFFFD0CA),
        dangerTint = deep(0.30f),
        sky = Color(0xFFCBE8FF),
        skyTint = deep(0.30f)
    )
}

private val ClasseurLightColors = PriceDexColors(
    isDark = false,
    background = Color(0xFFD9E3EA),
    surface = Color(0xFFFBFCFD),
    surfaceElevated = Color(0xFFE9EFF4),
    navBackground = Color(0xFFFBFCFD),
    border = Color(0xFFB4C3CF),
    borderSubtle = Color(0xFFCBD8E1),
    textPrimary = Color(0xFF1D2A44),
    textSecondary = Color(0xFF3A4964),
    textMuted = Color(0xFF4A5973),
    accent = Color(0xFF1D2A44),
    accentTint = Color(0x1A1D2A44),
    onAccent = Color(0xFFFFFFFF),
    gain = Color(0xFF0B6B3F),
    gainTint = Color(0x1F0B6B3F),
    danger = Color(0xFFB3261E),
    dangerTint = Color(0x1FB3261E),
    sky = Color(0xFF1C5A8C),
    skyTint = Color(0x1F1C5A8C)
)

private val ClasseurDarkColors = PriceDexColors(
    isDark = true,
    background = Color(0xFF141D29),
    surface = Color(0xFF212D3C),
    surfaceElevated = Color(0xFF2C3A4B),
    navBackground = Color(0xFF1A2533),
    border = Color(0xFF465769),
    borderSubtle = Color(0xFF324153),
    textPrimary = Color(0xFFEFF4F8),
    textSecondary = Color(0xFFC4D0DB),
    textMuted = Color(0xFFA9B8C6),
    accent = Color(0xFFEFF4F8),
    accentTint = Color(0x24EFF4F8),
    onAccent = Color(0xFF141D29),
    gain = Color(0xFF6BDBA3),
    gainTint = Color(0x246BDBA3),
    danger = Color(0xFFFFA79F),
    dangerTint = Color(0x24FFA79F),
    sky = Color(0xFF8CC8F2),
    skyTint = Color(0x248CC8F2)
)

internal fun paletteFor(style: AppStyle, dark: Boolean, tone: VitrineTone): PriceDexColors = when (style) {
    AppStyle.BOURSE -> if (dark) DarkPriceDexColors else LightPriceDexColors
    AppStyle.VITRINE -> vitrineColors(tone, dark)
    AppStyle.CLASSEUR -> if (dark) ClasseurDarkColors else ClasseurLightColors
}

/** Intercalaires du classeur : une couleur par extension, avec un texte lisible dessus. */
@Immutable
data class DividerColor(val fill: Color, val onFill: Color, val pale: Color)

val DividerColors = listOf(
    DividerColor(Color(0xFFC8401B), Color.White, Color(0xFFEAA48F)),
    DividerColor(Color(0xFFF2B705), Color(0xFF1D2A44), Color(0xFFF9DC83)),
    DividerColor(Color(0xFF2670BD), Color.White, Color(0xFF9CC2E6)),
    DividerColor(Color(0xFF7A57BB), Color.White, Color(0xFFC4B2E4)),
    DividerColor(Color(0xFF23835A), Color.White, Color(0xFF9BD0B7)),
    DividerColor(Color(0xFFC03A76), Color.White, Color(0xFFEBA9C6)),
    DividerColor(Color(0xFF13767F), Color.White, Color(0xFF93CDD2)),
    DividerColor(Color(0xFF8A5A2B), Color.White, Color(0xFFD9BC9B))
)

// Polices libres (licence OFL, textes dans assets/licences), réduites aux caractères latins.
private val Geist = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
    Font(R.font.geist_bold, FontWeight.Bold)
)
private val SofiaSans = FontFamily(
    Font(R.font.sofia_sans_regular, FontWeight.Normal),
    Font(R.font.sofia_sans_medium, FontWeight.Medium),
    Font(R.font.sofia_sans_semibold, FontWeight.SemiBold),
    Font(R.font.sofia_sans_bold, FontWeight.Bold)
)
private val Gabarito = FontFamily(
    Font(R.font.gabarito_regular, FontWeight.Normal),
    Font(R.font.gabarito_medium, FontWeight.Medium),
    Font(R.font.gabarito_semibold, FontWeight.SemiBold),
    Font(R.font.gabarito_bold, FontWeight.Bold)
)

/** Chiffres géants de la Vitrine. */
val VitrineDisplayFont = FontFamily(Font(R.font.sofia_sans_extra_condensed_extrabold, FontWeight.ExtraBold))

internal fun fontFor(style: AppStyle): FontFamily = when (style) {
    AppStyle.BOURSE -> Geist
    AppStyle.VITRINE -> SofiaSans
    AppStyle.CLASSEUR -> Gabarito
}
