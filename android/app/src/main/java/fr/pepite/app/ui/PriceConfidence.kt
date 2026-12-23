package fr.pepite.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiPriceConfidence

/** Trois barres qui montent, pleines selon le niveau. Sans couleur : lisible sur tous les fonds et par tous. */
@Composable
internal fun ConfidenceBars(level: Int, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val gap = this.size.width * 0.14f
        val width = (this.size.width - 2 * gap) / 3
        repeat(3) { i ->
            val height = this.size.height * (0.44f + 0.28f * i)
            drawRoundRect(
                if (i < level) color else color.copy(alpha = 0.28f),
                topLeft = Offset(i * (width + gap), this.size.height - height),
                size = Size(width, height),
                cornerRadius = CornerRadius(width * 0.3f)
            )
        }
    }
}

/** À côté d'un prix, dans une liste : les barres seules, lues « Cote fiable ». */
@Composable
internal fun ConfidenceMark(confidence: FfiPriceConfidence?, color: Color = ObsidianPalette.TextSecondary, size: Dp = 11.dp) {
    if (confidence == null) return
    ConfidenceBars(confidence.level.toInt(), color, size, Modifier.semantics { contentDescription = confidence.label })
}

/** Sous un prix en grand : les barres et le libellé ; un appui dit pourquoi. */
@Composable
internal fun ConfidenceLine(
    confidence: FfiPriceConfidence?,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = ObsidianPalette.TextPrimary
) {
    if (confidence == null) return
    var explained by remember { mutableStateOf(false) }
    Row(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = stringResource(R.string.confidence_why)) { explained = true }
            .heightIn(min = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ConfidenceBars(confidence.level.toInt(), color, 13.dp)
        Text(confidence.label, style = style, color = color, maxLines = 1)
    }
    if (explained) {
        AlertDialog(
            onDismissRequest = { explained = false },
            confirmButton = { TextButton(onClick = { explained = false }) { Text(stringResource(R.string.close)) } },
            title = { Text(confidence.label) },
            text = { Text(confidence.explanation) },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary
        )
    }
}
