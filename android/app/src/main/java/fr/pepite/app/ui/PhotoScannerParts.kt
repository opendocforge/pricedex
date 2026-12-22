package fr.pepite.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Size as AndroidSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import fr.pepite.app.R
import fr.pepite.app.ui.theme.ObsidianPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCardDetail
import uniffi.pricedex_ffi.FfiCardQuad
import uniffi.pricedex_ffi.FfiFrameDetection
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Éléments du scanner photo : décodage des images (appareil photo, galerie), surcouches de visée
// et panneaux de résultat.

/** Décode la photo JPEG en réduisant à `maxSide` et la remet à l'endroit. Ferme `proxy`. */
internal fun decodeUprightCapture(proxy: ImageProxy, maxSide: Int): Bitmap {
    try {
        val rotation = proxy.imageInfo.rotationDegrees
        val buffer = proxy.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: error("photo illisible")
        return scaleAndRotate(decoded, rotation, maxSide)
    } finally {
        proxy.close()
    }
}

internal fun decodeGalleryImage(context: android.content.Context, uri: Uri, maxSide: Int): Bitmap {
    val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleSizeFor(info.size.width, info.size.height, maxSide))
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
        }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("image illisible")
    }
    return scaleAndRotate(decoded, 0, maxSide)
}

private fun sampleSizeFor(w: Int, h: Int, maxSide: Int): Int {
    var sample = 1
    while (max(w, h) / (sample * 2) >= maxSide) sample *= 2
    return sample
}

private fun scaleAndRotate(src: Bitmap, rotation: Int, maxSide: Int): Bitmap {
    val scale = min(1f, maxSide.toFloat() / max(src.width, src.height))
    if (rotation == 0 && scale >= 1f && src.config == Bitmap.Config.ARGB_8888) return src
    val m = Matrix().apply {
        if (scale < 1f) postScale(scale, scale)
        if (rotation != 0) postRotate(rotation.toFloat())
    }
    val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    val argb = if (out.config == Bitmap.Config.ARGB_8888) out else out.copy(Bitmap.Config.ARGB_8888, false)
    if (out !== src && argb !== out) out.recycle()
    if (src !== argb) src.recycle()
    return argb
}

// ---------------------------------------------------------------------------------------------
// Viseur

@Composable
internal fun ScanViewfinderOverlay(detection: FfiFrameDetection?, steady: Boolean, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val guideW = size.width * 0.74f
        val guideH = min(guideW * 88f / 63f, size.height * 0.72f)
        val gw = guideH * 63f / 88f
        val left = (size.width - gw) / 2f
        val top = (size.height - guideH) / 2f - size.height * 0.02f
        val guide = listOf(
            Offset(left, top),
            Offset(left + gw, top),
            Offset(left + gw, top + guideH),
            Offset(left, top + guideH)
        )
        if (detection == null) {
            drawCornerBrackets(guide, Color.White.copy(alpha = 0.92f), arm = gw * 0.16f, width = 4.dp.toPx())
            return@Canvas
        }
        val fw = detection.frameWidth.toFloat()
        val fh = detection.frameHeight.toFloat()
        val scale = max(size.width / fw, size.height / fh)
        val dx = (size.width - fw * scale) / 2f
        val dy = (size.height - fh * scale) / 2f
        val pts = detection.quad.points().map { Offset(it.x * scale + dx, it.y * scale + dy) }
        val color = if (steady) SteadyGreen else DetectBlue
        val outline = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
            close()
        }
        drawPath(outline, color.copy(alpha = 0.16f))
        drawPath(outline, color.copy(alpha = 0.55f), style = Stroke(width = 1.5.dp.toPx()))
        val cardW = (pts[1] - pts[0]).getDistance()
        drawCornerBrackets(pts, color, arm = cardW * 0.18f, width = 4.5.dp.toPx())
    }
}

/** Coins en « L » le long des côtés d'un quadrilatère (haut-gauche, haut-droit, bas-droit, bas-gauche). */
private fun DrawScope.drawCornerBrackets(pts: List<Offset>, color: Color, arm: Float, width: Float) {
    for (i in 0 until 4) {
        val c = pts[i]
        val next = pts[(i + 1) % 4]
        val prev = pts[(i + 3) % 4]
        val toNext = (next - c).let { it / it.getDistance().coerceAtLeast(1f) }
        val toPrev = (prev - c).let { it / it.getDistance().coerceAtLeast(1f) }
        drawLine(color, c, c + toNext * arm, strokeWidth = width, cap = StrokeCap.Round)
        drawLine(color, c, c + toPrev * arm, strokeWidth = width, cap = StrokeCap.Round)
    }
}

@Composable
internal fun FrozenQuadOverlay(quad: FfiCardQuad, photoSize: AndroidSize, color: Color, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val fw = photoSize.width.toFloat()
        val fh = photoSize.height.toFloat()
        val scale = max(size.width / fw, size.height / fh)
        val dx = (size.width - fw * scale) / 2f
        val dy = (size.height - fh * scale) / 2f
        val pts = quad.points().map { Offset(it.x * scale + dx, it.y * scale + dy) }
        val cardW = (pts[1] - pts[0]).getDistance()
        drawCornerBrackets(pts, color, arm = cardW * 0.18f, width = 4.dp.toPx())
    }
}

@Composable
internal fun StatusBubble(text: String, active: Boolean, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = Color.Black.copy(alpha = 0.62f),
        border = BorderStroke(1.dp, if (active) SteadyGreen.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.18f))
    ) {
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
internal fun AnalyzingIndicator(modifier: Modifier) {
    CircularProgressIndicator(
        modifier = modifier.size(64.dp),
        color = Color.White,
        trackColor = Color.White.copy(alpha = 0.2f),
        strokeWidth = 4.dp,
        strokeCap = StrokeCap.Round
    )
}

@Composable
internal fun CaptureControls(
    torchEnabled: Boolean,
    onGallery: () -> Unit,
    onShutter: () -> Unit,
    onTorch: () -> Unit,
    modifier: Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 28.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundCameraButton(onClick = onGallery, label = stringResource(R.string.scan_photo_gallery)) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        val shutterLabel = stringResource(R.string.scan_photo_shutter)
        Box(
            modifier = Modifier
                .size(76.dp)
                .border(4.dp, Color.White, CircleShape)
                .padding(7.dp)
                .clip(CircleShape)
                .background(Color.White)
                .semantics { contentDescription = shutterLabel }
                .pointerInput(Unit) { detectTapGestures(onTap = { onShutter() }) }
        )
        RoundCameraButton(onClick = onTorch, label = stringResource(R.string.flash)) {
            Icon(
                if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                contentDescription = null,
                tint = if (torchEnabled) Color(0xFFFDE68A) else Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun RoundCameraButton(onClick: () -> Unit, label: String, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        modifier = Modifier.size(50.dp).semantics { contentDescription = label }
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
internal fun CameraPermissionPrompt(onRequestPermission: () -> Unit, modifier: Modifier) {
    Column(modifier = modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.camera_needed), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onRequestPermission,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
            shape = RoundedCornerShape(50)
        ) { Text(stringResource(R.string.allow_camera), fontWeight = FontWeight.SemiBold) }
    }
}

// ---------------------------------------------------------------------------------------------
// Résultat

@Composable
internal fun ScanResultPanel(
    engine: PriceDexEngine,
    outcome: PhotoOutcome,
    onRescan: () -> Unit,
    onOpenCard: (String) -> Unit,
    onCollectionUpdated: () -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val top = outcome.candidates.first()
    var chosen by remember(outcome) { mutableStateOf(ChosenCard(top.cardId, top.name, top.number, top.confidence)) }
    var detail by remember(chosen.id) { mutableStateOf<FfiCardDetail?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var setNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var showAlternatives by remember(outcome) { mutableStateOf(top.confidence < SURE_CONFIDENCE) }
    var showAddDialog by remember { mutableStateOf(false) }
    var addedMessage by remember(chosen.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(chosen.id, refreshKey) {
        detail = onEngine { runCatching { engine.getCardDetail(chosen.id) }.getOrNull() }
    }
    LaunchedEffect(Unit) {
        setNames = onEngine { runCatching { engine.listSets().associate { it.id to it.name } }.getOrDefault(emptyMap()) }
    }

    val card = detail?.card
    val owned = detail?.ownedCopies?.sumOf { it.quantity.toInt() } ?: 0
    val language = if (card?.setId?.startsWith("pkmn-jp-") == true) "JP" else outcome.signals.detectedLang
    val revealStyle = remember { loadRevealStyle(context) }

    ResultSheet(modifier) {
        val marketCents = card?.marketPriceEurCents
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Animation choisie dans Plus (Holo, Éclat ou Révélation) ; rejouée si on choisit une autre carte.
            CardReveal(
                revealKey = chosen.id,
                style = revealStyle,
                modifier = Modifier.width(168.dp).aspectRatio(63f / 88f)
            ) {
                CardArtworkImage(
                    imageUrl = card?.imageUrl,
                    cardName = chosen.name,
                    cardNumber = chosen.number,
                    thumbnail = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .shadow(18.dp, RoundedCornerShape(10.dp), ambientColor = DetectBlue, spotColor = DetectBlue)
                        .clip(RoundedCornerShape(10.dp))
                )
            }
            if (marketCents != null && marketCents >= PEPITE_THRESHOLD_CENTS) {
                PepiteBadge(
                    revealKey = chosen.id,
                    delayMillis = revealStyle.badgeDelayMillis(),
                    modifier = Modifier.align(Alignment.TopCenter).offset(x = 64.dp, y = (-6).dp)
                )
            }
            // La photo redressée, pour comparer d'un coup d'œil.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 4.dp)
            ) {
                Image(
                    bitmap = remember(outcome) { outcome.cardBitmap.asImageBitmap() },
                    contentDescription = stringResource(R.string.scan_photo_your_photo),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(54.dp)
                        .aspectRatio(63f / 88f)
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.dp, ObsidianPalette.Border, RoundedCornerShape(6.dp))
                )
                Text(stringResource(R.string.scan_photo_your_photo), fontSize = 10.sp, color = ObsidianPalette.TextMuted)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = card?.name ?: chosen.name,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = listOfNotNull(card?.setId?.let { setNames[it] ?: it.removePrefix("pkmn-").uppercase() }, "#${card?.number ?: chosen.number}", card?.rarity?.takeIf { it.isNotBlank() })
                .joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val shownCents = animatedCents(marketCents, chosen.id, revealStyle.priceDelayMillis())
            Text(
                text = shownCents?.let { formatCents(it) } ?: stringResource(R.string.scan_no_price),
                style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = ObsidianPalette.TextPrimary
            )
            Spacer(Modifier.width(8.dp))
            PillLabel(language)
        }
        if (owned > 0 || addedMessage != null) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                PillLabel(addedMessage ?: stringResource(R.string.scan_photo_owned, owned), highlighted = true)
            }
        }
        chosen.confidence?.let { conf ->
            Spacer(Modifier.height(6.dp))
            if (conf < SURE_CONFIDENCE) {
                Text(
                    text = stringResource(R.string.scan_photo_unsure),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianPalette.Accent,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(
                text = stringResource(R.string.scan_photo_confidence, (conf * 100).toInt()) +
                    if (!outcome.detected) " · " + stringResource(R.string.scan_photo_no_outline) else "",
                fontSize = 11.sp,
                color = ObsidianPalette.TextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(10.dp))
        TextButton(onClick = { showAlternatives = !showAlternatives }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(R.string.scan_photo_wrong), color = ObsidianPalette.TextSecondary, fontWeight = FontWeight.SemiBold)
        }
        if (showAlternatives) {
            AlternativesList(
                engine = engine,
                candidates = outcome.candidates.filterNot { it.cardId == chosen.id },
                initialQuery = outcome.signals.detectedName ?: outcome.signals.detectedNumber ?: "",
                onPick = { picked ->
                    chosen = picked
                    showAlternatives = false
                }
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onRescan,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, ObsidianPalette.Border),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = ObsidianPalette.TextPrimary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.scan_photo_rescan), color = ObsidianPalette.TextPrimary)
            }
            OutlinedButton(
                onClick = { onOpenCard(chosen.id) },
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, ObsidianPalette.Border),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.scan_photo_details), color = ObsidianPalette.TextPrimary)
            }
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { showAddDialog = true },
            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.add), fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }

    if (showAddDialog) {
        QuickAddCardDialog(
            cardName = card?.name ?: chosen.name,
            cardNumber = card?.number ?: chosen.number,
            defaultLanguage = language,
            marketPriceEurCents = card?.marketPriceEurCents,
            onDismiss = { showAddDialog = false },
            onConfirm = { lang, cond, qty, paidCents ->
                showAddDialog = false
                val cardId = chosen.id
                scope.launch {
                    runCatching {
                        onEngine {
                            engine.addCardToCollection(
                                FfiAddCardRequest(
                                    catalogId = cardId,
                                    binderId = null,
                                    language = lang,
                                    finish = engine.getCardDetail(cardId).defaultFinish,
                                    condition = cond,
                                    gradedCompany = null,
                                    gradedScore = null,
                                    gradedCert = null,
                                    quantity = qty,
                                    purchasePriceCents = paidCents,
                                    purchaseCurrency = "EUR",
                                    notes = context.getString(R.string.notes_scanner_added, lang)
                                )
                            )
                        }
                    }.onSuccess {
                        onCollectionUpdated()
                        refreshKey++
                        addedMessage = context.getString(R.string.scan_photo_added)
                        delay(1600)
                        addedMessage = null
                    }.onFailure {
                        addedMessage = context.getString(R.string.err_add_failed_detail, it.message ?: it.javaClass.simpleName)
                    }
                }
            }
        )
    }
}

@Composable
internal fun NotFoundPanel(
    engine: PriceDexEngine,
    outcome: PhotoOutcome?,
    errorMessage: String?,
    onRescan: () -> Unit,
    onOpenCard: (String) -> Unit,
    modifier: Modifier
) {
    ResultSheet(modifier) {
        Text(
            stringResource(R.string.scan_photo_not_found),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ObsidianPalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Text(
            errorMessage ?: stringResource(R.string.scan_photo_not_found_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianPalette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        AlternativesList(
            engine = engine,
            candidates = emptyList(),
            initialQuery = outcome?.signals?.detectedName ?: outcome?.signals?.detectedNumber ?: "",
            onPick = { onOpenCard(it.id) }
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onRescan,
            colors = ButtonDefaults.buttonColors(containerColor = ObsidianPalette.Accent, contentColor = ObsidianPalette.OnAccent),
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.scan_photo_retry), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ResultSheet(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(max = 640.dp),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = ObsidianPalette.Background
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            content = content
        )
    }
}

@Composable
private fun PillLabel(text: String, highlighted: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (highlighted) ObsidianPalette.GainTint else ObsidianPalette.SurfaceElevated,
        border = BorderStroke(1.dp, if (highlighted) ObsidianPalette.Gain.copy(alpha = 0.4f) else ObsidianPalette.Border)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            if (highlighted) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = ObsidianPalette.Gain, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (highlighted) ObsidianPalette.Gain else ObsidianPalette.TextSecondary
            )
        }
    }
}

/** Autres propositions du scan, puis recherche manuelle. */
@Composable
private fun AlternativesList(
    engine: PriceDexEngine,
    candidates: List<FfiScanCandidate>,
    initialQuery: String,
    onPick: (ChosenCard) -> Unit
) {
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var results by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(180)
        results = onEngine { runCatching { engine.searchCards(q, 8u) }.getOrDefault(emptyList()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        candidates.take(4).forEach { c ->
            AlternativeRow(
                title = c.name,
                subtitle = "#${c.number} · ${(c.confidence * 100).toInt()} %",
                onClick = { onPick(ChosenCard(c.cardId, c.name, c.number, c.confidence)) }
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            label = { Text(stringResource(R.string.name_or_number_hint)) },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        results.take(6).forEach { card ->
            AlternativeRow(
                title = card.name,
                subtitle = listOfNotNull("#${card.number}", card.marketPriceEurCents?.let { formatCents(it) }).joinToString(" · "),
                onClick = { onPick(ChosenCard(card.id, card.name, card.number, null)) }
            )
        }
    }
}

@Composable
private fun AlternativeRow(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = ObsidianPalette.Surface,
        border = BorderStroke(1.dp, ObsidianPalette.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = ObsidianPalette.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = ObsidianPalette.TextMuted, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}
