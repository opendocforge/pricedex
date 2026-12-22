package fr.pepite.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Test

/** Les couleurs de chaque style se lisent, en clair et en sombre (WCAG AA : 4,5:1). */
class AppStyleTest {
    /** Le défaut, puis des teintes calculées par le moteur (`card_tone`), toujours à la limite de lisibilité. */
    private val tones = listOf(
        VitrineTone.Default,
        VitrineTone(Color(0xFFAC211C), Color(0xFFDC625D), Color(0xFF611310), Color(0xFFB02A26)),
        VitrineTone(Color(0xFF695711), Color(0xFFA08622), Color(0xFF3A3009), Color(0xFF6E5C17)),
        VitrineTone(Color(0xFF1A6633), Color(0xFF2E9B53), Color(0xFF0E381C), Color(0xFF206A39)),
        VitrineTone(Color(0xFF8220C8), Color(0xFFAF6ADF), Color(0xFF491271), Color(0xFF872BC8)),
        VitrineTone(Color(0xFF4E5A6B), Color(0xFF7D8A9D), Color(0xFF2B313B), Color(0xFF535E6F))
    )

    private fun contrast(ink: Color, ground: Color): Float {
        val a = ink.compositeOver(ground).luminance()
        val b = ground.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    private val unreadable = mutableListOf<String>()

    private fun check(where: String, ink: Color, ground: Color, least: Float = 4.5f) {
        val ratio = contrast(ink, ground)
        if (ratio < least) unreadable += "$where : ${"%.2f".format(ratio)} au lieu de $least"
    }

    @Test
    fun everyTextIsReadableOnEveryGround() {
        for (style in AppStyle.entries) for (dark in listOf(false, true)) {
            for (tone in if (style == AppStyle.VITRINE) tones else tones.take(1)) {
                val c = paletteFor(style, dark, tone)
                val name = "${style.key} ${if (dark) "sombre" else "clair"}"
                listOf("fond" to c.background, "surface" to c.surface, "relief" to c.surfaceElevated, "barre" to c.navBackground).forEach { (where, ground) ->
                    check("$name texte sur $where", c.textPrimary, ground, 7f)
                    check("$name texte secondaire sur $where", c.textSecondary, ground)
                    check("$name texte discret sur $where", c.textMuted, ground)
                    check("$name gain sur $where", c.gain, ground)
                    check("$name perte sur $where", c.danger, ground)
                    check("$name lien sur $where", c.sky, ground)
                }
                check("$name bouton plein", c.onAccent, c.accent)
            }
        }
        assertEquals(emptyList<String>(), unreadable)
    }

    @Test
    fun dividerLabelsAreReadableOnTheirColor() {
        DividerColors.forEachIndexed { i, divider -> check("intercalaire $i", divider.onFill, divider.fill) }
        assertEquals(emptyList<String>(), unreadable)
        assertEquals(DividerColors.size, DividerColors.map { it.fill }.toSet().size)
    }

    @Test
    fun unknownOrMissingChoiceFallsBackToBourse() {
        assertEquals(AppStyle.VITRINE, AppStyle.fromKey(null))
        assertEquals(AppStyle.VITRINE, AppStyle.fromKey("autre"))
        AppStyle.entries.forEach { assertEquals(it, AppStyle.fromKey(it.key)) }
    }
}
