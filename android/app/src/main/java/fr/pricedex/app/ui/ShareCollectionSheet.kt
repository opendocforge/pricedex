package fr.pricedex.app.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import fr.pricedex.app.CloudSyncClient
import fr.pricedex.app.PRICEDEX_USER_AGENT
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiPortfolioAnalytics
import uniffi.pricedex_ffi.FfiPortfolioSummary
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

private enum class ShareKind(val code: String, @androidx.annotation.StringRes val labelRes: Int) {
    PORTFOLIO("portfolio", R.string.share_kind_portfolio),
    WISHLIST("wishlist", R.string.share_kind_wishlist),
    DUPLICATES("duplicates", R.string.share_kind_duplicates)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareCollectionSheet(
    engine: PriceDexEngine,
    summary: FfiPortfolioSummary,
    analytics: FfiPortfolioAnalytics,
    currency: String,
    cardLookup: Map<String, FfiCard>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var kind by remember { mutableStateOf(ShareKind.PORTFOLIO) }
    var ownerLabel by remember { mutableStateOf(CloudSyncClient.loadSession(context).email?.substringBefore("@") ?: context.getString(R.string.share_default_owner)) }
    var isPublishing by remember { mutableStateOf(false) }
    var publicUrl by remember { mutableStateOf<String?>(null) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    fun collectItemsFor(k: ShareKind): Pair<Long, List<JSONObject>> {
        return when (k) {
            ShareKind.PORTFOLIO -> {
                val arr = summary.entries.map { e ->
                    val card = cardLookup[e.catalogId] ?: runCatching { engine.getCardDetail(e.catalogId).card }.getOrNull()
                    JSONObject().apply {
                        put("name", card?.nameFr ?: e.catalogId)
                        put("number", card?.number ?: "—")
                        put("language", "FR")
                        put("condition", e.itemKind.uppercase())
                        put("quantity", e.quantity.toInt())
                        put("price_cents", e.totalMarketValueCents)
                        put("image_url", card?.imageUrl ?: JSONObject.NULL)
                    }
                }
                summary.totalMarketValueCents to arr
            }
            ShareKind.WISHLIST -> {
                val wl = runCatching { engine.listWishlist() }.getOrDefault(emptyList())
                val total = wl.sumOf { it.card.marketPriceEurCents ?: 0L }
                val arr = wl.map { w ->
                    JSONObject().apply {
                        put("name", w.card.nameFr)
                        put("number", w.card.number)
                        put("language", w.language)
                        put("condition", context.getString(R.string.share_condition_wanted))
                        put("quantity", 1)
                        put("price_cents", w.card.marketPriceEurCents ?: 0L)
                        put("image_url", w.card.imageUrl ?: JSONObject.NULL)
                    }
                }
                total to arr
            }
            ShareKind.DUPLICATES -> {
                val dups = runCatching { engine.listDuplicates() }.getOrDefault(emptyList())
                val total = dups.sumOf { (it.marketPriceEurCents ?: 0L) * it.ownedQuantity.toLong() }
                val arr = dups.map { d ->
                    JSONObject().apply {
                        put("name", d.nameFr)
                        put("number", d.number)
                        put("language", "FR")
                        put("condition", context.getString(R.string.share_condition_trade))
                        put("quantity", d.ownedQuantity.toInt())
                        put("price_cents", d.marketPriceEurCents ?: 0L)
                        put("image_url", d.imageUrl ?: JSONObject.NULL)
                    }
                }
                total to arr
            }
        }
    }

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.share_caps),
                style = MaterialTheme.typography.labelSmall,
                color = ObsidianPalette.ChampagneGold,
                letterSpacing = 1.2.sp
            )
            Text(
                text = stringResource(R.string.share_collection),
                style = MaterialTheme.typography.titleLarge,
                color = ObsidianPalette.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ShareKind.entries.forEach { k ->
                    val active = kind == k
                    Surface(
                        onClick = {
                            kind = k
                            publicUrl = null
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = stringResource(k.labelRes),
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = ownerLabel,
                onValueChange = { ownerLabel = it },
                label = { Text(stringResource(R.string.share_display_name)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            // 1. Lien Web public hébergé sur Render + Neon
            Button(
                enabled = !isPublishing,
                onClick = {
                    scope.launch {
                        isPublishing = true
                        statusMsg = context.getString(R.string.share_creating_link)
                        val (total, items) = withContext(Dispatchers.IO) { collectItemsFor(kind) }
                        val title = when (kind) {
                            ShareKind.PORTFOLIO -> context.getString(R.string.share_title_portfolio, ownerLabel)
                            ShareKind.WISHLIST -> context.getString(R.string.share_title_wishlist, ownerLabel)
                            ShareKind.DUPLICATES -> context.getString(R.string.share_title_duplicates, ownerLabel)
                        }
                        val url = publishPublicShare(
                            baseUrl = CloudSyncClient.loadSession(context).serverUrl,
                            title = title,
                            kind = kind.code,
                            ownerLabel = ownerLabel.ifBlank { "Collectionneur" },
                            currency = if (kind == ShareKind.PORTFOLIO) currency else "EUR",
                            totalCents = total,
                            items = items
                        )
                        isPublishing = false
                        if (url != null) {
                            publicUrl = url
                            clipboard.setText(AnnotatedString(url))
                            statusMsg = context.getString(R.string.share_link_copied)
                        } else {
                            statusMsg = context.getString(R.string.share_server_unreachable)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianPalette.Emerald,
                    contentColor = ObsidianPalette.OnEmerald
                )
            ) {
                if (isPublishing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ObsidianPalette.OnEmerald)
                } else {
                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.create_public_link), fontWeight = FontWeight.SemiBold)
            }

            publicUrl?.let { url ->
                HairlineCard(
                    backgroundColor = ObsidianPalette.SurfaceElevated,
                    borderColor = ObsidianPalette.Emerald.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(url, fontSize = 12.sp, color = ObsidianPalette.EmeraldBright)
                        OutlinedButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_link_text, context.getString(kind.labelRes), url))
                                }
                                context.startActivity(Intent.createChooser(send, context.getString(R.string.share_link_chooser)))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, ObsidianPalette.Emerald)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = ObsidianPalette.EmeraldBright, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.share_targets), color = ObsidianPalette.EmeraldBright, fontSize = 12.sp)
                        }
                    }
                }
            }

            // 2. Export Image PNG & PDF natifs hors-ligne
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    enabled = !isPublishing,
                    onClick = {
                        scope.launch {
                            statusMsg = context.getString(R.string.share_png_generating)
                            runCatching {
                                val (total, items) = withContext(Dispatchers.IO) { collectItemsFor(kind) }
                                val file = withContext(Dispatchers.IO) {
                                    generateObsidianSummaryPng(
                                        context = context,
                                        title = "${context.getString(kind.labelRes)} · $ownerLabel",
                                        totalText = formatShareAmount(total, if (kind == ShareKind.PORTFOLIO) currency else "EUR"),
                                        subtitle = context.resources.getQuantityString(R.plurals.share_png_subtitle, items.size, items.size, analytics.pokedexOwned.toInt(), analytics.pokedexTotal.toInt()),
                                        lines = items.take(8).map { o ->
                                            "${o.optString("name")} (#${o.optString("number")}) · ×${o.optInt("quantity", 1)} — ${formatShareAmount(o.optLong("price_cents"), if (kind == ShareKind.PORTFOLIO) currency else "EUR")}"
                                        }
                                    )
                                }
                                shareLocalFile(context, file, "image/png", context.getString(R.string.share_png_chooser))
                                statusMsg = context.getString(R.string.share_png_ready)
                            }.onFailure {
                                statusMsg = context.getString(R.string.share_png_error, it.message ?: it.javaClass.simpleName)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ObsidianPalette.ChampagneGold.copy(alpha = 0.7f))
                ) {
                    Icon(Icons.Rounded.Image, contentDescription = null, tint = ObsidianPalette.ChampagneGold, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.png_card), color = ObsidianPalette.ChampagneGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    enabled = !isPublishing,
                    onClick = {
                        scope.launch {
                            statusMsg = context.getString(R.string.share_pdf_generating)
                            runCatching {
                                val (total, items) = withContext(Dispatchers.IO) { collectItemsFor(kind) }
                                val file = withContext(Dispatchers.IO) {
                                    generateCollectionPdf(
                                        context = context,
                                        title = "PriceDex — ${context.getString(kind.labelRes)} ($ownerLabel)",
                                        totalText = formatShareAmount(total, if (kind == ShareKind.PORTFOLIO) currency else "EUR"),
                                        lines = items.take(40).map { o ->
                                            "${o.optString("name")} #${o.optString("number")} (${o.optString("language")} · ${o.optString("condition")}) ×${o.optInt("quantity", 1)} — ${formatShareAmount(o.optLong("price_cents"), if (kind == ShareKind.PORTFOLIO) currency else "EUR")}"
                                        }
                                    )
                                }
                                shareLocalFile(context, file, "application/pdf", context.getString(R.string.share_pdf_chooser))
                                statusMsg = context.getString(R.string.share_pdf_ready)
                            }.onFailure {
                                statusMsg = context.getString(R.string.share_pdf_error, it.message ?: it.javaClass.simpleName)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_pdf), color = ObsidianPalette.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = ObsidianPalette.TextSecondary)
            }
        }
    }
}

private suspend fun publishPublicShare(
    baseUrl: String,
    title: String,
    kind: String,
    ownerLabel: String,
    currency: String,
    totalCents: Long,
    items: List<JSONObject>
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val conn = (URL("$cleanBase/api/v1/share").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", PRICEDEX_USER_AGENT)
        }
        val body = JSONObject().apply {
            put("title", title)
            put("kind", kind)
            put("owner_label", ownerLabel)
            put("currency", currency)
            put("total_cents", totalCents)
            put("items", JSONArray(items))
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode in 200..299) {
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text).optString("public_url").takeIf { it.startsWith("http") }
        } else null
    }.getOrNull()
}

private fun generateObsidianSummaryPng(
    context: Context,
    title: String,
    totalText: String,
    subtitle: String,
    lines: List<String>
): File {
    val w = 1080
    val h = 1350
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(ObsidianPalette.Background.toArgb())

    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ObsidianPalette.Surface.toArgb() }
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.Border.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    val rect = RectF(56f, 56f, w - 56f, h - 56f)
    canvas.drawRoundRect(rect, 36f, 36f, cardPaint)
    canvas.drawRoundRect(rect, 36f, 36f, borderPaint)

    val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.ChampagneGold.toArgb()
        textSize = 30f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.TextPrimary.toArgb()
        textSize = 54f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.EmeraldBright.toArgb()
        textSize = 78f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.TextSecondary.toArgb()
        textSize = 34f
    }
    val rowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ObsidianPalette.TextPrimary.toArgb()
        textSize = 32f
    }

    canvas.drawText("PRICEDEX · PORTFOLIO TCG", 104f, 150f, eyebrowPaint)
    canvas.drawText(title.take(30), 104f, 224f, titlePaint)
    canvas.drawText(totalText, 104f, 336f, valuePaint)
    canvas.drawText(subtitle, 104f, 400f, subPaint)

    var y = 500f
    lines.forEach { line ->
        canvas.drawText("• ${line.take(46)}", 104f, y, rowPaint)
        y += 82f
    }
    canvas.drawText(context.getString(R.string.share_png_footer), 104f, h - 104f, subPaint)

    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(dir, "pricedex-share.png")
    FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
    bmp.recycle()
    return outFile
}

private fun generateCollectionPdf(
    context: Context,
    title: String,
    totalText: String,
    lines: List<String>
): File {
    val pdf = PdfDocument()
    val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
    val page = pdf.startPage(pageInfo)
    val c = page.canvas
    c.drawColor(AndroidColor.WHITE)
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.BLACK
        textSize = 18f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.DKGRAY
        textSize = 11f
    }
    c.drawText(title, 36f, 48f, titlePaint)
    c.drawText(context.getString(R.string.share_pdf_total, totalText), 36f, 70f, bodyPaint)
    var y = 104f
    for (line in lines) {
        if (y > 800f) break
        c.drawText(line.take(92), 36f, y, bodyPaint)
        y += 17f
    }
    pdf.finishPage(page)

    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(dir, "pricedex-collection.pdf")
    FileOutputStream(outFile).use { pdf.writeTo(it) }
    pdf.close()
    return outFile
}

private fun shareLocalFile(context: Context, file: File, mimeType: String, chooserTitle: String) {
    val uri = FileProvider.getUriForFile(context, "fr.pricedex.app.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}

private fun formatShareAmount(minor: Long, currency: String): String {
    if (currency == "JPY") return String.format("%,d ¥", minor)
    val sym = when (currency) {
        "USD" -> "$"
        "GBP" -> "£"
        "CHF" -> "CHF"
        "CAD" -> "CA$"
        else -> "€"
    }
    return String.format("%.2f %s", minor / 100.0, sym)
}
