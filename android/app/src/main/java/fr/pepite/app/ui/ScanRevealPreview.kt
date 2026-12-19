package fr.pepite.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCard

/** Choix de l'animation du scanner : trois pastilles, la description de celle choisie. */
@Composable
internal fun RevealStylePicker(selected: RevealStyle, onSelect: (RevealStyle) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            RevealStyle.entries.forEach { style ->
                val active = style == selected
                Surface(
                    onClick = { onSelect(style) },
                    shape = RoundedCornerShape(50),
                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.SurfaceElevated,
                    border = if (active) null else BorderStroke(1.dp, ObsidianPalette.Border),
                    modifier = Modifier.weight(1f).semantics { this.selected = active }
                ) {
                    Text(
                        text = stringResource(style.labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) ObsidianPalette.OnAccent else ObsidianPalette.TextSecondary,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 9.dp)
                    )
                }
            }
        }
        Text(
            text = stringResource(selected.descriptionRes),
            style = MaterialTheme.typography.bodySmall,
            color = ObsidianPalette.TextMuted
        )
    }
}

/**
 * Aperçu des animations sans scanner : la carte la plus chère de la collection (ou une carte du
 * catalogue) apparaît dans le style choisi ; on peut changer de style, rejouer, puis garder.
 */
@Composable
internal fun RevealPreviewDialog(
    initial: RevealStyle,
    sampleCard: FfiCard?,
    onKeep: (RevealStyle) -> Unit,
    onDismiss: () -> Unit
) {
    var style by remember { mutableStateOf(initial) }
    var replay by remember { mutableIntStateOf(0) }
    val key = "${style.key}-$replay"
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = ObsidianPalette.Surface,
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.reveal_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary
                )
                Box(
                    modifier = Modifier.fillMaxWidth().height(310.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CardReveal(
                        revealKey = key,
                        style = style,
                        modifier = Modifier.width(166.dp).aspectRatio(63f / 88f)
                    ) {
                        CardArtworkImage(
                            imageUrl = sampleCard?.imageUrl,
                            cardName = sampleCard?.nameFr ?: stringResource(R.string.app_name),
                            cardNumber = sampleCard?.number ?: "",
                            thumbnail = false,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))
                        )
                    }
                    PepiteBadge(
                        revealKey = key,
                        delayMillis = style.badgeDelayMillis(),
                        modifier = Modifier.align(Alignment.TopCenter).offset(x = 64.dp, y = 22.dp)
                    )
                }
                val cents = animatedCents(sampleCard?.marketPriceEurCents?.takeIf { it > 0L } ?: 4_990L, key, style.priceDelayMillis())
                Text(
                    text = formatMoney(cents ?: 0L, "EUR"),
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary
                )
                RevealStylePicker(selected = style) {
                    style = it
                    replay++
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { replay++ }) {
                        Text(stringResource(R.string.reveal_replay), color = ObsidianPalette.TextSecondary)
                    }
                    Button(
                        onClick = {
                            onKeep(style)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent)
                    ) {
                        Text(stringResource(R.string.reveal_keep), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
