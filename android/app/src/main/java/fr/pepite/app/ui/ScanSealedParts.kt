package fr.pepite.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiGradedEstimate
import uniffi.pricedex_ffi.FfiSealedCandidate
import uniffi.pricedex_ffi.FfiSlabLabel
import uniffi.pricedex_ffi.PriceDexEngine

// Ce que le scanner reconnaît en plus d'une carte nue : boîtiers de gradation et produits scellés.

/** Gradation retenue pour la carte scannée. `grade` vide : à choisir avant d'ajouter. */
internal data class SlabChoice(val company: String, val grade: Float?, val cert: String?) {
    val title: String get() = if (grade == null) company else "$company ${gradeText(grade)}"
}

internal fun FfiSlabLabel.toChoice() = SlabChoice(company, grade, certNumber)

/** Écrite comme sur les étiquettes : 10, 9.5. */
internal fun gradeText(grade: Float): String = if (grade % 1f == 0f) grade.toInt().toString() else grade.toString()

/** Cote de la carte dans la note retenue. */
internal fun FfiCardDetail.gradedPrice(slab: SlabChoice): FfiGradedEstimate? =
    gradedEstimates.find { it.company == slab.company && it.grade == slab.grade }

/** Notes proposées à l'ajout, même pour une carte sans cote. */
internal val USUAL_GRADES = listOf("PSA" to 9f, "PSA" to 10f, "PCA" to 9.5f, "BGS" to 9.5f, "CGC" to 10f)
    .map { (company, grade) -> SlabChoice(company, grade, null) }

private val GRADES = listOf(10f, 9.5f, 9f, 8.5f, 8f, 7.5f, 7f, 6f, 5f, 4f, 3f, 2f, 1f)

/** Société et certificat lus sur l'étiquette, note à confirmer ou à corriger. */
@Composable
internal fun SlabPicker(read: FfiSlabLabel, slab: SlabChoice?, onChange: (SlabChoice?) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = read.certNumber?.let { stringResource(R.string.scan_slab_cert, read.company, it) }
                ?: stringResource(R.string.scan_slab, read.company),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = ObsidianPalette.TextPrimary
        )
        if (slab != null && slab.grade == null) {
            Text(
                stringResource(R.string.scan_slab_pick_grade),
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextSecondary
            )
        }
        Spacer(Modifier.height(8.dp))
        // La note lue en premier, pour la voir sans faire défiler.
        val grades = remember(read) { read.grade?.let { g -> listOf(g) + (GRADES - g) } ?: GRADES }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            grades.forEach { g -> Choice(gradeText(g), slab?.grade == g) { onChange(read.toChoice().copy(grade = g)) } }
            Choice(stringResource(R.string.scan_not_graded), slab == null) { onChange(null) }
        }
    }
}

/** Boîte, coffret, booster ou tin reconnu sur la photo. */
@Composable
internal fun SealedResultPanel(
    engine: PriceDexEngine,
    candidates: List<FfiSealedCandidate>,
    onRescan: () -> Unit,
    onOpenSealed: (String) -> Unit,
    onAdded: (ScannedCard) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chosen by remember(candidates) { mutableStateOf(candidates.first()) }
    var showOthers by remember(candidates) { mutableStateOf(candidates.first().confidence < SURE_CONFIDENCE) }
    var adding by remember { mutableStateOf(false) }
    var addError by remember { mutableStateOf<String?>(null) }
    val product = chosen.product
    val others = candidates.filterNot { it.product.id == product.id }

    fun add() {
        if (adding) return
        adding = true
        scope.launch {
            runCatching {
                onEngine {
                    engine.addSealedToCollection(
                        FfiAddSealedRequest(
                            catalogId = product.id,
                            language = product.language,
                            quantity = 1u,
                            purchasePriceCents = null,
                            purchaseCurrency = "EUR",
                            notes = null
                        )
                    )
                }
            }.onSuccess { entryId ->
                onAdded(
                    ScannedCard(
                        entryId = entryId,
                        cardId = product.id,
                        name = product.name,
                        description = context.getString(R.string.scan_sealed_kind),
                        imageUrl = sealedImageUrl(product.id),
                        quantity = 1,
                        unitCents = product.marketPriceEurCents,
                        sealed = true
                    )
                )
            }.onFailure {
                adding = false
                addError = context.getString(R.string.err_add_failed_detail, it.message ?: it.javaClass.simpleName)
            }
        }
    }

    ResultSheet(
        modifier,
        footer = {
            Button(
                onClick = ::add,
                enabled = !adding,
                colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(stringResource(R.string.add), fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            addError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.Danger, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    ) {
        CardArtworkImage(
            imageUrl = sealedImageUrl(product.id),
            cardName = product.name,
            cardNumber = "",
            thumbnail = false,
            product = true,
            modifier = Modifier.fillMaxWidth().height(if (showOthers) 120.dp else 190.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            product.name,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Text(
            product.marketPriceEurCents?.let { formatCents(it) } ?: stringResource(R.string.scan_no_price),
            style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        if (chosen.confidence < SURE_CONFIDENCE) {
            Text(
                stringResource(R.string.scan_sealed_unsure),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianPalette.Accent,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (others.isNotEmpty()) {
            TextButton(onClick = { showOthers = !showOthers }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.scan_sealed_wrong), color = ObsidianPalette.TextSecondary, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showOthers) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                others.take(4).forEach { other ->
                    AlternativeRow(
                        title = other.product.name,
                        subtitle = other.product.marketPriceEurCents?.let { formatCents(it) } ?: stringResource(R.string.scan_no_price),
                        imageUrl = sealedImageUrl(other.product.id),
                        product = true,
                        onClick = {
                            chosen = other
                            showOthers = false
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            SecondaryAction(stringResource(R.string.scan_photo_rescan), onRescan, Modifier.weight(1f))
            SecondaryAction(stringResource(R.string.scan_photo_details), { onOpenSealed(product.id) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SecondaryAction(label: String, onClick: () -> Unit, modifier: Modifier) {
    OutlinedButton(onClick, modifier, shape = RoundedCornerShape(50), border = BorderStroke(1.dp, ObsidianPalette.Border)) {
        Text(label, color = ObsidianPalette.TextPrimary)
    }
}
