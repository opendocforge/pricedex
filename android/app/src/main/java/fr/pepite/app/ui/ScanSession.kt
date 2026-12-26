package fr.pepite.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette

// Scanner une pile de cartes : chaque ajout ramène à la visée, et la séance garde la liste.

/** Carte ajoutée depuis l'ouverture du scanner. */
internal data class ScannedCard(
    val entryId: String,
    val cardId: String,
    val name: String,
    /** Version, langue et état, tels qu'enregistrés. */
    val description: String,
    val imageUrl: String?,
    val quantity: Int,
    val unitCents: Long?,
    val sealed: Boolean = false
)

internal fun List<ScannedCard>.cardCount(): Int = sumOf { it.quantity }

internal fun List<ScannedCard>.totalCents(): Long = sumOf { (it.unitCents ?: 0L) * it.quantity }

/**
 * Après un ajout, la carte est encore devant l'appareil : sans attendre, elle serait photographiée et
 * ajoutée une seconde fois. La prise de vue automatique reprend quand elle est partie, ou quand une
 * autre a pris une place nettement différente.
 */
internal class NextCardGate {
    private var waiting = false
    private var restingAt: List<Offset>? = null
    private var goneSince: Long? = null

    fun arm() {
        waiting = true
        restingAt = null
        goneSince = null
    }

    /** Vrai tant qu'il ne faut pas déclencher. `quad` : coins de la carte vue à l'instant `now` (ms). */
    fun blocks(quad: List<Offset>?, frameWidth: Float, now: Long): Boolean {
        if (!waiting) return false
        if (quad == null) {
            val since = goneSince ?: now.also { goneSince = it }
            waiting = now - since < GONE_MS
            return waiting
        }
        goneSince = null
        val start = restingAt ?: quad.also { restingAt = it }
        val moved = start.zip(quad).maxOf { (a, b) -> (a - b).getDistance() }
        waiting = moved < frameWidth * MOVED_SHARE
        return waiting
    }

    private companion object {
        const val GONE_MS = 350L
        const val MOVED_SHARE = 0.25f
    }
}

/** Bandeau sous l'appareil photo : dernière carte ajoutée, nombre et valeur ; il ouvre la liste. */
@Composable
internal fun ScanSessionStrip(cards: List<ScannedCard>, onOpen: () -> Unit, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    val last = cards.last()
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianPalette.SurfaceElevated,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClickLabel = stringResource(R.string.scan_session_open), onClick = onOpen)
                .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
        ) {
            ScannedThumbnail(last)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(last.name, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sessionSummary(cards), style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary, maxLines = 1)
            }
            TextButton(onClick = onUndo) {
                Text(stringResource(R.string.scan_undo), color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun sessionSummary(cards: List<ScannedCard>): String {
    val count = cards.cardCount()
    val label = pluralStringResource(R.plurals.scan_session_count, count, count)
    return cards.totalCents().takeIf { it > 0L }?.let { "$label, ${formatCents(it)}" } ?: label
}

@Composable
private fun ScannedThumbnail(card: ScannedCard) {
    CardArtworkImage(
        imageUrl = card.imageUrl,
        cardName = card.name,
        cardNumber = "",
        thumbnail = true,
        product = card.sealed,
        modifier = Modifier.width(32.dp).aspectRatio(63f / 88f).clip(RoundedCornerShape(4.dp))
    )
}

/** Liste des cartes de la séance ; chacune peut être retirée de la collection. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScanSessionSheet(
    cards: List<ScannedCard>,
    onRemove: (ScannedCard) -> Unit,
    onOpen: (ScannedCard) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = ObsidianPalette.Background) {
        ScanSessionList(cards, onRemove, onOpen)
    }
}

@Composable
internal fun ScanSessionList(cards: List<ScannedCard>, onRemove: (ScannedCard) -> Unit, onOpen: (ScannedCard) -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(
            stringResource(R.string.scan_session_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary
        )
        Text(
            "${sessionSummary(cards)}. ${stringResource(R.string.scan_session_hint)}",
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary
        )
        Spacer(Modifier.height(12.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
            items(cards.asReversed(), key = { it.entryId }) { card ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onOpen(card) }.padding(vertical = 8.dp)
                ) {
                    ScannedThumbnail(card)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        val times = if (card.quantity > 1) " ×${card.quantity}" else ""
                        Text(card.name + times, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(card.description, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary, maxLines = 1)
                    }
                    Text(
                        card.unitCents?.let { formatCents(it * card.quantity) } ?: "—",
                        color = ObsidianPalette.TextPrimary,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = { onRemove(card) }) {
                        Icon(Icons.Rounded.Close, contentDescription = "${stringResource(R.string.remove)} ${card.name}", tint = ObsidianPalette.TextSecondary)
                    }
                }
            }
        }
    }
}
