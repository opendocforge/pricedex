package fr.pepite.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.AppStyle
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiOwnedCopy

// Fiche carte : les exemplaires possédés et les lignes « libellé … montant ».

/** Prix d'achat moyen d'un exemplaire brut ; `null` si aucun n'est renseigné. */
internal fun averagePurchaseCents(copies: List<FfiOwnedCopy>): Long? {
    val bought = copies.filter { it.gradedLabel == null && (it.purchasePriceCents ?: 0L) > 0L }
    val count = bought.sumOf { it.quantity.toLong() }
    return if (count == 0L) null else bought.sumOf { it.purchasePriceCents!! * it.quantity.toLong() } / count
}

private fun conditionName(code: String): String = when (code) {
    "MT", "M" -> "Mint"
    "NM" -> "Near Mint"
    "EX" -> "Excellent"
    "GD" -> "Good"
    "LP" -> "Light Played"
    "PL" -> "Played"
    "PO" -> "Poor"
    else -> code
}

/** Une ligne « libellé … montant », séparée de la suivante par un filet. */
@Composable
internal fun LedgerRow(label: String, value: String, last: Boolean = false, valueColor: androidx.compose.ui.graphics.Color = ObsidianPalette.TextPrimary) {
    val binder = ObsidianPalette.style == AppStyle.CLASSEUR
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = if (binder) 17.sp else 15.sp, fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = style, color = if (binder) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary, modifier = Modifier.weight(1f))
        Text(value, style = style, fontWeight = if (binder) FontWeight.Bold else FontWeight.SemiBold, color = valueColor, textAlign = TextAlign.End, maxLines = 1)
    }
    if (!last) HorizontalDivider(thickness = if (binder) 2.dp else 1.dp, color = ObsidianPalette.BorderSubtle)
}

/** Les exemplaires de la collection, avec le gain de chacun et ses actions. */
@Composable
internal fun OwnedCopies(detail: FfiCardDetail, onSold: (FfiOwnedCopy) -> Unit, onRemove: (FfiOwnedCopy) -> Unit, modifier: Modifier = Modifier) {
    if (detail.ownedCopies.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (ObsidianPalette.style == AppStyle.BOURSE) 8.dp else 0.dp)) {
        detail.ownedCopies.forEachIndexed { index, copy ->
            when (ObsidianPalette.style) {
                AppStyle.BOURSE -> CopyLine(
                    copy, onSold, onRemove,
                    Modifier.clip(RoundedCornerShape(16.dp)).background(ObsidianPalette.Surface).padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp)
                )
                AppStyle.VITRINE -> {
                    HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.Border)
                    CopyLine(copy, onSold, onRemove, Modifier.padding(vertical = 12.dp))
                }
                AppStyle.CLASSEUR -> {
                    if (index > 0) Spacer(Modifier.height(10.dp))
                    CopyLedger(copy, onSold, onRemove)
                }
            }
        }
    }
}

@Composable
private fun copyTitle(copy: FfiOwnedCopy): String {
    val count = copy.quantity.toInt()
    return pluralStringResource(R.plurals.your_copies, count, count, copy.gradedLabel ?: conditionName(copy.condition))
}

@Composable
private fun boughtLine(copy: FfiOwnedCopy): String {
    val count = copy.quantity.toInt()
    val cents = copy.purchasePriceCents ?: return stringResource(R.string.purchase_price_unknown)
    return pluralStringResource(R.plurals.copies_bought, count, formatCents(cents))
}

@Composable
private fun CopyLine(copy: FfiOwnedCopy, onSold: (FfiOwnedCopy) -> Unit, onRemove: (FfiOwnedCopy) -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(copyTitle(copy), style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary)
            Text(
                boughtLine(copy),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                color = ObsidianPalette.TextPrimary
            )
            Text(listOf(copy.language, copy.finishLabel).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextMuted)
        }
        Column(horizontalAlignment = Alignment.End) {
            val amount = TextStyle(fontFamily = MaterialTheme.typography.bodyLarge.fontFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
            val gain = copy.gainCents
            val value = copy.valueCents
            if (gain != null) Text(formatGain(gain, "EUR"), style = amount, color = gainColor(gain), maxLines = 1)
            // Valeur de la ligne : utile quand elle diffère de la cote affichée en haut.
            if (value != null && (gain == null || copy.quantity > 1u || copy.gradedLabel != null || copy.condition != "NM")) {
                Text(
                    stringResource(R.string.copy_value, formatCents(value)),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = ObsidianPalette.TextSecondary,
                    maxLines = 1
                )
            }
        }
        CopyMenu({ onSold(copy) }, { onRemove(copy) })
    }
}

@Composable
private fun CopyLedger(copy: FfiOwnedCopy, onSold: (FfiOwnedCopy) -> Unit, onRemove: (FfiOwnedCopy) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            listOf(copyTitle(copy), copy.language, copy.finishLabel).joinToString(", "),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
            color = ObsidianPalette.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        CopyMenu({ onSold(copy) }, { onRemove(copy) }, inset = 12.dp)
    }
    val count = copy.quantity.toInt()
    LedgerRow(
        pluralStringResource(R.plurals.bought_label, count),
        copy.purchasePriceCents?.let { formatCents(it) } ?: "—"
    )
    copy.valueCents?.let { LedgerRow(stringResource(R.string.value_label), formatCents(it)) }
    copy.gainCents?.let { LedgerRow(stringResource(R.string.gain_label), formatGain(it, "EUR"), valueColor = gainColor(it)) }
}

@Composable
private fun CopyMenu(onSold: () -> Unit, onRemove: () -> Unit, inset: Dp = 0.dp) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.offset(x = inset)) {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.copy_options), tint = ObsidianPalette.TextSecondary)
        }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = ObsidianPalette.Surface) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.mark_sold_f), color = ObsidianPalette.TextPrimary) },
                leadingIcon = { Icon(Icons.Rounded.Sell, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(20.dp)) },
                onClick = { open = false; onSold() }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.remove_from_collection), color = ObsidianPalette.Danger) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = ObsidianPalette.Danger, modifier = Modifier.size(20.dp)) },
                onClick = { open = false; onRemove() }
            )
        }
    }
}

/** Barre du bas : « Ajouter » partout ; le Classeur y met aussi « Je l'ai vendue ». */
@Composable
internal fun CardActionBar(copies: List<FfiOwnedCopy>, onAdd: () -> Unit, onSold: (FfiOwnedCopy) -> Unit) {
    val style = ObsidianPalette.style
    val binder = style == AppStyle.CLASSEUR
    val shape = RoundedCornerShape(if (binder) 12.dp else 28.dp)
    val label = TextStyle(fontFamily = MaterialTheme.typography.bodyLarge.fontFamily, fontSize = if (style == AppStyle.BOURSE) 16.sp else 17.sp, fontWeight = FontWeight.Bold)
    Column(Modifier.fillMaxWidth().background(if (binder) ObsidianPalette.Surface else ObsidianPalette.Background)) {
        if (style == AppStyle.BOURSE) HorizontalDivider(thickness = 1.dp, color = ObsidianPalette.BorderSubtle)
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (binder && copies.isNotEmpty()) {
                Box(Modifier.weight(1f)) {
                    var choosing by remember { mutableStateOf(false) }
                    OutlinedButton(
                        onClick = { if (copies.size == 1) onSold(copies.first()) else choosing = true },
                        shape = shape,
                        border = androidx.compose.foundation.BorderStroke(2.dp, ObsidianPalette.Accent),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ObsidianPalette.TextPrimary),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.fillMaxWidth().height(54.dp)
                    ) { Text(stringResource(R.string.i_sold_it), style = label, maxLines = 1) }
                    // Plusieurs lignes d'exemplaires : demander laquelle est partie.
                    DropdownMenu(choosing, onDismissRequest = { choosing = false }, containerColor = ObsidianPalette.Surface) {
                        copies.forEach { copy ->
                            DropdownMenuItem(
                                text = { Text("${copyTitle(copy)}, ${copy.language}", color = ObsidianPalette.TextPrimary) },
                                onClick = { choosing = false; onSold(copy) }
                            )
                        }
                    }
                }
            }
            Button(
                onClick = onAdd,
                shape = shape,
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
                modifier = Modifier.weight(1f).height(54.dp)
            ) {
                Text(
                    stringResource(
                        when {
                            copies.isEmpty() -> R.string.add_to_my_collection
                            binder -> R.string.add_duplicate
                            else -> R.string.add_another_copy
                        }
                    ),
                    style = label,
                    maxLines = 1
                )
            }
        }
    }
}
