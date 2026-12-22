package fr.pepite.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.AppStyle
import fr.pepite.app.ui.theme.DividerColors
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.PriceDexColors
import fr.pepite.app.ui.theme.fontFor
import fr.pepite.app.ui.theme.paletteFor

/** Réglage « Apparence » : le style de l'app, chacun avec un aperçu dans ses couleurs, puis la luminosité. */
@Composable
internal fun AppearancePicker() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.app_style_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = ObsidianPalette.TextPrimary
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppStyle.entries.forEach { style ->
                StyleRow(style, style == ObsidianPalette.style) { ObsidianPalette.setStyle(context, style) }
            }
        }
        Text(
            stringResource(R.string.app_style_help),
            style = MaterialTheme.typography.bodySmall,
            color = ObsidianPalette.TextSecondary
        )
        Text(
            stringResource(R.string.brightness),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = ObsidianPalette.TextPrimary,
            modifier = Modifier.padding(top = 6.dp)
        )
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to R.string.appearance_light, true to R.string.appearance_dark).forEach { (dark, label) ->
                val active = ObsidianPalette.darkMode == dark
                Surface(
                    onClick = { ObsidianPalette.setDark(context, dark) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.SurfaceElevated,
                    modifier = Modifier.weight(1f).height(48.dp).semantics { selected = active }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextPrimary
                        )
                    }
                }
            }
        }
    }
}

/** Une ligne dans les couleurs et la police du style qu'elle propose. */
@Composable
private fun StyleRow(style: AppStyle, active: Boolean, onSelect: () -> Unit) {
    val colors = paletteFor(style, ObsidianPalette.darkMode, ObsidianPalette.tone)
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.background)
            .border(BorderStroke(if (active) 3.dp else 1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border), shape)
            .selectable(selected = active, role = Role.RadioButton, onClick = onSelect)
            .height(104.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.width(112.dp).fillMaxHeight()) {
            clipRect {
                when (style) {
                    AppStyle.BOURSE -> drawBourse(colors)
                    AppStyle.VITRINE -> drawVitrine(colors)
                    AppStyle.CLASSEUR -> drawClasseur(colors)
                }
            }
        }
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(style.nameRes),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = fontFor(style), fontWeight = FontWeight.Bold),
                color = colors.textPrimary
            )
            Text(
                stringResource(style.pitchRes),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFor(style)),
                color = colors.textSecondary
            )
        }
        if (active) {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.padding(end = 14.dp).size(22.dp)
            )
        }
    }
}

private fun DrawScope.drawBourse(c: PriceDexColors) {
    val left = 16.dp.toPx()
    drawRoundRect(c.textPrimary, Offset(left, 22.dp.toPx()), Size(58.dp.toPx(), 11.dp.toPx()), CornerRadius(3.dp.toPx()))
    drawRoundRect(c.gain, Offset(left, 38.dp.toPx()), Size(34.dp.toPx(), 5.dp.toPx()), CornerRadius(2.dp.toPx()))
    val curve = Path().apply {
        moveTo(0f, 84.dp.toPx())
        cubicTo(26.dp.toPx(), 82.dp.toPx(), 30.dp.toPx(), 70.dp.toPx(), 50.dp.toPx(), 73.dp.toPx())
        cubicTo(70.dp.toPx(), 76.dp.toPx(), 74.dp.toPx(), 58.dp.toPx(), 98.dp.toPx(), 56.dp.toPx())
    }
    drawPath(curve, c.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
}

private fun DrawScope.drawVitrine(c: PriceDexColors) {
    val card = Size(46.dp.toPx(), 64.dp.toPx())
    val at = Offset(28.dp.toPx(), 22.dp.toPx())
    // Les gros chiffres derrière la carte, en silhouette.
    listOf(8.dp, 38.dp, 68.dp).forEach { x ->
        drawRoundRect(c.border, Offset(x.toPx(), 12.dp.toPx()), Size(24.dp.toPx(), 48.dp.toPx()), CornerRadius(5.dp.toPx()))
    }
    rotate(-4f, Offset(at.x + card.width / 2, at.y + card.height / 2)) {
        drawRoundRect(c.surfaceElevated, at, card, CornerRadius(5.dp.toPx()))
        drawRoundRect(c.textPrimary, at, card, CornerRadius(5.dp.toPx()), style = Stroke(2.dp.toPx()))
    }
}

private fun DrawScope.drawClasseur(c: PriceDexColors) {
    val page = Offset(14.dp.toPx(), 13.dp.toPx())
    val pocket = Size(18.dp.toPx(), 22.dp.toPx())
    val gap = 4.dp.toPx()
    DividerColors.take(3).forEachIndexed { i, tab ->
        drawRoundRect(tab.fill, Offset(80.dp.toPx(), (20 + i * 23).dp.toPx()), Size(16.dp.toPx(), 20.dp.toPx()), CornerRadius(4.dp.toPx()))
    }
    drawRoundRect(c.surface, page, Size(74.dp.toPx(), 82.dp.toPx()), CornerRadius(5.dp.toPx()))
    val owned = setOf(0, 1, 4, 5, 6)
    repeat(9) { i ->
        val at = Offset(page.x + 8.dp.toPx() + (i % 3) * (pocket.width + gap - 1.dp.toPx()), page.y + 6.dp.toPx() + (i / 3) * (pocket.height + gap - 2.dp.toPx()))
        if (i in owned) {
            drawRoundRect(DividerColors[i % DividerColors.size].pale, at, pocket, CornerRadius(3.dp.toPx()))
        } else {
            drawRoundRect(c.textMuted, at, pocket, CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
        }
    }
}
