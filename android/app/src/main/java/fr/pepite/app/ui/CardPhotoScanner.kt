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
import uniffi.pricedex_ffi.FfiSealedCandidate
import uniffi.pricedex_ffi.FfiSlabLabel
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
internal val DetectBlue = Color(0xFF38BDF8)
internal val SteadyGreen = Color(0xFF34D399)

/** Temps d'immobilité avant la prise de vue automatique. */
private const val STEADY_MS = 650L

/**
 * Côté long de la photo analysée. La carte en occupe la moitié : elle garde ainsi 1000 px de large
 * ou plus, de quoi lire son numéro, imprimé en caractères d'un millimètre.
 */
private const val PHOTO_SIDE = 2600

/** En dessous, la réponse est présentée comme incertaine et une seconde photo est tentée. */
internal const val SURE_CONFIDENCE = 0.8f

/** Écart minimal entre deux mises au point automatiques, pour que l'image ne « pompe » pas. */
private const val REFOCUS_MS = 1500L

/** Intervalle minimal entre deux détections sur l'aperçu. */
private const val FRAME_INTERVAL_MS = 110L

internal data class PhotoOutcome(
    val cardBitmap: Bitmap,
    val photoQuad: FfiCardQuad,
    val detected: Boolean,
    val candidates: List<FfiScanCandidate>,
    val signals: OcrLiveSignals,
    /** Étiquette de gradation lue au-dessus de la carte. */
    val slab: FfiSlabLabel? = null,
    /** Produits scellés proposés, quand la photo ne montre pas une carte. */
    val sealed: List<FfiSealedCandidate> = emptyList(),
    /** Carte cherchée à la main quand la photo n'a rien donné. */
    val picked: ChosenCard? = null
) {
    /** Probabilité que la première proposition soit la bonne. */
    val confidence: Float get() = (candidates.firstOrNull()?.confidence ?: sealed.firstOrNull()?.confidence) ?: 0f
}

/** Carte retenue dans le résultat (meilleure proposition ou choix manuel). */
internal data class ChosenCard(val id: String, val name: String, val number: String, val confidence: Float?)

internal fun FfiCardQuad.points(): List<Offset> =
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
    onOpenSealed: (String) -> Unit,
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
    val lastFocusMs = remember { AtomicLong(0L) }
    val tracker = remember { SteadinessTracker() }
    val gate = remember { NextCardGate() }
    // Cartes ajoutées depuis l'ouverture du scanner.
    val session = remember { mutableStateListOf<ScannedCard>() }
    var awaitingNext by remember { mutableStateOf(false) }
    var showSession by remember { mutableStateOf(false) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val japaneseRecognizer = remember { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    val imageCapture = remember {
        ImageCapture.Builder()
            // Attend la mise au point : un numéro flou coûte plus cher que quelques dixièmes de seconde.
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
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

    /** Retire de la collection une carte ajoutée pendant cette séance. */
    fun remove(card: ScannedCard) {
        scope.launch {
            runCatching { onEngine { engine.removeCollectionEntry(card.entryId) } }.onSuccess {
                session.remove(card)
                if (session.isEmpty()) showSession = false
                onCollectionUpdated()
            }
        }
    }

    /** Cherche la carte dans la photo, la redresse, lit son texte et l'identifie. */
    suspend fun analyze(photo: Bitmap): PhotoOutcome = withContext(Dispatchers.Default) {
        val jpeg = ByteArrayOutputStream().use { out ->
            photo.compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        }
        val located = engine.locateCardInPhoto(jpeg, measureEdges = false)
        val card = BitmapFactory.decodeByteArray(located.cardJpeg, 0, located.cardJpeg.size)
            ?: error("carte redressée illisible")
        val reading = readCardText(card, textRecognizer, japaneseRecognizer)
        val hint = reading.taggedOcr.takeIf { it.isNotBlank() }
        val candidates = engine.identifyCard(located.visualSignature, hint, 6u)
        val best = candidates.firstOrNull()?.confidence ?: 0f
        // Aucune carte sûre : peut-être une boîte, un coffret ou un booster.
        val sealed = if (best < SURE_CONFIDENCE) {
            engine.identifySealed(jpeg, readPlainText(photo, textRecognizer), 5u)
        } else {
            emptyList()
        }
        if (sealed.isNotEmpty() && sealed.first().confidence > best) {
            return@withContext PhotoOutcome(card, located.quad, false, emptyList(), reading.signals, sealed = sealed)
        }
        val slab = located.labelJpeg
            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?.let { label -> engine.readSlabLabel(readPlainText(label, textRecognizer)).also { label.recycle() } }
        PhotoOutcome(card, located.quad, located.detected, candidates, reading.signals, slab = slab)
    }

    suspend fun takePhoto(): Bitmap {
        val proxy = imageCapture.takePictureAwait(cameraExecutor)
        return withContext(Dispatchers.Default) { decodeUprightCapture(proxy, maxSide = PHOTO_SIDE) }
    }

    fun freeze(photo: Bitmap) {
        frozenPhoto = photo.asImageBitmap()
        frozenSize = AndroidSize(photo.width, photo.height)
    }

    /** Analyse la photo ; si le résultat est incertain, `retake` en donne une seconde et on garde la meilleure. */
    fun analyzePhoto(photo: Bitmap, retake: (suspend () -> Bitmap)? = null) {
        liveEnabled.set(false)
        freeze(photo)
        phase = PhotoPhase.ANALYZING
        scope.launch {
            runCatching {
                val first = analyze(photo)
                if (first.confidence >= SURE_CONFIDENCE || retake == null) return@runCatching first
                // Reflet ou flou : la carte est encore devant l'appareil, une autre photo suffit souvent.
                val again = runCatching { retake().let { it to analyze(it) } }.getOrNull()
                if (again != null && again.second.confidence > first.confidence) {
                    freeze(again.first)
                    again.second
                } else {
                    first
                }
            }.onSuccess { o ->
                outcome = o
                phase = if (o.candidates.isEmpty() && o.sealed.isEmpty()) PhotoPhase.NOT_FOUND else PhotoPhase.RESULT
                if (phase == PhotoPhase.RESULT) markFirstScanDone(context)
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
            runCatching { takePhoto() }
                .onSuccess { analyzePhoto(it, retake = ::takePhoto) }
                .onFailure {
                    errorMessage = context.getString(R.string.scan_capture_error, it.message ?: it.javaClass.simpleName)
                    phase = PhotoPhase.NOT_FOUND
                }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { runCatching { decodeGalleryImage(context, uri, maxSide = PHOTO_SIDE) }.getOrNull() }
            if (bmp != null) {
                analyzePhoto(bmp)
            } else {
                errorMessage = context.getString(R.string.scan_photo_gallery_error)
                phase = PhotoPhase.NOT_FOUND
            }
        }
    }

    /** Mise au point et exposition sur la carte qui vient d'entrer dans le cadre, pas sur la table. */
    fun focusOn(d: FfiFrameDetection, now: Long) {
        val camera = boundCamera ?: return
        val view = previewViewRef ?: return
        if (now - lastFocusMs.get() < REFOCUS_MS) return
        lastFocusMs.set(now)
        val centre = d.quad.points().reduce { a, b -> a + b } / 4f
        // L'image détectée est déjà à l'endroit ; l'aperçu la montre agrandie pour remplir l'écran.
        val scale = max(view.width / d.frameWidth.toFloat(), view.height / d.frameHeight.toFloat())
        val x = view.width / 2f + (centre.x - d.frameWidth.toFloat() / 2f) * scale
        val y = view.height / 2f + (centre.y - d.frameHeight.toFloat() / 2f) * scale
        val point = view.meteringPointFactory.createPoint(x, y)
        runCatching {
            camera.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4, TimeUnit.SECONDS)
                    .build()
            )
        }
    }

    // Prise de vue automatique quand la carte reste immobile dans le cadre.
    fun onFrameDetection(d: FfiFrameDetection?, now: Long) {
        if (!liveEnabled.get() || (phase != PhotoPhase.AIMING && phase != PhotoPhase.STEADY)) return
        awaitingNext = gate.blocks(d?.quad?.points(), d?.frameWidth?.toFloat() ?: 0f, now)
        if (awaitingNext) return
        val usable = d != null && d.confidence >= 0.45f &&
            d.quad.area() >= 0.08f * d.frameWidth.toFloat() * d.frameHeight.toFloat()
        if (usable && phase == PhotoPhase.AIMING) focusOn(d, now)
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

    Column(modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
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
                    PhotoPhase.AIMING -> stringResource(
                        when {
                            awaitingNext -> R.string.scan_next_card
                            cameraReady -> R.string.scan_photo_place
                            else -> R.string.scan_photo_starting
                        }
                    )
                    PhotoPhase.STEADY -> stringResource(R.string.scan_photo_hold)
                    PhotoPhase.CAPTURING -> stringResource(R.string.scan_photo_capturing)
                    PhotoPhase.ANALYZING -> stringResource(R.string.scan_photo_analyzing)
                    PhotoPhase.RESULT -> stringResource(R.string.scan_photo_found)
                    PhotoPhase.NOT_FOUND -> stringResource(R.string.scan_photo_not_found)
                },
                active = phase == PhotoPhase.STEADY || phase == PhotoPhase.RESULT || awaitingNext,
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
        val onAdded: (ScannedCard) -> Unit = { added ->
            session.add(added)
            onCollectionUpdated()
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            gate.arm()
            awaitingNext = true
            resetToAiming()
        }
        if (phase == PhotoPhase.RESULT && o != null && o.sealed.isNotEmpty()) {
            SealedResultPanel(
                engine = engine,
                candidates = o.sealed,
                onRescan = { resetToAiming() },
                onOpenSealed = onOpenSealed,
                onAdded = onAdded,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        } else if (phase == PhotoPhase.RESULT && o != null) {
            ScanResultPanel(
                engine = engine,
                outcome = o,
                onRescan = { resetToAiming() },
                onOpenCard = onOpenCard,
                onAdded = onAdded,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        } else if (phase == PhotoPhase.NOT_FOUND) {
            NotFoundPanel(
                engine = engine,
                outcome = o,
                errorMessage = errorMessage,
                onRescan = { resetToAiming() },
                onPick = { picked ->
                    // La carte cherchée à la main s'ajoute comme une carte reconnue, sans quitter le scanner.
                    if (o == null) {
                        onOpenCard(picked.id)
                    } else {
                        outcome = o.copy(picked = picked)
                        phase = PhotoPhase.RESULT
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
    if (session.isNotEmpty()) {
        ScanSessionStrip(session, onOpen = { showSession = true }, onUndo = { remove(session.last()) })
    }
    }

    if (showSession && session.isNotEmpty()) {
        ScanSessionSheet(
            cards = session,
            onRemove = ::remove,
            onOpen = { item ->
                showSession = false
                if (item.sealed) onOpenSealed(item.cardId) else onOpenCard(item.cardId)
            },
            onDismiss = { showSession = false }
        )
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
