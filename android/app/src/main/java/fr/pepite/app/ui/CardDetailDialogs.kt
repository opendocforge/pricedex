package fr.pepite.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiBinder
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardDetail

/** Centimes saisis au clavier (« 12,50 » ou « 12.50 ») ; `null` si le champ est vide ou illisible. */
internal fun parseEuroCents(text: String): Long? =
    text.trim().replace(',', '.').toDoubleOrNull()?.let { kotlin.math.round(it * 100.0).toLong().coerceAtLeast(0L) }

private fun priceText(cents: Long?): String = cents?.takeIf { it > 0L }?.let { String.format("%.2f", it / 100.0) }.orEmpty()

@Composable
internal fun FieldLabel(text: String) {
    Text(text, fontSize = 12.sp, color = ObsidianPalette.TextSecondary)
}

@Composable
internal fun Choice(label: String, active: Boolean, modifier: Modifier = Modifier, description: String? = null, onClick: () -> Unit) {
    Surface(
        selected = active,
        onClick = onClick,
        modifier = modifier.heightIn(min = 36.dp),
        shape = RoundedCornerShape(8.dp),
        color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
        border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
    ) {
        Box(Modifier.padding(horizontal = 9.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary,
                maxLines = 1,
                modifier = if (description == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = description }
            )
        }
    }
}

/** Prix proposé pour une version dans un état donné, d'après sa cote. */
internal fun suggestedCents(detail: FfiCardDetail, finish: String, condition: String): Long? {
    val price = detail.variantPrices.find { it.finish == finish }?.priceCents?.takeIf { it > 0L } ?: return null
    val percent = detail.conditionPrices.find { it.condition == condition }?.multiplierPercent?.toLong() ?: 100L
    return (price * percent + 50L) / 100L
}

/** Ajout d'un exemplaire : langue, état, version, note, classeur, quantité et prix payé. */
@Composable
internal fun AddCopyDialog(
    detail: FfiCardDetail,
    binders: List<FfiBinder>,
    onAdd: (FfiAddCardRequest) -> Unit,
    onDismiss: () -> Unit,
    initialLanguage: String = defaultAddLanguage(LocalContext.current, detail.card.setId),
    initialFinish: String = detail.defaultFinish,
    initialGrade: SlabChoice? = null,
    notes: String? = null
) {
    val card = detail.card
    var language by remember { mutableStateOf(initialLanguage) }
    var finish by remember { mutableStateOf(initialFinish) }
    var condition by remember { mutableStateOf("NM") }
    var quantity by remember { mutableIntStateOf(1) }
    val readGrade = initialGrade?.takeIf { it.grade != null }
    var grade by remember { mutableStateOf(readGrade) }
    var binderId by remember { mutableStateOf<String?>(null) }
    // Carte gradée : sa cote, ou rien ; jamais le prix de la carte nue.
    var paid by remember {
        mutableStateOf(
            priceText(
                if (readGrade == null) suggestedCents(detail, initialFinish, "NM") else detail.gradedPrice(readGrade)?.estimatedEurCents
            )
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianPalette.Surface,
        titleContentColor = ObsidianPalette.TextPrimary,
        title = { Text(stringResource(R.string.add_item, card.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FieldLabel(stringResource(R.string.language_free))
                LanguageChoices(copyLanguages(card.setId, initialLanguage), language) { language = it }
                FieldLabel(stringResource(R.string.condition))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    detail.conditionPrices.forEach { option ->
                        Choice(option.condition, condition == option.condition, Modifier.weight(1f)) {
                            condition = option.condition
                            // Sans cote, l'état ne propose aucun prix : ne pas écrire « 0,00 ».
                            suggestedCents(detail, finish, condition)?.let { paid = priceText(it) }
                        }
                    }
                }
                if (detail.variantPrices.size > 1) {
                    FieldLabel(stringResource(R.string.variant))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(detail.variantPrices) { option ->
                            Choice(option.label, finish == option.finish) {
                                finish = option.finish
                                // Une version sans cote : mieux vaut un champ vide que le prix d'une autre.
                                paid = priceText(suggestedCents(detail, finish, condition))
                            }
                        }
                    }
                }
                FieldLabel(stringResource(R.string.quantity))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..4).forEach { q -> Choice("×$q", quantity == q, Modifier.weight(1f)) { quantity = q } }
                }
                FieldLabel(stringResource(R.string.grading_optional))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { Choice(stringResource(R.string.raw), grade == null) { grade = null } }
                    // La note lue par le scanner d'abord : elle porte aussi le certificat.
                    val options = listOfNotNull(readGrade) + USUAL_GRADES
                    items(options.distinctBy { it.title }) { option -> Choice(option.title, grade?.title == option.title) { grade = option } }
                }
                if (binders.isNotEmpty()) {
                    FieldLabel(stringResource(R.string.binder_optional))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item { Choice(stringResource(R.string.none), binderId == null) { binderId = null } }
                        items(binders) { binder -> Choice(binder.name, binderId == binder.id) { binderId = binder.id } }
                    }
                }
                OutlinedTextField(
                    value = paid,
                    onValueChange = { paid = it },
                    label = { Text(stringResource(R.string.price_paid_eur)) },
                    placeholder = { Text(stringResource(R.string.price_paid_card_hint), fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Choice(stringResource(R.string.zero_booster), parseEuroCents(paid) == 0L, Modifier.weight(1f)) { paid = "0.00" }
                    suggestedCents(detail, finish, "NM")?.let { market ->
                        Choice(stringResource(R.string.market_price_value, formatCents(market)), parseEuroCents(paid) == market, Modifier.weight(1f)) {
                            paid = priceText(market)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onAdd(
                        FfiAddCardRequest(
                            catalogId = card.id,
                            binderId = binderId,
                            language = language,
                            finish = finish,
                            condition = condition,
                            gradedCompany = grade?.company,
                            gradedScore = grade?.grade,
                            gradedCert = grade?.cert,
                            quantity = quantity.toUInt(),
                            purchasePriceCents = parseEuroCents(paid),
                            purchaseCurrency = "EUR",
                            notes = notes
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent)
            ) { Text(stringResource(R.string.add), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextSecondary) }
        }
    )
}

/** « Marquer comme vendue », avec les frais, pour le profit net réel. */
@Composable
internal fun SoldCopyDialog(suggestedCents: Long, onConfirm: (soldCents: Long, feesCents: Long) -> Unit, onDismiss: () -> Unit) {
    var price by remember { mutableStateOf(String.format("%.2f", suggestedCents / 100.0)) }
    var fees by remember { mutableStateOf("0.00") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianPalette.Surface,
        titleContentColor = ObsidianPalette.TextPrimary,
        textContentColor = ObsidianPalette.TextSecondary,
        title = { Text(stringResource(R.string.mark_sold_f)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.sold_dialog_help))
                OutlinedTextField(
                    value = price,
                    onValueChange = { price = it },
                    label = { Text(stringResource(R.string.sold_price_eur)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                OutlinedTextField(
                    value = fees,
                    onValueChange = { fees = it },
                    label = { Text(stringResource(R.string.fees_eur)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(parseEuroCents(price) ?: suggestedCents, parseEuroCents(fees) ?: 0L) }) {
                Text(stringResource(R.string.confirm), color = ObsidianPalette.Accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = ObsidianPalette.TextSecondary) }
        }
    )
}

/** La carte en plein écran ; toucher n'importe où la referme. */
@Composable
internal fun FullscreenCard(card: FfiCard, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(ObsidianPalette.Backdrop.copy(alpha = 0.94f)).clickable(onClick = onDismiss).padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            CardArtworkImage(
                imageUrl = card.imageUrl,
                cardName = card.name,
                cardNumber = card.number,
                thumbnail = false,
                modifier = Modifier.fillMaxWidth(0.92f).aspectRatio(1f / CARD_RATIO).clip(RoundedCornerShape(20.dp))
            )
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 4.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = Color.White)
            }
        }
    }
}
