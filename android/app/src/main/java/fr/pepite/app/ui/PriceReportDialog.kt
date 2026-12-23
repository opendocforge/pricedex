package fr.pepite.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.pepite.app.PriceReportReason
import fr.pepite.app.PriceReports
import fr.pepite.app.R
import fr.pepite.app.ReportedPrice
import fr.pepite.app.ui.theme.ObsidianPalette

/** « Signaler une erreur de prix », puis le merci une fois le formulaire envoyé. */
@Composable
internal fun PriceReportLink(price: ReportedPrice, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var asking by rememberSaveable(price.catalogId) { mutableStateOf(false) }
    var sent by rememberSaveable(price.catalogId) { mutableStateOf(false) }
    if (sent) {
        Text(
            stringResource(R.string.report_sent),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary,
            modifier = modifier.padding(vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }
        )
    } else {
        Text(
            stringResource(R.string.report_price_error),
            style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
            color = ObsidianPalette.TextSecondary,
            modifier = modifier.clip(RoundedCornerShape(6.dp)).clickable { asking = true }.padding(vertical = 14.dp)
        )
    }
    if (asking) {
        PriceReportDialog(
            price,
            onSend = { reason, expectedCents, comment ->
                PriceReports.send(context, PriceReports.body(price, reason, expectedCents, comment))
                asking = false
                sent = true
            },
            onDismiss = { asking = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PriceReportDialog(price: ReportedPrice, onSend: (PriceReportReason, Long?, String) -> Unit, onDismiss: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf<PriceReportReason?>(null) }
    var expected by rememberSaveable { mutableStateOf("") }
    var comment by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianPalette.Surface,
        titleContentColor = ObsidianPalette.TextPrimary,
        textContentColor = ObsidianPalette.TextSecondary,
        title = { Text(stringResource(R.string.report_price_error)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    price.shownCents?.takeIf { it > 0L }?.let { stringResource(R.string.report_shown, price.name, formatEuroCents(it)) } ?: price.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                FieldLabel(stringResource(R.string.report_question))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PriceReportReason.entries.forEach { option ->
                        Choice(stringResource(option.label), reason == option) { reason = option }
                    }
                }
                OutlinedTextField(
                    value = expected,
                    onValueChange = { expected = it },
                    label = { Text(stringResource(R.string.report_expected)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it.take(PriceReports.MAX_COMMENT) },
                    label = { Text(stringResource(R.string.report_comment)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(stringResource(R.string.report_privacy), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
            }
        },
        confirmButton = {
            TextButton(onClick = { reason?.let { onSend(it, parseEuroCents(expected), comment) } }, enabled = reason != null) {
                Text(stringResource(R.string.report_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextSecondary) }
        }
    )
}
