package fr.pepite.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import java.io.IOException
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiException
import uniffi.pricedex_ffi.FfiImportItem
import uniffi.pricedex_ffi.FfiImportRow
import uniffi.pricedex_ffi.PriceDexEngine

/** Types proposés par le sélecteur : beaucoup d'applications rangent leurs CSV sous un type générique. */
private val COLLECTION_FILES = arrayOf(
    "text/*",
    "application/vnd.ms-excel",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.oasis.opendocument.spreadsheet",
    "application/octet-stream"
)

private fun Context.readBytes(uri: Uri): ByteArray =
    contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException(uri.lastPathSegment)

private fun Throwable.shown(): String = when (this) {
    is FfiException.InvalidArgument -> msg
    is FfiException.Database -> msg
    else -> message ?: javaClass.simpleName
}

/** Importer une collection venue d'ailleurs : choisir le fichier, relire, ajouter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionImportSheet(engine: PriceDexEngine, onImported: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<ImportReview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf<Int?>(null) }

    fun read(bytes: () -> ByteArray) {
        busy = true
        error = null
        scope.launch {
            runCatching { onEngine { engine.readCollectionFile(bytes()) } }
                .onSuccess { rows ->
                    if (rows.isEmpty()) error = context.getString(R.string.import_empty) else review = ImportReview(rows)
                }
                .onFailure { error = context.getString(R.string.import_read_error, it.shown()) }
            busy = false
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) read { context.readBytes(uri) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ObsidianPalette.Background
    ) {
        val current = review
        val count = added
        when {
            count != null -> ImportDone(count, current?.let { it.rows.size - it.kept.size } ?: 0, onDismiss)
            current == null -> ImportStart(
                busy = busy,
                error = error,
                onPick = { picker.launch(COLLECTION_FILES) },
                onPaste = { text -> read { text.toByteArray() } }
            )
            else -> ImportReviewContent(
                review = current,
                busy = busy,
                error = error,
                onChange = { review = it },
                onRestart = {
                    review = null
                    error = null
                },
                onImport = {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching { onEngine { engine.importCollectionRows(current.keptRows()) } }
                            .onSuccess {
                                added = current.cardCount
                                onImported()
                            }
                            .onFailure { error = it.shown() }
                        busy = false
                    }
                }
            )
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ObsidianPalette.TextPrimary)
}

@Composable
private fun ActionButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun QuietButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(label, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ImportStart(busy: Boolean, error: String?, onPick: () -> Unit, onPaste: (String) -> Unit) {
    var pasting by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp).imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SheetTitle(stringResource(R.string.import_title))
        Text(stringResource(R.string.import_intro), style = MaterialTheme.typography.bodyLarge, color = ObsidianPalette.TextPrimary)
        Text(stringResource(R.string.import_columns), style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary)
        if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.Danger)
        Spacer(Modifier.height(4.dp))
        when {
            busy -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 52.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = ObsidianPalette.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.import_reading), color = ObsidianPalette.TextPrimary)
            }
            pasting -> {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.import_paste_hint)) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                ActionButton(stringResource(R.string.import_read_paste), text.isNotBlank()) { onPaste(text) }
                QuietButton(stringResource(R.string.import_pick_file), onPick)
            }
            else -> {
                ActionButton(stringResource(R.string.import_pick_file), true, onPick)
                QuietButton(stringResource(R.string.import_paste)) { pasting = true }
            }
        }
    }
}

@Composable
internal fun ImportReviewContent(
    review: ImportReview,
    busy: Boolean,
    error: String?,
    onChange: (ImportReview) -> Unit,
    onRestart: () -> Unit,
    onImport: () -> Unit
) {
    var stage by remember {
        mutableStateOf(ImportStage.entries.firstOrNull { review.lines(it).isNotEmpty() } ?: ImportStage.READY)
    }
    Column(Modifier.fillMaxHeight()) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            SheetTitle(stringResource(R.string.import_title))
            Spacer(Modifier.height(12.dp))
            StageTabs(review, stage) { stage = it }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
            val lines = review.lines(stage)
            when (stage) {
                ImportStage.READY -> items(lines, key = { it }) { i ->
                    ReadyRow(review.rows[i], i in review.kept) { onChange(review.toggle(i)) }
                }
                ImportStage.CHECK -> {
                    item(key = "aide") {
                        Hint(stringResource(if (lines.isEmpty()) R.string.import_all_checked else R.string.import_check_hint))
                        if (lines.size > 1) {
                            TextButton(onClick = { onChange(review.acceptAll()) }, contentPadding = PaddingValues(0.dp)) {
                                Text(stringResource(R.string.import_accept_all), color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    items(lines, key = { it }) { i -> CheckRow(review.rows[i]) { onChange(review.choose(i, it)) } }
                }
                ImportStage.MISSING -> {
                    item(key = "aide") { Hint(stringResource(R.string.import_missing_hint)) }
                    items(lines, key = { it }) { i -> WrittenLine(review.rows[i], Modifier.padding(vertical = 10.dp)) }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().background(ObsidianPalette.Background).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 20.dp)
        ) {
            if (error != null) Text(error, color = ObsidianPalette.Danger, modifier = Modifier.padding(bottom = 8.dp))
            ActionButton(
                pluralStringResource(R.plurals.import_add, review.cardCount, review.cardCount),
                enabled = !busy && review.cardCount > 0,
                onClick = onImport
            )
            QuietButton(stringResource(R.string.import_other_file), onRestart)
        }
    }
}

@Composable
private fun StageTabs(review: ImportReview, selected: ImportStage, onSelect: (ImportStage) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(ObsidianPalette.SurfaceElevated).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ImportStage.entries.forEach { stage ->
            val label = stringResource(
                when (stage) {
                    ImportStage.READY -> R.string.import_ready
                    ImportStage.CHECK -> R.string.import_check
                    ImportStage.MISSING -> R.string.import_missing
                }
            )
            val active = stage == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) ObsidianPalette.Background else ObsidianPalette.SurfaceElevated)
                    .selectable(selected = active, role = Role.Tab) { onSelect(stage) }
                    .padding(vertical = 8.dp)
            ) {
                Text(
                    review.lines(stage).size.toString(),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = ObsidianPalette.TextPrimary
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextSecondary, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
private fun WrittenLine(row: FfiImportRow, modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.import_line, row.line.toInt(), row.written),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = ObsidianPalette.TextPrimary,
        modifier = modifier
    )
}

@Composable
private fun ReadyRow(row: FfiImportRow, kept: Boolean, onToggle: () -> Unit) {
    val item = row.item ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = kept, role = Role.Checkbox) { onToggle() }
            .padding(vertical = 8.dp)
    ) {
        CardArtworkImage(
            imageUrl = item.imageUrl ?: sealedImageUrl(item.catalogId).takeIf { item.itemKind != "card" },
            cardName = "",
            cardNumber = "",
            compactPlaceholder = true,
            product = item.itemKind != "card",
            modifier = Modifier.width(36.dp).aspectRatio(63f / 88f).clip(RoundedCornerShape(4.dp))
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            val times = if (row.quantity > 1u) " ×${row.quantity}" else ""
            Text(item.name + times, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.origin.isNotEmpty()) {
                Text(item.origin, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                if (item.alreadyOwned) stringResource(R.string.import_already_owned) else item.details,
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianPalette.TextSecondary,
                maxLines = 1
            )
        }
        Icon(
            if (kept) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (kept) ObsidianPalette.Accent else ObsidianPalette.TextMuted
        )
    }
}

/** Ligne incertaine : ce qui est écrit, puis les cartes possibles à toucher. */
@Composable
private fun CheckRow(row: FfiImportRow, onChoose: (FfiImportItem) -> Unit) {
    Column(Modifier.padding(vertical = 10.dp)) {
        WrittenLine(row)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.candidates(), key = { it.catalogId }) { item ->
                val label = stringResource(R.string.import_choose, item.name, item.origin)
                Column(
                    Modifier
                        .width(92.dp)
                        .clickable(role = Role.Button) { onChoose(item) }
                        .clearAndSetSemantics { contentDescription = label }
                ) {
                    CardArtworkImage(
                        imageUrl = item.imageUrl ?: sealedImageUrl(item.catalogId).takeIf { item.itemKind != "card" },
                        cardName = item.name,
                        cardNumber = "",
                        product = item.itemKind != "card",
                        modifier = Modifier.fillMaxWidth().aspectRatio(63f / 88f).clip(RoundedCornerShape(6.dp))
                    )
                    Text(
                        item.origin.ifEmpty { item.name },
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianPalette.TextSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun ImportDone(cards: Int, left: Int, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = ObsidianPalette.Gain, modifier = Modifier.size(48.dp))
        Text(
            pluralStringResource(R.plurals.import_done, cards, cards),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            textAlign = TextAlign.Center
        )
        if (left > 0) {
            Text(
                pluralStringResource(R.plurals.import_left, left, left),
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianPalette.TextSecondary,
                textAlign = TextAlign.Center
            )
        }
        ActionButton(stringResource(R.string.close), true, onDismiss)
    }
}
