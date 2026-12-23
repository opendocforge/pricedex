package fr.pepite.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pepite.app.PriceFeedClient
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import java.text.NumberFormat
import uniffi.pricedex_ffi.FfiPriceAccuracy

/** Ce que valent nos cotes face aux ventes suivantes, et comment on le mesure. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PriceAccuracySheet(accuracy: FfiPriceAccuracy, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ObsidianPalette.Surface,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ObsidianPalette.Border) }
    ) {
        PriceAccuracyContent(accuracy)
    }
}

@Composable
internal fun PriceAccuracyContent(accuracy: FfiPriceAccuracy) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Heading(stringResource(R.string.accuracy_title), large = true)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(percent(accuracy.medianPercent), style = MaterialTheme.typography.displayMedium, color = ObsidianPalette.TextPrimary)
            Text(
                stringResource(R.string.accuracy_sentence, accuracy.medianPercent.toInt()),
                style = MaterialTheme.typography.bodyLarge,
                color = ObsidianPalette.TextPrimary
            )
            Text(period(accuracy), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
        }
        if (accuracy.levels.isNotEmpty()) {
            Column {
                Heading(stringResource(R.string.accuracy_by_level))
                accuracy.levels.forEachIndexed { index, level ->
                    if (index > 0) HorizontalDivider(color = ObsidianPalette.BorderSubtle)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ConfidenceBars(level.level.toInt(), ObsidianPalette.TextPrimary, 14.dp)
                        Text(level.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = ObsidianPalette.TextPrimary)
                        Text(
                            percent(level.medianPercent),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                    }
                }
            }
        }
        Paragraph(stringResource(R.string.accuracy_method_title), stringResource(R.string.accuracy_method))
        Paragraph(stringResource(R.string.accuracy_limits_title), stringResource(R.string.accuracy_limits))
    }
}

@Composable
private fun Heading(text: String, large: Boolean = false) {
    Text(
        text,
        style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = ObsidianPalette.TextPrimary,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun Paragraph(title: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Heading(title)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary)
    }
}

/** « 23 % » ou « 23% », selon la langue du téléphone. */
private fun percent(value: UInt): String = NumberFormat.getPercentInstance().format(value.toLong() / 100.0)

@Composable
private fun period(accuracy: FfiPriceAccuracy): String {
    val compared = NumberFormat.getIntegerInstance().format(accuracy.compared.toLong())
    val from = PriceFeedClient.formatLongDate(accuracy.fromDay) ?: accuracy.fromDay
    val to = PriceFeedClient.formatLongDate(accuracy.toDay) ?: accuracy.toDay
    return if (from == to) stringResource(R.string.accuracy_one_day, compared, to) else stringResource(R.string.accuracy_days, compared, from, to)
}
