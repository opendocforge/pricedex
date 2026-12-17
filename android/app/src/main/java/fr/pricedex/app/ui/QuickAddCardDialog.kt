package fr.pricedex.app.ui

import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.ui.theme.ObsidianPalette

/**
 * Dialogue rapide d'ajout de carte permettant de saisir le prix payé réel (€),
 * la langue (FR/EN/JP), l'état (MT/NM/EX/GD/LP) et la quantité avant ajout.
 */
@Composable
fun QuickAddCardDialog(
    cardName: String,
    cardNumber: String,
    defaultLanguage: String = "FR",
    marketPriceEurCents: Long? = null,
    onDismiss: () -> Unit,
    onConfirm: (language: String, condition: String, quantity: UInt, purchasePriceCents: Long?) -> Unit
) {
    var language by remember(cardName, defaultLanguage) { mutableStateOf(defaultLanguage.ifBlank { "FR" }) }
    var condition by remember(cardName) { mutableStateOf("NM") }
    var quantity by remember(cardName) { mutableIntStateOf(1) }
    var priceText by remember(cardName, marketPriceEurCents) {
        mutableStateOf(
            marketPriceEurCents?.takeIf { it > 0L }?.let { String.format("%.2f", it / 100.0) } ?: ""
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianPalette.Surface,
        titleContentColor = ObsidianPalette.TextPrimary,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = cardName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("#$cardNumber")
                        marketPriceEurCents?.takeIf { it > 0L }?.let {
                            append(" · Cote ${String.format("%.2f €", it / 100.0)}")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { priceText = it },
                    label = { Text(stringResource(R.string.unit_price_paid_eur)) },
                    placeholder = { Text(stringResource(R.string.price_paid_card_hint), fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianPalette.ChampagneGold,
                        unfocusedBorderColor = ObsidianPalette.Border,
                        focusedTextColor = ObsidianPalette.TextPrimary,
                        unfocusedTextColor = ObsidianPalette.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // Raccourcis rapides : 0 € (tirée en booster) / Cote marché / Effacer
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        onClick = { priceText = "0.00" },
                        shape = RoundedCornerShape(8.dp),
                        color = if (priceText == "0.00" || priceText == "0") ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, if (priceText == "0.00" || priceText == "0") ObsidianPalette.Emerald else ObsidianPalette.Border),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.zero_booster), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = ObsidianPalette.EmeraldBright)
                        }
                    }
                    if (marketPriceEurCents != null && marketPriceEurCents > 0L) {
                        Surface(
                            onClick = { priceText = String.format("%.2f", marketPriceEurCents / 100.0) },
                            shape = RoundedCornerShape(8.dp),
                            color = ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, ObsidianPalette.Border),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.market_price_value, String.format("%.2f €", marketPriceEurCents / 100.0)), fontSize = 11.sp, color = ObsidianPalette.TextSecondary, maxLines = 1)
                            }
                        }
                    }
                }

                Text(stringResource(R.string.language), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("FR", "EN", "JP").forEach { code ->
                        val active = language == code
                        Surface(
                            onClick = { language = code },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) ObsidianPalette.EmeraldTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.Emerald else ObsidianPalette.Border)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(code, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (active) ObsidianPalette.EmeraldBright else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                }

                Text(stringResource(R.string.condition), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("MT", "NM", "EX", "GD", "LP").forEach { cond ->
                        val active = condition == cond
                        Surface(
                            onClick = { condition = cond },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(cond, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                }

                Text(stringResource(R.string.quantity), fontSize = 11.sp, color = ObsidianPalette.TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3, 4).forEach { q ->
                        val active = quantity == q
                        Surface(
                            onClick = { quantity = q },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text("×$q", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = priceText.trim()
                    val cents = if (trimmed.isEmpty()) {
                        null
                    } else {
                        trimmed.replace(',', '.').toDoubleOrNull()?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }
                    }
                    onConfirm(language, condition, quantity.toUInt(), cents)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianPalette.ChampagneGold,
                    contentColor = ObsidianPalette.Background
                )
            ) {
                Text(stringResource(R.string.add), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = ObsidianPalette.TextMuted)
            }
        }
    )
}
