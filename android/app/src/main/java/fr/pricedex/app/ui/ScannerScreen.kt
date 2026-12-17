package fr.pricedex.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pricedex.app.R
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Size as AndroidSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.DarkPriceDexColors
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiBinderPageMatch
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCenteringReport
import uniffi.pricedex_ffi.FfiGradingRoi
import uniffi.pricedex_ffi.FfiParsedSlab
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class ScannerMode(@androidx.annotation.StringRes val labelRes: Int) {
    CARD(R.string.scan_mode_card),
    PAGE_3X3(R.string.scan_mode_page),
    PREGRADE(R.string.scan_mode_pregrade),
    BARCODE_SLAB(R.string.scan_mode_barcode)
}

@OptIn(ExperimentalGetImage::class)
@Composable
fun ScannerScreen(
    engine: PriceDexEngine,
    onOpenCard: (String) -> Unit,
    onOpenSealed: (String) -> Unit = {},
    onCollectionUpdated: () -> Unit,
    onTradeQrScanned: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var mode by remember { mutableStateOf(ScannerMode.CARD) }
    val currentMode by rememberUpdatedState(mode)
    var autoScanEnabled by remember { mutableStateOf(true) }
    val currentAutoScan by rememberUpdatedState(autoScanEnabled)
    var scanLocked by remember { mutableStateOf(false) }
    val currentScanLocked by rememberUpdatedState(scanLocked)
    var torchEnabled by remember { mutableStateOf(false) }
    var zoomRatio by remember { mutableFloatStateOf(1.0f) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var rebindCameraCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var pendingAddCandidate by remember { mutableStateOf<Pair<FfiScanCandidate, FfiCard?>?>(null) }
    var detectedLang by remember { mutableStateOf("FR") }
    var liveSignals by remember { mutableStateOf(OcrLiveSignals()) }
    val consensus = remember { ScanConsensusAccumulator() }
    val lastAutoScanMs = remember { AtomicLong(0L) }
    val isAnalyzingFrame = remember { AtomicBoolean(false) }
    var candidates by remember { mutableStateOf<List<FfiScanCandidate>>(emptyList()) }
    var pageMatches by remember { mutableStateOf<List<FfiBinderPageMatch>>(emptyList()) }
    var showWrongCardSearch by remember { mutableStateOf(false) }
    var correctionQuery by remember { mutableStateOf("") }
    var correctionResults by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    var centering by remember { mutableStateOf<FfiCenteringReport?>(null) }
    var gradingRoi by remember { mutableStateOf<FfiGradingRoi?>(null) }
    // Pré-gradation : carte reconnue sur la photo (pour la rentabilité) et contour trouvé ou non.
    var gradedCardLabel by remember { mutableStateOf<String?>(null) }
    var gradeEdgesFound by remember { mutableStateOf(true) }
    var scannedSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var parsedSlab by remember { mutableStateOf<FfiParsedSlab?>(null) }
    var showSlabSaveDialog by remember { mutableStateOf(false) }
    var slabGrade by remember { mutableStateOf(10.0f) }
    var slabQuery by remember { mutableStateOf("") }
    var slabResults by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    var statusMessage by remember { mutableStateOf(context.getString(R.string.scan_hint_card_focus)) }
    val scope = rememberCoroutineScope()

    // Recherches de correction et de slab : lancées hors du thread principal, avec un court délai
    // pour ne pas interroger la base à chaque frappe.
    LaunchedEffect(correctionQuery, showWrongCardSearch) {
        if (!showWrongCardSearch) return@LaunchedEffect
        val q = correctionQuery
        delay(150)
        correctionResults = onEngine { runCatching { engine.searchCards(q, 12u) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(slabQuery, showSlabSaveDialog) {
        if (!showSlabSaveDialog) return@LaunchedEffect
        val q = slabQuery
        delay(150)
        slabResults = onEngine { runCatching { engine.searchCards(q, 6u) }.getOrDefault(emptyList()) }
    }

    /** Adds to the collection off the main thread; reports the outcome in the status line. */
    fun addToCollection(success: String, add: () -> Unit) {
        scope.launch {
            runCatching { onEngine(add) }
                .onSuccess {
                    onCollectionUpdated()
                    statusMessage = success
                }
                .onFailure { statusMessage = context.getString(R.string.err_add_failed_detail, it.message ?: it.javaClass.simpleName) }
        }
    }
    var lastBarcode by remember { mutableStateOf<String?>(null) }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val barcodeScanner = remember { BarcodeScanning.getClient() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val japaneseTextRecognizer = remember { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    // Gère proprement le passage en arrière-plan / retour multitâche (évite caméra noire ou figée)
    DisposableEffect(lifecycleOwner) {
        var wasPaused = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    wasPaused = true
                    torchEnabled = false
                    isAnalyzingFrame.set(false)
                    consensus.reset()
                    runCatching { boundCamera?.cameraControl?.enableTorch(false) }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isAnalyzingFrame.set(false)
                    lastBarcode = null
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    hasCameraPermission = granted
                    // En mode carte, c'est CardPhotoScanner qui tient la caméra et la relance lui-même.
                    if (wasPaused && granted && mode != ScannerMode.CARD) {
                        wasPaused = false
                        val pv = previewViewRef
                        if (pv != null) {
                            pv.post { runCatching { rebindCameraCallback?.invoke() } }
                        } else {
                            runCatching { rebindCameraCallback?.invoke() }
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
            runCatching { cameraProviderRef?.unbindAll() }
            runCatching { barcodeScanner.close() }
            runCatching { textRecognizer.close() }
            runCatching { japaneseTextRecognizer.close() }
            runCatching { cameraExecutor.shutdown() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianPalette.Background)
    ) {
        // Segmented Control style Linear / Finary
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            HairlineCard(
                cornerRadius = 12.dp,
                backgroundColor = ObsidianPalette.Surface,
                borderColor = ObsidianPalette.Border,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ScannerMode.entries.forEach { m ->
                        val selected = mode == m
                        Surface(
                            onClick = {
                                mode = m
                                scanLocked = false
                                lastBarcode = null
                                consensus.reset()
                                liveSignals = OcrLiveSignals()
                                candidates = emptyList()
                                pageMatches = emptyList()
                                centering = null
                                gradingRoi = null
                                gradedCardLabel = null
                                gradeEdgesFound = true
                                scannedSealed = null
                                parsedSlab = null
                                statusMessage = when (m) {
                                    ScannerMode.CARD -> context.getString(R.string.scan_hint_card_focus)
                                    ScannerMode.PAGE_3X3 -> context.getString(R.string.scan_hint_page)
                                    ScannerMode.PREGRADE -> context.getString(R.string.scan_hint_pregrade)
                                    ScannerMode.BARCODE_SLAB -> context.getString(R.string.scan_hint_barcode)
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) ObsidianPalette.SurfaceElevated else Color.Transparent,
                            border = if (selected) BorderStroke(1.dp, ObsidianPalette.Border) else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = stringResource(m.labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }

        if (mode == ScannerMode.CARD) {
            // Mode carte : parcours photo (viser, capture automatique, analyse HD, résultat).
            CardPhotoScanner(
                engine = engine,
                hasCameraPermission = hasCameraPermission,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onOpenCard = onOpenCard,
                onCollectionUpdated = onCollectionUpdated,
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        } else {
            // Zone Caméra dans un cadre élégant arrondi (avec tap-to-focus + flash)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(ObsidianPalette.Backdrop)
                    .pointerInput(boundCamera, previewViewRef) {
                        detectTapGestures { offset ->
                            val cam = boundCamera ?: return@detectTapGestures
                            val pv = previewViewRef ?: return@detectTapGestures
                            val point = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build()
                            cam.cameraControl.startFocusAndMetering(action)
                        }
                    }
            ) {
                if (hasCameraPermission) {
                    AndroidView(
                        factory = { ctx ->
                            val previewView = PreviewView(ctx)
                            previewViewRef = previewView
                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener({
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val resSelector = ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            AndroidSize(1440, 1920),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                        )
                                    )
                                    .build()
                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(resSelector)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()

                                analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                    val activeMode = currentMode
                                    if (activeMode != ScannerMode.BARCODE_SLAB &&
                                        !(activeMode == ScannerMode.CARD && currentAutoScan && !currentScanLocked)
                                    ) {
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }
                                    if (!isAnalyzingFrame.compareAndSet(false, true)) {
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }

                                    if (activeMode == ScannerMode.CARD) {
                                        val nowMs = System.currentTimeMillis()
                                        if (nowMs - lastAutoScanMs.get() < 550L) {
                                            isAnalyzingFrame.set(false)
                                            imageProxy.close()
                                            return@setAnalyzer
                                        }
                                        lastAutoScanMs.set(nowMs)

                                        val croppedPair = runCatching { cropImageProxyForCardV2(imageProxy) }.getOrNull()
                                        imageProxy.close()
                                        if (croppedPair == null) {
                                            isAnalyzingFrame.set(false)
                                            return@setAnalyzer
                                        }
                                        val (cardBmp, dhashJpeg) = croppedPair
                                        try {
                                            val frameOcr = runMultiZoneCardOcr(
                                                cardBitmap = cardBmp,
                                                recognizer = textRecognizer,
                                                japaneseRecognizer = japaneseTextRecognizer,
                                                isHighPrecisionCapture = false
                                            )
                                            val merged = consensus.mergeFrame(frameOcr, nowMs)
                                            val hint = merged.taggedOcr.takeIf { it.isNotBlank() }
                                            val res = if (hint != null) {
                                                runCatching { engine.scanCardHybrid(dhashJpeg, hint, 5u) }.getOrDefault(emptyList())
                                            } else {
                                                emptyList()
                                            }
                                            val top = res.firstOrNull()
                                            val votes = consensus.recordCandidateVote(
                                                if (top != null && top.matchedByOcr && top.confidence >= 0.65f) top.cardId else null
                                            )
                                            val shouldLock = top != null && top.matchedByOcr &&
                                                (top.confidence >= 0.90f || (top.confidence >= 0.72f && votes >= 2))

                                            ContextCompat.getMainExecutor(ctx).execute {
                                                liveSignals = merged.signals
                                                detectedLang = merged.signals.detectedLang
                                                if (top != null && top.confidence >= 0.45f) {
                                                    candidates = res
                                                    if (shouldLock) {
                                                        scanLocked = true
                                                        statusMessage = context.getString(R.string.scan_locked, top.nameFr, top.number, (top.confidence * 100).toInt())
                                                    } else {
                                                        statusMessage = "${top.nameFr} #${top.number} · ${(top.confidence * 100).toInt()} % (stabilise…)"
                                                    }
                                                } else {
                                                    val sigSummary = listOfNotNull(
                                                        merged.signals.detectedName,
                                                        merged.signals.detectedNumber,
                                                        merged.signals.detectedSetCode
                                                    ).joinToString(" · ")
                                                    if (sigSummary.isNotBlank()) {
                                                        statusMessage = context.getString(R.string.scan_read, sigSummary)
                                                    }
                                                }
                                            }
                                        } finally {
                                            cardBmp.recycle()
                                            isAnalyzingFrame.set(false)
                                        }
                                        return@setAnalyzer
                                    }

                                    val mediaImage = imageProxy.image
                                    if (mediaImage == null) {
                                        isAnalyzingFrame.set(false)
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }
                                    val input = InputImage.fromMediaImage(
                                        mediaImage,
                                        imageProxy.imageInfo.rotationDegrees
                                    )
                                    barcodeScanner.process(input)
                                        .addOnSuccessListener(cameraExecutor) { barcodes ->
                                            val raw = barcodes.firstOrNull()?.rawValue
                                            if (!raw.isNullOrBlank() && raw != lastBarcode) {
                                                lastBarcode = raw
                                                if (raw.startsWith("pricedex://trade/")) {
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        statusMessage = context.getString(R.string.scan_trade_imported)
                                                        onTradeQrScanned(raw)
                                                    }
                                                } else {
                                                    val sealed = runCatching { engine.scanSealedBarcode(raw) }.getOrNull()
                                                    val slab = runCatching { engine.parseSlabQr(raw) }.getOrNull()
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        scannedSealed = sealed
                                                        parsedSlab = slab
                                                        statusMessage = when {
                                                            sealed != null -> context.getString(R.string.scan_sealed_found, sealed.nameFr)
                                                            slab != null -> "Slab ${slab.company} #${slab.certNumber}"
                                                            else -> context.getString(R.string.scan_code_detected, raw)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        .addOnCompleteListener(cameraExecutor) {
                                            imageProxy.close()
                                            isAnalyzingFrame.set(false)
                                        }
                                }

                                cameraProviderRef = cameraProvider
                                val doBind = {
                                    runCatching {
                                        cameraProvider.unbindAll()
                                        boundCamera = cameraProvider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview,
                                            imageCapture,
                                            analysis
                                        )
                                    }
                                    Unit
                                }
                                rebindCameraCallback = doBind
                                doBind()
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = ObsidianPalette.TextMuted,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.camera_needed),
                            color = ObsidianPalette.TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ObsidianPalette.Accent,
                                contentColor = ObsidianPalette.OnAccent
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(stringResource(R.string.allow_camera), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (mode != ScannerMode.BARCODE_SLAB) {
                    ObsidianCenteringOverlay(
                        showCenteringGuides = mode == ScannerMode.PREGRADE,
                        showBinderGrid = mode == ScannerMode.PAGE_3X3,
                        showOcrZoneGuides = mode == ScannerMode.CARD,
                        psaEligible = if (mode == ScannerMode.PREGRADE) centering?.psa10Eligible else null,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Badge statut discret en haut
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            top = 12.dp,
                            start = 12.dp,
                            end = if (mode == ScannerMode.CARD) 186.dp else 60.dp
                        )
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianPalette.Background.copy(alpha = 0.8f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = statusMessage,
                        color = ObsidianPalette.TextPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Contrôles haut-droite : Zoom 1×/1.5×/2× + Flash / Torche + Auto ON/OFF
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasCameraPermission && mode == ScannerMode.CARD) {
                        Surface(
                            onClick = {
                                val nextZoom = when {
                                    zoomRatio < 1.25f -> 1.5f
                                    zoomRatio < 1.75f -> 2.0f
                                    else -> 1.0f
                                }
                                val maxZoom = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 2.0f
                                val applied = nextZoom.coerceAtMost(maxZoom)
                                zoomRatio = applied
                                runCatching { boundCamera?.cameraControl?.setZoomRatio(applied) }
                            },
                            shape = RoundedCornerShape(50),
                            color = if (zoomRatio > 1.05f) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated.copy(alpha = 0.8f),
                            border = BorderStroke(1.dp, if (zoomRatio > 1.05f) ObsidianPalette.Accent else ObsidianPalette.Border)
                        ) {
                            Text(
                                text = if (zoomRatio == 1.5f) "1.5×" else "${zoomRatio.toInt()}×",
                                color = if (zoomRatio > 1.05f) ObsidianPalette.Accent else ObsidianPalette.TextPrimary,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }
                    if (hasCameraPermission) {
                        Surface(
                            onClick = {
                                val next = !torchEnabled
                                torchEnabled = next
                                runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                            },
                            shape = RoundedCornerShape(50),
                            color = if (torchEnabled) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated.copy(alpha = 0.8f),
                            border = BorderStroke(1.dp, if (torchEnabled) ObsidianPalette.Accent else ObsidianPalette.Border)
                        ) {
                            Icon(
                                imageVector = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = stringResource(R.string.flash),
                                tint = if (torchEnabled) ObsidianPalette.Accent else ObsidianPalette.TextMuted,
                                modifier = Modifier.padding(6.dp).size(15.dp)
                            )
                        }
                    }
                    if (mode == ScannerMode.CARD) {
                        Surface(
                            onClick = {
                                if (scanLocked) {
                                    scanLocked = false
                                    autoScanEnabled = true
                                    consensus.reset()
                                    liveSignals = OcrLiveSignals()
                                    candidates = emptyList()
                                    statusMessage = context.getString(R.string.scan_new_card)
                                } else {
                                    autoScanEnabled = !autoScanEnabled
                                    statusMessage = if (autoScanEnabled) {
                                        context.getString(R.string.scan_auto_on_msg)
                                    } else {
                                        context.getString(R.string.scan_auto_paused_msg)
                                    }
                                }
                            },
                            shape = RoundedCornerShape(50),
                            color = when {
                                scanLocked -> ObsidianPalette.AccentTint
                                autoScanEnabled -> ObsidianPalette.AccentTint
                                else -> ObsidianPalette.SurfaceElevated.copy(alpha = 0.8f)
                            },
                            border = BorderStroke(
                                1.dp,
                                when {
                                    scanLocked -> ObsidianPalette.Accent
                                    autoScanEnabled -> ObsidianPalette.Accent
                                    else -> ObsidianPalette.Border
                                }
                            )
                        ) {
                            Text(
                                text = when {
                                    scanLocked -> stringResource(R.string.scan_restart)
                                    autoScanEnabled -> "Auto ON"
                                    else -> "Auto OFF"
                                },
                                color = when {
                                    scanLocked -> ObsidianPalette.Accent
                                    autoScanEnabled -> ObsidianPalette.Accent
                                    else -> ObsidianPalette.TextMuted
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Bouton d'action flottant en bas du viseur
                if (mode != ScannerMode.BARCODE_SLAB) {
                    Button(
                        enabled = hasCameraPermission,
                        onClick = {
                            if (mode == ScannerMode.CARD && scanLocked) {
                                scanLocked = false
                                consensus.reset()
                                liveSignals = OcrLiveSignals()
                                candidates = emptyList()
                                statusMessage = context.getString(R.string.scan_new_card)
                                return@Button
                            }
                            scanLocked = false
                            statusMessage = when (mode) {
                                ScannerMode.PAGE_3X3 -> context.getString(R.string.scan_processing_page)
                                ScannerMode.CARD -> context.getString(R.string.scan_processing_card)
                                else -> context.getString(R.string.scan_processing_pregrade)
                            }
                            imageCapture.takePicture(
                                cameraExecutor,
                                object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        if (mode == ScannerMode.PAGE_3X3) {
                                            val fullJpeg = runCatching { extractFullFrameJpeg(image) }.getOrNull()
                                            image.close()
                                            val matches = if (fullJpeg != null) {
                                                runCatching { engine.scanBinderPage(fullJpeg) }.getOrDefault(emptyList())
                                            } else emptyList()
                                            ContextCompat.getMainExecutor(context).execute {
                                                pageMatches = matches
                                                statusMessage = if (matches.isNotEmpty()) {
                                                    context.resources.getQuantityString(R.plurals.scan_page_recognized, matches.size, matches.size)
                                                } else {
                                                    context.getString(R.string.scan_page_none)
                                                }
                                            }
                                            return
                                        }

                                        if (mode == ScannerMode.PREGRADE) {
                                            // Centrage mesuré sur la carte détourée et redressée (bords réels de la
                                            // carte), puis carte identifiée par son image pour estimer la rentabilité.
                                            val photo = runCatching { decodeUprightCapture(image, maxSide = 2000) }.getOrNull()
                                            val jpeg = photo?.let { bmp ->
                                                ByteArrayOutputStream().use { out ->
                                                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                                                    bmp.recycle()
                                                    out.toByteArray()
                                                }
                                            }
                                            val located = jpeg?.let { runCatching { engine.locateCardInPhoto(it) }.getOrNull() }
                                            val report = located?.let { runCatching { engine.analyzeCentering(it.cardJpeg) }.getOrNull() }
                                            if (located == null || report == null) {
                                                ContextCompat.getMainExecutor(context).execute {
                                                    statusMessage = context.getString(R.string.scan_borders_failed)
                                                }
                                                return
                                            }
                                            val identified = runCatching { engine.identifyCard(located.visualHashes, null, 3u) }.getOrDefault(emptyList())
                                            val best = identified.firstOrNull()?.takeIf { it.confidence >= 0.5f }
                                            val roi = best?.let { card ->
                                                runCatching {
                                                    engine.estimateGradingRoi(
                                                        catalogId = card.cardId,
                                                        language = if (card.cardId.startsWith("pkmn-jp-")) "JP" else "FR",
                                                        company = "PSA",
                                                        probGrade10 = report.estimatedGrade10Prob
                                                    )
                                                }.getOrNull()
                                            }
                                            ContextCompat.getMainExecutor(context).execute {
                                                centering = report
                                                gradingRoi = roi
                                                gradeEdgesFound = located.detected
                                                gradedCardLabel = best?.let { "${it.nameFr} #${it.number}" }
                                                statusMessage = "G/D ${report.horizontalLeftPct.toInt()}/${report.horizontalRightPct.toInt()} · H/B ${report.verticalTopPct.toInt()}/${report.verticalBottomPct.toInt()}"
                                            }
                                            return
                                        }

                                        val croppedPair = runCatching { cropHighResCaptureForCardV2(image) }.getOrNull()
                                        image.close()
                                        if (croppedPair == null) {
                                            ContextCompat.getMainExecutor(context).execute {
                                                statusMessage = context.getString(R.string.scan_blurry)
                                            }
                                            return
                                        }
                                        val (croppedBitmap, croppedJpeg) = croppedPair

                                        if (mode == ScannerMode.CARD) {
                                            try {
                                                val frameOcr = runMultiZoneCardOcr(
                                                    cardBitmap = croppedBitmap,
                                                    recognizer = textRecognizer,
                                                    japaneseRecognizer = japaneseTextRecognizer,
                                                    isHighPrecisionCapture = true
                                                )
                                                val merged = consensus.mergeFrame(frameOcr)
                                                val ocrHint = merged.taggedOcr.takeIf { it.isNotBlank() }
                                                val res = if (ocrHint != null) {
                                                    runCatching { engine.scanCardHybrid(croppedJpeg, ocrHint, 5u) }.getOrDefault(emptyList())
                                                } else {
                                                    emptyList()
                                                }
                                                ContextCompat.getMainExecutor(context).execute {
                                                    liveSignals = merged.signals
                                                    detectedLang = merged.signals.detectedLang
                                                    candidates = res
                                                    scanLocked = res.isNotEmpty()
                                                    statusMessage = res.firstOrNull()?.let {
                                                        "✓ ${it.nameFr} #${it.number} (${merged.signals.detectedLang}) · ${(it.confidence * 100).toInt()} %"
                                                    } ?: context.getString(R.string.scan_unreadable)
                                                }
                                            } finally {
                                                croppedBitmap.recycle()
                                            }
                                        } else {
                                            croppedBitmap.recycle()
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            statusMessage = context.getString(R.string.scan_capture_error, exception.message ?: exception.javaClass.simpleName)
                                        }
                                    }
                                }
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (mode == ScannerMode.CARD || mode == ScannerMode.PAGE_3X3) ObsidianPalette.Accent else ObsidianPalette.Accent,
                            contentColor = ObsidianPalette.Background
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 14.dp)
                    ) {
                        Icon(
                            imageVector = when (mode) {
                                ScannerMode.PAGE_3X3 -> Icons.Rounded.GridOn
                                ScannerMode.CARD -> if (scanLocked) Icons.Rounded.Refresh else Icons.Rounded.QrCodeScanner
                                else -> Icons.Rounded.CenterFocusStrong
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when (mode) {
                                ScannerMode.PAGE_3X3 -> stringResource(R.string.scan_btn_page)
                                ScannerMode.CARD -> stringResource(if (scanLocked) R.string.scan_btn_another else R.string.scan_btn_capture_hd)
                                else -> stringResource(R.string.scan_btn_pregrade)
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Carte de résultat Hairline sous la caméra
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                HairlineCard(
                    cornerRadius = 16.dp,
                    borderColor = when {
                        mode == ScannerMode.PREGRADE && centering?.psa10Eligible == true -> ObsidianPalette.Gain
                        mode == ScannerMode.PREGRADE && centering?.psa10Eligible == false -> ObsidianPalette.Accent
                        mode == ScannerMode.CARD && candidates.isNotEmpty() -> ObsidianPalette.Accent.copy(alpha = 0.5f)
                        else -> ObsidianPalette.Border
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (mode == ScannerMode.CARD && candidates.isNotEmpty()) {
                            val top = candidates.first()
                            var topDetail by remember(top.cardId) { mutableStateOf<FfiCard?>(null) }
                            LaunchedEffect(top.cardId) {
                                topDetail = onEngine { runCatching { engine.getCardDetail(top.cardId).card }.getOrNull() }
                            }
                            OcrSignalsRow(signals = liveSignals)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CardArtworkImage(
                                    imageUrl = topDetail?.imageUrl,
                                    cardName = top.nameFr,
                                    cardNumber = top.number,
                                    thumbnail = true,
                                    compactPlaceholder = true,
                                    modifier = Modifier
                                        .width(46.dp)
                                        .height(64.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = top.nameFr,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ObsidianPalette.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append("#${top.number}")
                                            topDetail?.setId?.removePrefix("pkmn-")?.uppercase()?.let {
                                                append(" · $it")
                                            }
                                            topDetail?.marketPriceEurCents?.let {
                                                append(" · ${String.format("%.2f €", it / 100.0)}")
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianPalette.Gain,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    StatusPill(
                                        text = "${if (top.matchedByOcr) "OCR Multi-Zones" else "Vision"} · $detectedLang · ${(top.confidence * 100).toInt()} %",
                                        textColor = ObsidianPalette.Gain,
                                        backgroundColor = ObsidianPalette.GainTint
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = { onOpenCard(top.cardId) },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, ObsidianPalette.Border),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(stringResource(R.string.card_sheet), color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            pendingAddCandidate = top to topDetail
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ObsidianPalette.Accent,
                                            contentColor = ObsidianPalette.OnAccent
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Text(stringResource(R.string.add), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                    candidates.drop(1).take(2).forEach { alt ->
                                        Surface(
                                            onClick = {
                                                // Bascule cette variante en carte principale en 1 tap
                                                candidates = listOf(alt) + candidates.filterNot { it.cardId == alt.cardId }
                                                scanLocked = true
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = ObsidianPalette.SurfaceElevated,
                                            border = BorderStroke(1.dp, ObsidianPalette.Border)
                                        ) {
                                            Text(
                                                text = "${alt.nameFr} #${alt.number}",
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                fontSize = 11.sp,
                                                color = ObsidianPalette.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        correctionQuery = liveSignals.detectedNumber
                                            ?: liveSignals.detectedName
                                            ?: top.nameFr.substringBefore(" ")
                                        showWrongCardSearch = true
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(14.dp), tint = ObsidianPalette.Accent)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.other_q), fontSize = 11.sp, color = ObsidianPalette.Accent)
                                }
                            }
                        } else if (mode == ScannerMode.PAGE_3X3 && pageMatches.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = pluralStringResource(R.plurals.scan_page_detected, pageMatches.size, pageMatches.size),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ObsidianPalette.TextPrimary
                                )
                                Button(
                                    onClick = {
                                        val matches = pageMatches
                                        pageMatches = emptyList()
                                        addToCollection(context.resources.getQuantityString(R.plurals.scan_page_added, matches.size, matches.size)) {
                                        matches.forEach { m ->
                                            engine.addCardToCollection(
                                                FfiAddCardRequest(
                                                    catalogId = m.cardId,
                                                    binderId = null,
                                                    language = "FR",
                                                    finish = engine.getCardDetail(m.cardId).defaultFinish,
                                                    condition = "NM",
                                                    gradedCompany = null,
                                                    gradedScore = null,
                                                    gradedCert = null,
                                                    quantity = 1u,
                                                    purchasePriceCents = null,
                                                    purchaseCurrency = "EUR",
                                                    notes = context.getString(R.string.notes_scan_page)
                                                )
                                            )
                                        }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ObsidianPalette.Accent,
                                        contentColor = ObsidianPalette.Background
                                    ),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(stringResource(R.string.add_all), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                }
                            }
                            Text(
                                text = pageMatches.joinToString(" · ") { "#${it.slotIndex + 1u} ${it.nameFr}" },
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary,
                                maxLines = 2
                            )
                        } else if (mode == ScannerMode.PREGRADE && centering != null) {
                            val c = centering!!
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.scan_centering_grade, String.format("%.1f", c.centeringSubgrade)),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ObsidianPalette.TextPrimary
                                )
                                StatusPill(
                                    text = stringResource(if (c.psa10Eligible) R.string.scan_psa10_eligible else R.string.scan_psa9_likely),
                                    textColor = if (c.psa10Eligible) ObsidianPalette.Gain else ObsidianPalette.Accent,
                                    backgroundColor = if (c.psa10Eligible) ObsidianPalette.GainTint else ObsidianPalette.AccentTint
                                )
                            }
                            Text(
                                text = gradedCardLabel?.let { stringResource(R.string.pregrade_card, it) } ?: stringResource(R.string.pregrade_card_unknown),
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!gradeEdgesFound) {
                                Text(
                                    text = stringResource(R.string.pregrade_edges_not_found),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.Danger
                                )
                            }
                            gradingRoi?.let { roi ->
                                Text(
                                    text = roi.verdict,
                                    color = if (roi.recommended) ObsidianPalette.Gain else ObsidianPalette.Accent,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        } else if (mode == ScannerMode.BARCODE_SLAB && (scannedSealed != null || parsedSlab != null)) {
                            scannedSealed?.let { p ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(p.nameFr, style = MaterialTheme.typography.titleMedium)
                                        p.marketPriceEurCents?.let {
                                            Text(
                                                context.getString(if (p.marketPriceIsEstimate) R.string.scan_sealed_estimated_value else R.string.scan_sealed_price, String.format("%.2f €", it / 100.0)),
                                                color = if (p.marketPriceIsEstimate) ObsidianPalette.TextSecondary else ObsidianPalette.Gain,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = { onOpenSealed(p.id) },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, ObsidianPalette.Border),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Text(stringResource(R.string.card_sheet), color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
                                        }
                                        Button(
                                            onClick = {
                                                addToCollection(context.getString(R.string.scan_item_added, p.nameFr)) {
                                                engine.addSealedToCollection(
                                                    FfiAddSealedRequest(
                                                        catalogId = p.id,
                                                        language = p.language,
                                                        quantity = 1u,
                                                        purchasePriceCents = p.marketPriceEurCents,
                                                        purchaseCurrency = "EUR",
                                                        notes = context.getString(R.string.notes_scanned_ean)
                                                    )
                                                )
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = ObsidianPalette.Accent,
                                                contentColor = ObsidianPalette.OnAccent
                                            ),
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) { Text("+1") }
                                    }
                                }
                            }
                            parsedSlab?.let { s ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Slab ${s.company} · #${s.certNumber}",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = ObsidianPalette.Accent
                                        )
                                        Text(
                                            text = stringResource(R.string.cert_detected),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianPalette.TextMuted
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            slabQuery = ""
                                            showSlabSaveDialog = true
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ObsidianPalette.Accent,
                                            contentColor = ObsidianPalette.Background
                                        ),
                                        shape = RoundedCornerShape(10.dp)
                                    ) { Text(stringResource(R.string.save), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                                }
                            }
                        } else if (mode == ScannerMode.CARD) {
                            OcrSignalsRow(signals = liveSignals)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.align_hint_zoom),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianPalette.TextSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = {
                                        correctionQuery = liveSignals.detectedNumber ?: liveSignals.detectedName ?: ""
                                        showWrongCardSearch = true
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(14.dp), tint = ObsidianPalette.Accent)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.enter_number), fontSize = 11.sp, color = ObsidianPalette.Accent)
                                }
                            }
                        } else {
                            Text(
                                text = when (mode) {
                                    ScannerMode.CARD -> stringResource(R.string.scan_guide_card)
                                    ScannerMode.PAGE_3X3 -> stringResource(R.string.scan_guide_page)
                                    ScannerMode.PREGRADE -> stringResource(R.string.scan_guide_pregrade)
                                    ScannerMode.BARCODE_SLAB -> stringResource(R.string.scan_guide_barcode)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianPalette.TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSlabSaveDialog && parsedSlab != null) {
        val slab = parsedSlab!!
        AlertDialog(
            onDismissRequest = { showSlabSaveDialog = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.save_slab, slab.company, slab.certNumber)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(10.0f, 9.5f, 9.0f, 8.5f, 8.0f).forEach { g ->
                            val active = slabGrade == g
                            Surface(
                                onClick = { slabGrade = g },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.AccentTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.Accent else ObsidianPalette.Border)
                            ) {
                                Text(
                                    text = "$g",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    fontSize = 11.sp,
                                    color = if (active) ObsidianPalette.Accent else ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = slabQuery,
                        onValueChange = { slabQuery = it },
                        label = { Text(stringResource(R.string.pick_slab_card)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    slabResults.take(4).forEach { card ->
                        Surface(
                            onClick = {
                                showSlabSaveDialog = false
                                addToCollection(context.getString(R.string.scan_slab_added, card.nameFr, slab.company, slabGrade)) {
                                engine.addCardToCollection(
                                    FfiAddCardRequest(
                                        catalogId = card.id,
                                        binderId = null,
                                        language = "FR",
                                        finish = "holo",
                                        condition = "MT",
                                        gradedCompany = slab.company,
                                        gradedScore = slabGrade,
                                        gradedCert = slab.certNumber,
                                        quantity = 1u,
                                        purchasePriceCents = card.marketPriceEurCents,
                                        purchaseCurrency = "EUR",
                                        notes = context.getString(R.string.notes_scanned_slab, slab.certNumber)
                                    )
                                )
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = ObsidianPalette.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${card.nameFr} (${card.number})", color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
                                Text("${slab.company} $slabGrade", color = ObsidianPalette.Accent, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSlabSaveDialog = false }) {
                    Text(stringResource(R.string.close), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    if (showWrongCardSearch) {
        AlertDialog(
            onDismissRequest = { showWrongCardSearch = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text(stringResource(R.string.quick_fix)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = correctionQuery,
                        onValueChange = { correctionQuery = it },
                        label = { Text(stringResource(R.string.name_or_number_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    correctionResults.take(5).forEach { card ->
                        Surface(
                            onClick = {
                                showWrongCardSearch = false
                                onOpenCard(card.id)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = ObsidianPalette.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${card.nameFr} (${card.number})", color = ObsidianPalette.TextPrimary, fontSize = 13.sp)
                                card.marketPriceEurCents?.let {
                                    Text(String.format("%.2f €", it / 100.0), color = ObsidianPalette.Gain, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWrongCardSearch = false }) {
                    Text(stringResource(R.string.close), color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    pendingAddCandidate?.let { (candidate, detail) ->
        val defaultLang = if (detail?.setId?.startsWith("pkmn-jp-") == true) "JP" else detectedLang
        QuickAddCardDialog(
            cardName = candidate.nameFr,
            cardNumber = candidate.number,
            defaultLanguage = defaultLang,
            marketPriceEurCents = detail?.marketPriceEurCents,
            onDismiss = { pendingAddCandidate = null },
            onConfirm = { lang, cond, qty, paidCents ->
                val priceLabel = paidCents?.let { String.format("%.2f €", it / 100.0) } ?: context.getString(R.string.scan_no_price)
                addToCollection(context.getString(R.string.scan_card_added, candidate.nameFr, lang, priceLabel)) {
                    engine.addCardToCollection(
                        FfiAddCardRequest(
                            catalogId = candidate.cardId,
                            binderId = null,
                            language = lang,
                            // `detail` is an FfiCard (no finish) and may not be loaded yet.
                            finish = engine.getCardDetail(candidate.cardId).defaultFinish,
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
                pendingAddCandidate = null
                scanLocked = false
                consensus.reset()
                liveSignals = OcrLiveSignals()
                candidates = emptyList()
            }
        )
    }
}

@Composable
private fun OcrSignalsRow(signals: OcrLiveSignals) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val nameOk = !signals.detectedName.isNullOrBlank()
        val numOk = !signals.detectedNumber.isNullOrBlank()
        val setOk = !signals.detectedSetCode.isNullOrBlank()
        OcrSignalChip(
            label = if (nameOk) "✓ ${signals.detectedName}" else "Nom…",
            active = nameOk,
            accent = ObsidianPalette.Accent,
            tint = ObsidianPalette.AccentTint
        )
        OcrSignalChip(
            label = if (numOk) "✓ #${signals.detectedNumber}" else "N°…",
            active = numOk,
            accent = ObsidianPalette.Accent,
            tint = ObsidianPalette.AccentTint
        )
        if (setOk) {
            OcrSignalChip(
                label = "✓ ${signals.detectedSetCode}",
                active = true,
                accent = ObsidianPalette.TextPrimary,
                tint = ObsidianPalette.SurfaceElevated
            )
        } else if (!signals.detectedYear.isNullOrBlank()) {
            OcrSignalChip(
                label = "©${signals.detectedYear}",
                active = true,
                accent = ObsidianPalette.TextSecondary,
                tint = ObsidianPalette.SurfaceElevated
            )
        }
    }
}

@Composable
private fun OcrSignalChip(
    label: String,
    active: Boolean,
    accent: Color,
    tint: Color
) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = if (active) tint else ObsidianPalette.SurfaceElevated,
        border = BorderStroke(0.8.dp, if (active) accent.copy(alpha = 0.55f) else ObsidianPalette.Border)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) accent else ObsidianPalette.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun ObsidianCenteringOverlay(
    showCenteringGuides: Boolean,
    showBinderGrid: Boolean,
    showOcrZoneGuides: Boolean = false,
    psaEligible: Boolean?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (showBinderGrid) {
            val padX = size.width * 0.06f
            val padY = size.height * 0.08f
            val gridW = size.width - padX * 2
            val gridH = size.height - padY * 2
            drawRoundRect(
                color = Color.White.copy(alpha = 0.9f),
                topLeft = Offset(padX, padY),
                size = Size(gridW, gridH),
                cornerRadius = CornerRadius(14f, 14f),
                style = Stroke(width = 3.5f)
            )
            for (i in 1..2) {
                val x = padX + (gridW / 3f) * i
                drawLine(Color.White.copy(alpha = 0.65f), Offset(x, padY), Offset(x, padY + gridH), 2f)
                val y = padY + (gridH / 3f) * i
                drawLine(Color.White.copy(alpha = 0.65f), Offset(padX, y), Offset(padX + gridW, y), 2f)
            }
            return@Canvas
        }

        val cardAspect = 63f / 88f
        val frameWidth = size.width * 0.74f
        val frameHeight = (frameWidth / cardAspect).coerceAtMost(size.height * 0.70f)
        val adjustedWidth = frameHeight * cardAspect
        val left = (size.width - adjustedWidth) / 2f
        val top = (size.height - frameHeight) / 2f

        val borderColor = when {
            psaEligible == true -> DarkPriceDexColors.gain
            psaEligible == false -> Color.White
            else -> Color.White.copy(alpha = 0.85f)
        }

        drawRoundRect(
            color = borderColor,
            topLeft = Offset(left, top),
            size = Size(adjustedWidth, frameHeight),
            cornerRadius = CornerRadius(20f, 20f),
            style = Stroke(width = 4.5f)
        )

        if (showOcrZoneGuides) {
            // Zone HAUT (Nom + PV) : bande pointillée discrète émeraude
            val headerInset = adjustedWidth * 0.04f
            val headerH = frameHeight * 0.16f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.55f),
                topLeft = Offset(left + headerInset, top + frameHeight * 0.03f),
                size = Size(adjustedWidth - headerInset * 2, headerH),
                cornerRadius = CornerRadius(10f, 10f),
                style = Stroke(
                    width = 2.0f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                )
            )
            // Zone BAS (Numéro + Code Série + ©Année) : bande pointillée dorée
            val footerH = frameHeight * 0.15f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.65f),
                topLeft = Offset(left + headerInset, top + frameHeight - footerH - frameHeight * 0.03f),
                size = Size(adjustedWidth - headerInset * 2, footerH),
                cornerRadius = CornerRadius(10f, 10f),
                style = Stroke(
                    width = 2.0f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                )
            )
        }

        if (showCenteringGuides) {
            val insetX = adjustedWidth * 0.075f
            val insetY = frameHeight * 0.065f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.85f),
                topLeft = Offset(left + insetX, top + insetY),
                size = Size(adjustedWidth - insetX * 2, frameHeight - insetY * 2),
                cornerRadius = CornerRadius(12f, 12f),
                style = Stroke(
                    width = 2.8f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                )
            )
            drawLine(
                color = Color.White.copy(alpha = 0.35f),
                start = Offset(left + adjustedWidth / 2f, top),
                end = Offset(left + adjustedWidth / 2f, top + frameHeight),
                strokeWidth = 1.5f
            )
            drawLine(
                color = Color.White.copy(alpha = 0.35f),
                start = Offset(left, top + frameHeight / 2f),
                end = Offset(left + adjustedWidth, top + frameHeight / 2f),
                strokeWidth = 1.5f
            )
        }
    }
}

private fun extractFullFrameJpeg(image: ImageProxy): ByteArray {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ByteArray(0)
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
    val out = ByteArrayOutputStream()
    rotated.compress(Bitmap.CompressFormat.JPEG, 88, out)
    if (rotated !== rawBitmap) rotated.recycle()
    rawBitmap.recycle()
    return out.toByteArray()
}


