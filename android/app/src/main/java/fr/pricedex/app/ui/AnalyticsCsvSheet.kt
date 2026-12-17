package fr.pricedex.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.PriceDexEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsCsvSheet(
    engine: PriceDexEngine,
    analytics: FfiPortfolioAnalytics,
    onOpenCard: (String) -> Unit,
    onCollectionImported: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showImportBox by remember { mutableStateOf(false) }
    var csvInput by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    // Fichier exporté par PokéCardex, PokéItem ou PriceDex : lu puis placé dans la zone d'import.
    val pickCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    onEngine {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }
                }.onSuccess { text ->
                    csvInput = text
                    showImportBox = true
                }.onFailure { statusMsg = context.getString(R.string.csv_read_error, it.message ?: it.javaClass.simpleName) }
            }
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianPalette.Surface,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ObsidianPalette.Border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.analytics_title),
                style = MaterialTheme.typography.titleLarge,
                color = ObsidianPalette.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )

            // KPI grid
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HairlineCard(
                    backgroundColor = ObsidianPalette.SurfaceElevated,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(stringResource(R.string.realized_profit_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        Spacer(Modifier.height(4.dp))
                        val pos = analytics.realizedProfitCents >= 0L
                        Text(
                            text = "${if (pos) "+" else ""}${String.format("%.2f €", analytics.realizedProfitCents / 100.0)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (pos) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                HairlineCard(
                    backgroundColor = ObsidianPalette.SurfaceElevated,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(stringResource(R.string.national_pokedex_caps), style = MaterialTheme.typography.labelSmall, color = ObsidianPalette.TextMuted)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${analytics.pokedexOwned} / ${analytics.pokedexTotal}",
                            style = MaterialTheme.typography.titleMedium,
                            color = ObsidianPalette.ChampagneGold,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Export / Import CSV
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val outFile = onEngine {
                                    val csv = engine.exportCsv()
                                    val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                                    java.io.File(dir, "pricedex-collection.csv").apply { writeText(csv, Charsets.UTF_8) }
                                }
                                val uri = androidx.core.content.FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    outFile
                                )
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/csv"
                                    putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.csv_export_subject))
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, context.getString(R.string.csv_export_chooser)))
                                statusMsg = context.getString(R.string.csv_export_ready)
                            }.onFailure {
                                statusMsg = context.getString(R.string.csv_export_error, it.message ?: it.javaClass.simpleName)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.ChampagneGold,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_csv), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }

                OutlinedButton(
                    onClick = { showImportBox = !showImportBox },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp), tint = ObsidianPalette.TextPrimary)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.import_csv), color = ObsidianPalette.TextPrimary, fontSize = 13.sp)
                }
            }

            if (showImportBox) {
                OutlinedButton(
                    onClick = { pickCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel")) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp), tint = ObsidianPalette.TextPrimary)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.csv_pick_file), color = ObsidianPalette.TextPrimary)
                }
                OutlinedTextField(
                    value = csvInput,
                    onValueChange = { csvInput = it },
                    label = { Text(stringResource(R.string.csv_paste_hint)) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )
                Button(
                    onClick = {
                        val input = csvInput
                        scope.launch {
                            runCatching { onEngine { engine.importCsv(input, null) } }
                                .onSuccess { n ->
                                    statusMsg = context.resources.getQuantityString(R.plurals.csv_imported, n.toInt(), n.toInt())
                                    showImportBox = false
                                    csvInput = ""
                                    onCollectionImported()
                                }
                                .onFailure { statusMsg = context.getString(R.string.csv_import_error, it.message ?: it.javaClass.simpleName) }
                        }
                    },
                    enabled = csvInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.Emerald,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    Text(stringResource(R.string.csv_import_confirm), fontWeight = FontWeight.SemiBold)
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg ?: "", style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.EmeraldBright)
            }

            // Top Hausses & Baisses
            if (analytics.topMovers.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.top_movers_caps),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    letterSpacing = 1.sp
                )
                analytics.topMovers.take(6).forEach { m ->
                    val up = m.deltaPercent >= 0f
                    HairlineCard(
                        backgroundColor = ObsidianPalette.SurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                onOpenCard(m.cardId)
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (up) Icons.Rounded.TrendingUp else Icons.Rounded.TrendingDown,
                                    contentDescription = if (up) "En hausse" else "En baisse",
                                    tint = if (up) ObsidianPalette.Emerald else ObsidianPalette.Danger,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(m.nameFr, style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = "#${m.number} · ${String.format("%.2f € → %.2f €", m.previousCents / 100.0, m.currentCents / 100.0)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                }
                            }
                            StatusPill(
                                text = String.format("%s%.1f%%", if (up) "+" else "", m.deltaPercent),
                                textColor = if (up) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                                backgroundColor = if (up) ObsidianPalette.EmeraldTint else ObsidianPalette.DangerTint
                            )
                        }
                    }
                }
            }

            // Ventes réalisées
            if (analytics.soldEntries.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.sold_entries_caps, analytics.soldEntries.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianPalette.TextMuted,
                    letterSpacing = 1.sp
                )
                analytics.soldEntries.take(10).forEach { s ->
                    val pos = s.realizedProfitCents >= 0L
                    HairlineCard(
                        backgroundColor = ObsidianPalette.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(s.displayName, style = MaterialTheme.typography.bodyMedium, color = ObsidianPalette.TextPrimary)
                                Text(
                                    text = "${s.language} · ${s.condition} · Vendue ${String.format("%.2f €", s.soldPriceCents / 100.0)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ObsidianPalette.TextMuted
                                )
                            }
                            StatusPill(
                                text = "${if (pos) "+" else ""}${String.format("%.2f €", s.realizedProfitCents / 100.0)}",
                                textColor = if (pos) ObsidianPalette.EmeraldBright else ObsidianPalette.Danger,
                                backgroundColor = if (pos) ObsidianPalette.EmeraldTint else ObsidianPalette.DangerTint
                            )
                        }
                    }
                }
            }
        }
    }
}
