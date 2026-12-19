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

/**
 * Scanner de cartes « photo » : on vise, la carte est repérée en direct, la photo part toute
 * seule quand elle ne bouge plus, puis l'analyse travaille sur la photo haute définition
 * (contour de la carte, redressement, lecture du nom et du numéro, comparaison visuelle).
 */
private enum class PhotoPhase { AIMING, STEADY, CAPTURING, ANALYZING, RESULT, NOT_FOUND }

/** Bleu et vert lisibles sur l'image caméra, quel que soit le thème de l'appli. */
private val DetectBlue = Color(0xFF38BDF8)
private val SteadyGreen = Color(0xFF34D399)

/** Temps d'immobilité avant la prise de vue automatique. */
private const val STEADY_MS = 650L
/** Intervalle minimal entre deux détections sur l'aperçu. */
private const val FRAME_INTERVAL_MS = 110L

private data class PhotoOutcome(
    val cardBitmap: Bitmap,
    val photoQuad: FfiCardQuad,
    val detected: Boolean,
    val candidates: List<FfiScanCandidate>,
    val signals: OcrLiveSignals
)

/** Carte retenue dans le résultat (meilleure proposition ou choix manuel). */
private data class ChosenCard(val id: String, val name: String, val number: String, val confidence: Float?)

private fun FfiCardQuad.points(): List<Offset> =
    listOf(Offset(tlX, tlY), Offset(trX, trY), Offset(brX, brY), Offset(blX, blY))

private fun FfiCardQuad.area(): Float {
    val p = points()
    var s = 0f
    for (i in 0 until 4) {
        val a = p[i]
        val b = p[(i + 1) % 4]
        s += a.x * b.y - b.x * a.y
    }
    return abs(s) / 2f
}

/** Suit les détections successives et dit depuis combien de temps la carte est immobile. */
private class SteadinessTracker {
    private var last: FfiFrameDetection? = null
    private var steadySince = 0L

    fun update(d: FfiFrameDetection?, now: Long): Long {
        val prev = last
        last = d
        if (d == null) {
            steadySince = 0L
            return 0L
        }
        val fw = d.frameWidth.toFloat().coerceAtLeast(1f)
        val moved = if (prev == null) {
            Float.MAX_VALUE
        } else {
            prev.quad.points().zip(d.quad.points()).maxOf { (a, b) -> (a - b).getDistance() } / fw
        }
        if (moved > 0.022f || steadySince == 0L) {
            steadySince = now
        }
        return now - steadySince
    }

    fun reset() {
        last = null
        steadySince = 0L
    }
}

@Composable
fun CardPhotoScanner(
    engine: PriceDexEngine,
    hasCameraPermission: Boolean,
    onRequestPermission: () -> Unit,
    onOpenCard: (String) -> Unit,
    onCollectionUpdated: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var phase by remember { mutableStateOf(PhotoPhase.AIMING) }
    var cameraReady by remember { mutableStateOf(false) }
    var detection by remember { mutableStateOf<FfiFrameDetection?>(null) }
    var frozenPhoto by remember { mutableStateOf<ImageBitmap?>(null) }
    var frozenSize by remember { mutableStateOf(AndroidSize(1, 1)) }
    var outcome by remember { mutableStateOf<PhotoOutcome?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var rebindCamera by remember { mutableStateOf<(() -> Unit)?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val liveEnabled = remember { AtomicBoolean(true) }
    val lastFrameMs = remember { AtomicLong(0L) }
    val tracker = remember { SteadinessTracker() }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val japaneseRecognizer = remember { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()
            )
            .build()
    }

    fun resetToAiming() {
        outcome = null
        frozenPhoto = null
        errorMessage = null
        detection = null
        tracker.reset()
        phase = PhotoPhase.AIMING
        liveEnabled.set(true)
    }

    /** Analyse d'une photo à l'endroit : contour, redressement, OCR des zones, identification. */
    fun analyzePhoto(photo: Bitmap) {
        liveEnabled.set(false)
        frozenPhoto = photo.asImageBitmap()
        frozenSize = AndroidSize(photo.width, photo.height)
        phase = PhotoPhase.ANALYZING
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) {
                    val jpeg = ByteArrayOutputStream().use { out ->
                        photo.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        out.toByteArray()
                    }
                    val located = engine.locateCardInPhoto(jpeg)
                    val card = BitmapFactory.decodeByteArray(located.cardJpeg, 0, located.cardJpeg.size)
                        ?: error("carte redressée illisible")
                    val ocr = runMultiZoneCardOcr(
                        cardBitmap = card,
                        recognizer = textRecognizer,
                        isHighPrecisionCapture = true,
                        japaneseRecognizer = japaneseRecognizer,
                        rectifiedCard = true
                    )
                    val hint = ocr.taggedOcr.takeIf { it.isNotBlank() }
                    val candidates = engine.identifyCard(located.visualHashes, hint, 6u)
                    PhotoOutcome(card, located.quad, located.detected, candidates, ocr.signals)
                }
            }
            result.onSuccess { o ->
                outcome = o
                phase = if (o.candidates.isEmpty()) PhotoPhase.NOT_FOUND else PhotoPhase.RESULT
                if (o.candidates.isNotEmpty()) markFirstScanDone(context)
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }.onFailure {
                errorMessage = it.message ?: it.javaClass.simpleName
                phase = PhotoPhase.NOT_FOUND
            }
        }
    }

    fun capture() {
        if (phase == PhotoPhase.CAPTURING || phase == PhotoPhase.ANALYZING) return
        liveEnabled.set(false)
        phase = PhotoPhase.CAPTURING
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            val photo = runCatching {
                val proxy = imageCapture.takePictureAwait(cameraExecutor)
                withContext(Dispatchers.Default) { decodeUprightCapture(proxy, maxSide = 1800) }
            }
            photo.onSuccess { analyzePhoto(it) }
                .onFailure {
                    errorMessage = context.getString(R.string.scan_capture_error, it.message ?: it.javaClass.simpleName)
                    phase = PhotoPhase.NOT_FOUND
                }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { runCatching { decodeGalleryImage(context, uri, maxSide = 1800) }.getOrNull() }
            if (bmp != null) {
                analyzePhoto(bmp)
            } else {
                errorMessage = context.getString(R.string.scan_photo_gallery_error)
                phase = PhotoPhase.NOT_FOUND
            }
        }
    }

    // Prise de vue automatique quand la carte reste immobile dans le cadre.
    fun onFrameDetection(d: FfiFrameDetection?, now: Long) {
        if (!liveEnabled.get() || (phase != PhotoPhase.AIMING && phase != PhotoPhase.STEADY)) return
        val usable = d != null && d.confidence >= 0.45f &&
            d.quad.area() >= 0.08f * d.frameWidth.toFloat() * d.frameHeight.toFloat()
        detection = if (usable) d else null
        val steadyMs = tracker.update(if (usable) d else null, now)
        phase = if (usable) PhotoPhase.STEADY else PhotoPhase.AIMING
        if (usable && steadyMs >= STEADY_MS) {
            capture()
        }
    }

    DisposableEffect(lifecycleOwner) {
        var wasPaused = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    wasPaused = true
                    torchEnabled = false
                    runCatching { boundCamera?.cameraControl?.enableTorch(false) }
                }
                Lifecycle.Event.ON_RESUME -> if (wasPaused) {
                    wasPaused = false
                    previewViewRef?.post { runCatching { rebindCamera?.invoke() } }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
            runCatching { cameraProviderRef?.unbindAll() }
            runCatching { textRecognizer.close() }
            runCatching { japaneseRecognizer.close() }
            runCatching { cameraExecutor.shutdown() }
        }
    }

    Box(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(ObsidianPalette.Backdrop)
    ) {
        if (!hasCameraPermission) {
            CameraPermissionPrompt(onRequestPermission, Modifier.align(Alignment.Center))
        } else {
            AndroidView(
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                    previewViewRef = previewView
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener({
                        val provider = providerFuture.get()
                        val ratio = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .build()
                        val preview = Preview.Builder().setResolutionSelector(ratio).build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setResolutionSelector(
                                ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            AndroidSize(1280, 960),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                                        )
                                    )
                                    .build()
                            )
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(cameraExecutor) { proxy ->
                            try {
                                val now = SystemClock.uptimeMillis()
                                if (!liveEnabled.get() || now - lastFrameMs.get() < FRAME_INTERVAL_MS) return@setAnalyzer
                                lastFrameMs.set(now)
                                val plane = proxy.planes[0]
                                val buffer = plane.buffer
                                val luma = ByteArray(buffer.remaining())
                                buffer.get(luma)
                                val found = runCatching {
                                    engine.detectCardInFrame(
                                        proxy.width.toUInt(),
                                        proxy.height.toUInt(),
                                        plane.rowStride.toUInt(),
                                        luma,
                                        proxy.imageInfo.rotationDegrees.toUInt()
                                    )
                                }.getOrNull()
                                ContextCompat.getMainExecutor(ctx).execute { onFrameDetection(found, now) }
                            } finally {
                                proxy.close()
                            }
                        }
                        cameraProviderRef = provider
                        val bind = {
                            runCatching {
                                provider.unbindAll()
                                boundCamera = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageCapture,
                                    analysis
                                )
                                cameraReady = true
                            }
                            Unit
                        }
                        rebindCamera = bind
                        bind()
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(boundCamera) {
                        detectTapGestures { offset ->
                            val cam = boundCamera ?: return@detectTapGestures
                            val pv = previewViewRef ?: return@detectTapGestures
                            val point = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                            val action = FocusMeteringAction.Builder(
                                point,
                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                            ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                            cam.cameraControl.startFocusAndMetering(action)
                        }
                    }
            )

            // Viseur : coins du cadre, puis coins de la carte repérée.
            ScanViewfinderOverlay(
                detection = if (phase == PhotoPhase.AIMING || phase == PhotoPhase.STEADY) detection else null,
                steady = phase == PhotoPhase.STEADY,
                modifier = Modifier.fillMaxSize()
            )

            // Photo figée pendant l'analyse.
            frozenPhoto?.let { img ->
                Image(
                    bitmap = img,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (phase == PhotoPhase.ANALYZING) 0.45f else 0.6f)))
                outcome?.takeIf { it.detected }?.let { o ->
                    FrozenQuadOverlay(
                        o.photoQuad,
                        frozenSize,
                        color = if (phase == PhotoPhase.RESULT) SteadyGreen else Color.White,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Carte trouvée : bref flash, comme un déclencheur.
            if (phase == PhotoPhase.RESULT) {
                key(outcome) { ScanFoundFlash(Modifier.fillMaxSize()) }
            }

            StatusBubble(
                text = when (phase) {
                    PhotoPhase.AIMING -> stringResource(if (cameraReady) R.string.scan_photo_place else R.string.scan_photo_starting)
                    PhotoPhase.STEADY -> stringResource(R.string.scan_photo_hold)
                    PhotoPhase.CAPTURING -> stringResource(R.string.scan_photo_capturing)
                    PhotoPhase.ANALYZING -> stringResource(R.string.scan_photo_analyzing)
                    PhotoPhase.RESULT -> stringResource(R.string.scan_photo_found)
                    PhotoPhase.NOT_FOUND -> stringResource(R.string.scan_photo_not_found)
                },
                active = phase == PhotoPhase.STEADY || phase == PhotoPhase.RESULT,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp)
            )

            if (phase == PhotoPhase.ANALYZING || phase == PhotoPhase.CAPTURING) {
                AnalyzingIndicator(Modifier.align(Alignment.Center))
            }

            if (phase == PhotoPhase.AIMING || phase == PhotoPhase.STEADY) {
                CaptureControls(
                    torchEnabled = torchEnabled,
                    onGallery = {
                        galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onShutter = { capture() },
                    onTorch = {
                        val next = !torchEnabled
                        torchEnabled = next
                        runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                )
            }
        }

        // Résultat ou échec, par-dessus la photo figée.
        val o = outcome
        if (phase == PhotoPhase.RESULT && o != null) {
            ScanResultPanel(
                engine = engine,
                outcome = o,
                onRescan = { resetToAiming() },
                onOpenCard = onOpenCard,
                onCollectionUpdated = onCollectionUpdated,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        } else if (phase == PhotoPhase.NOT_FOUND) {
            NotFoundPanel(
                engine = engine,
                outcome = o,
                errorMessage = errorMessage,
                onRescan = { resetToAiming() },
                onOpenCard = onOpenCard,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Caméra

private suspend fun ImageCapture.takePictureAwait(executor: java.util.concurrent.Executor): ImageProxy =
    suspendCancellableCoroutine { cont ->
        takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                if (cont.isActive) cont.resume(image) else image.close()
            }

            override fun onError(exception: ImageCaptureException) {
                if (cont.isActive) cont.resumeWithException(exception)
            }
        })
    }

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

private fun decodeGalleryImage(context: android.content.Context, uri: Uri, maxSide: Int): Bitmap {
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
private fun ScanViewfinderOverlay(detection: FfiFrameDetection?, steady: Boolean, modifier: Modifier) {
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
private fun FrozenQuadOverlay(quad: FfiCardQuad, photoSize: AndroidSize, color: Color, modifier: Modifier) {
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
private fun StatusBubble(text: String, active: Boolean, modifier: Modifier) {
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
private fun AnalyzingIndicator(modifier: Modifier) {
    CircularProgressIndicator(
        modifier = modifier.size(64.dp),
        color = Color.White,
        trackColor = Color.White.copy(alpha = 0.2f),
        strokeWidth = 4.dp,
        strokeCap = StrokeCap.Round
    )
}

@Composable
private fun CaptureControls(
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
private fun CameraPermissionPrompt(onRequestPermission: () -> Unit, modifier: Modifier) {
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
private fun ScanResultPanel(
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
    var chosen by remember(outcome) { mutableStateOf(ChosenCard(top.cardId, top.nameFr, top.number, top.confidence)) }
    var detail by remember(chosen.id) { mutableStateOf<FfiCardDetail?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var setNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var showAlternatives by remember(outcome) { mutableStateOf(top.confidence < 0.6f) }
    var showAddDialog by remember { mutableStateOf(false) }
    var addedMessage by remember(chosen.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(chosen.id, refreshKey) {
        detail = onEngine { runCatching { engine.getCardDetail(chosen.id) }.getOrNull() }
    }
    LaunchedEffect(Unit) {
        setNames = onEngine { runCatching { engine.listSets().associate { it.id to it.nameFr } }.getOrDefault(emptyMap()) }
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
            text = card?.nameFr ?: chosen.name,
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
            cardName = card?.nameFr ?: chosen.name,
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
private fun NotFoundPanel(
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
                title = c.nameFr,
                subtitle = "#${c.number} · ${(c.confidence * 100).toInt()} %",
                onClick = { onPick(ChosenCard(c.cardId, c.nameFr, c.number, c.confidence)) }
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
                title = card.nameFr,
                subtitle = listOfNotNull("#${card.number}", card.marketPriceEurCents?.let { formatCents(it) }).joinToString(" · "),
                onClick = { onPick(ChosenCard(card.id, card.nameFr, card.number, null)) }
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
