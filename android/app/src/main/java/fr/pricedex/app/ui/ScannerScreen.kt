package fr.pricedex.app.ui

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
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import fr.pricedex.app.ui.theme.HairlineCard
import fr.pricedex.app.ui.theme.ObsidianPalette
import fr.pricedex.app.ui.theme.StatusPill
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

enum class ScannerMode(val label: String) {
    CARD("Carte"),
    PAGE_3X3("Page 3×3"),
    PREGRADE("Centrage"),
    BARCODE_SLAB("Scellé/QR")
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
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var rebindCameraCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var pendingAddCandidate by remember { mutableStateOf<Pair<FfiScanCandidate, FfiCard?>?>(null) }
    var detectedLang by remember { mutableStateOf("FR") }
    val lastAutoScanMs = remember { AtomicLong(0L) }
    val isAnalyzingFrame = remember { AtomicBoolean(false) }
    var candidates by remember { mutableStateOf<List<FfiScanCandidate>>(emptyList()) }
    var pageMatches by remember { mutableStateOf<List<FfiBinderPageMatch>>(emptyList()) }
    var showWrongCardSearch by remember { mutableStateOf(false) }
    var correctionQuery by remember { mutableStateOf("") }
    var correctionResults by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    var centering by remember { mutableStateOf<FfiCenteringReport?>(null) }
    var gradingRoi by remember { mutableStateOf<FfiGradingRoi?>(null) }
    var scannedSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var parsedSlab by remember { mutableStateOf<FfiParsedSlab?>(null) }
    var showSlabSaveDialog by remember { mutableStateOf(false) }
    var slabGrade by remember { mutableStateOf(10.0f) }
    var slabQuery by remember { mutableStateOf("") }
    var slabResults by remember { mutableStateOf<List<FfiCard>>(emptyList()) }
    var lastBarcode by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf("Aligne ta carte · Touche l'écran pour la mise au point") }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val barcodeScanner = remember { BarcodeScanning.getClient() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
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
                    runCatching { boundCamera?.cameraControl?.enableTorch(false) }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isAnalyzingFrame.set(false)
                    lastBarcode = null
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    hasCameraPermission = granted
                    if (wasPaused && granted) {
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
                                candidates = emptyList()
                                pageMatches = emptyList()
                                centering = null
                                gradingRoi = null
                                scannedSealed = null
                                parsedSlab = null
                                statusMessage = when (m) {
                                    ScannerMode.CARD -> "Aligne ta carte · Touche l'écran pour la mise au point"
                                    ScannerMode.PAGE_3X3 -> "Cadre les 9 pochettes de ta page de classeur 3×3"
                                    ScannerMode.PREGRADE -> "Mesure centrage G/D · H/B + calcul ROI PSA 10"
                                    ScannerMode.BARCODE_SLAB -> "Vise un code-barres EAN, un QR Slab ou un QR Échange"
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
                                    text = m.label,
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

        // Zone Caméra dans un cadre élégant arrondi (avec tap-to-focus + flash)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF050507))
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
                                        AndroidSize(1280, 960),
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
                                    if (nowMs - lastAutoScanMs.get() < 650L) {
                                        isAnalyzingFrame.set(false)
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }
                                    lastAutoScanMs.set(nowMs)

                                    // Crop EXACTLY the green card frame so OCR reads card title + number cleanly without desk noise!
                                    val croppedPair = runCatching { cropImageProxyForCard(imageProxy) }.getOrNull()
                                    imageProxy.close()
                                    if (croppedPair == null) {
                                        isAnalyzingFrame.set(false)
                                        return@setAnalyzer
                                    }
                                    val (ocrBmp, dhashJpeg) = croppedPair
                                    val input = InputImage.fromBitmap(ocrBmp, 0)

                                    textRecognizer.process(input)
                                        .addOnSuccessListener(cameraExecutor) { visionText ->
                                            val raw = visionText.text.trim()
                                            val hint = raw.takeIf { it.length >= 3 }
                                            val lang = hint?.let { detectLanguageFromOcr(it) } ?: "FR"
                                            val res = runCatching { engine.scanCardHybrid(dhashJpeg, hint, 3u) }.getOrDefault(emptyList())
                                            val top = res.firstOrNull()
                                            val previewLine = raw.lines().firstOrNull { it.trim().length >= 3 }?.trim()?.take(22)
                                            ContextCompat.getMainExecutor(ctx).execute {
                                                if (top != null && top.confidence >= 0.56f) {
                                                    candidates = res
                                                    detectedLang = lang
                                                    if (top.confidence >= 0.80f && top.matchedByOcr) {
                                                        scanLocked = true
                                                        statusMessage = "✓ Verrouillé · ${top.nameFr} ($lang) · ${(top.confidence * 100).toInt()} %"
                                                    } else {
                                                        statusMessage = "${top.nameFr} ($lang) · ${(top.confidence * 100).toInt()} %"
                                                    }
                                                } else if (!previewLine.isNullOrBlank()) {
                                                    statusMessage = "Lecture : « $previewLine »…"
                                                }
                                            }
                                        }
                                        .addOnFailureListener(cameraExecutor) {
                                            if (dhashJpeg.isNotEmpty()) {
                                                val res = runCatching { engine.scanCardHybrid(dhashJpeg, null, 3u) }.getOrDefault(emptyList())
                                                val top = res.firstOrNull()
                                                if (top != null && top.confidence >= 0.72f) {
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        candidates = res
                                                        statusMessage = "Vision · ${top.nameFr} · ${(top.confidence * 100).toInt()} %"
                                                    }
                                                }
                                            }
                                        }
                                        .addOnCompleteListener(cameraExecutor) {
                                            ocrBmp.recycle()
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
                                                    statusMessage = "Salon d'échange importé"
                                                    onTradeQrScanned(raw)
                                                }
                                            } else {
                                                val sealed = runCatching { engine.scanSealedBarcode(raw) }.getOrNull()
                                                val slab = runCatching { engine.parseSlabQr(raw) }.getOrNull()
                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    scannedSealed = sealed
                                                    parsedSlab = slab
                                                    statusMessage = when {
                                                        sealed != null -> "Scellé identifié : ${sealed.nameFr}"
                                                        slab != null -> "Slab ${slab.company} #${slab.certNumber}"
                                                        else -> "Code détecté : $raw"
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
                        text = "Accès caméra requis pour scanner tes cartes et mesurer le centrage",
                        color = ObsidianPalette.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ObsidianPalette.Emerald,
                            contentColor = Color(0xFF042F1E)
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Autoriser la caméra", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (mode != ScannerMode.BARCODE_SLAB) {
                ObsidianCenteringOverlay(
                    showCenteringGuides = mode == ScannerMode.PREGRADE,
                    showBinderGrid = mode == ScannerMode.PAGE_3X3,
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
                        end = if (mode == ScannerMode.CARD) 144.dp else 60.dp
                    )
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCC09090B))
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

            // Contrôles haut-droite : Flash / Torche + Auto ON/OFF
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 10.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasCameraPermission) {
                    Surface(
                        onClick = {
                            val next = !torchEnabled
                            torchEnabled = next
                            runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                        },
                        shape = RoundedCornerShape(50),
                        color = if (torchEnabled) ObsidianPalette.ChampagneTint else Color(0xCC18181B),
                        border = BorderStroke(1.dp, if (torchEnabled) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                    ) {
                        Icon(
                            imageVector = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                            contentDescription = "Flash",
                            tint = if (torchEnabled) ObsidianPalette.ChampagneGold else ObsidianPalette.TextMuted,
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
                                statusMessage = "Scan auto relancé · Aligne la carte"
                            } else {
                                autoScanEnabled = !autoScanEnabled
                                statusMessage = if (autoScanEnabled) {
                                    "Scan auto actif · 57 700+ cartes"
                                } else {
                                    "Scan auto en pause · Appuie pour capturer"
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = when {
                            scanLocked -> ObsidianPalette.ChampagneTint
                            autoScanEnabled -> ObsidianPalette.EmeraldTint
                            else -> Color(0xCC18181B)
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                scanLocked -> ObsidianPalette.ChampagneGold
                                autoScanEnabled -> ObsidianPalette.Emerald
                                else -> ObsidianPalette.Border
                            }
                        )
                    ) {
                        Text(
                            text = when {
                                scanLocked -> "Relancer"
                                autoScanEnabled -> "Auto ON"
                                else -> "Auto OFF"
                            },
                            color = when {
                                scanLocked -> ObsidianPalette.ChampagneGold
                                autoScanEnabled -> ObsidianPalette.EmeraldBright
                                else -> ObsidianPalette.TextMuted
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Bouton d'action flottant en bas du viseur
            if (mode != ScannerMode.BARCODE_SLAB) {
                Button(
                    enabled = hasCameraPermission,
                    onClick = {
                        scanLocked = false
                        statusMessage = when (mode) {
                            ScannerMode.PAGE_3X3 -> "Découpe 3×3 + dHash Rust en cours..."
                            ScannerMode.CARD -> "Capture haute précision + OCR en cours..."
                            else -> "Calcul centrage PSA/BGS en cours..."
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
                                                "${matches.size} / 9 carte(s) reconnue(s) sur la page !"
                                            } else {
                                                "Aucune carte reconnue — rapproche la page 3×3"
                                            }
                                        }
                                        return
                                    }

                                    val croppedPair = runCatching { cropCardFrame(image) }.getOrNull()
                                    image.close()
                                    if (croppedPair == null) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            statusMessage = "Capture floue — touche l'écran pour faire le point"
                                        }
                                        return
                                    }
                                    val (croppedBitmap, croppedJpeg) = croppedPair

                                    if (mode == ScannerMode.CARD) {
                                        val mlInput = InputImage.fromBitmap(croppedBitmap, 0)
                                        textRecognizer.process(mlInput)
                                            .addOnSuccessListener(cameraExecutor) { visionText ->
                                                val ocrHint = visionText.text.takeIf { it.isNotBlank() }
                                                val lang = ocrHint?.let { detectLanguageFromOcr(it) } ?: "FR"
                                                val res = runCatching { engine.scanCardHybrid(croppedJpeg, ocrHint, 3u) }.getOrDefault(emptyList())
                                                ContextCompat.getMainExecutor(context).execute {
                                                    candidates = res
                                                    detectedLang = lang
                                                    scanLocked = res.isNotEmpty()
                                                    statusMessage = res.firstOrNull()?.let {
                                                        "✓ ${it.nameFr} ($lang) · ${(it.confidence * 100).toInt()} %"
                                                    } ?: "Aucune correspondance — améliore l'éclairage ou utilise le flash"
                                                }
                                            }
                                            .addOnFailureListener(cameraExecutor) {
                                                val res = runCatching { engine.scanCardHybrid(croppedJpeg, null, 3u) }.getOrDefault(emptyList())
                                                ContextCompat.getMainExecutor(context).execute {
                                                    candidates = res
                                                    statusMessage = res.firstOrNull()?.let {
                                                        "${it.nameFr} · ${(it.confidence * 100).toInt()} %"
                                                    } ?: "Aucune correspondance"
                                                }
                                            }
                                            .addOnCompleteListener(cameraExecutor) { croppedBitmap.recycle() }
                                    } else {
                                        croppedBitmap.recycle()
                                        val report = runCatching { engine.analyzeCentering(croppedJpeg) }.getOrNull()
                                        if (report == null) {
                                            ContextCompat.getMainExecutor(context).execute {
                                                statusMessage = "Impossible d'analyser les bordures — réessaie"
                                            }
                                            return
                                        }
                                        val bestCardId = candidates.firstOrNull()?.cardId ?: "pkmn-sv03.5-199"
                                        val roi = runCatching {
                                            engine.estimateGradingRoi(
                                                catalogId = bestCardId,
                                                language = "FR",
                                                company = "PSA",
                                                probGrade10 = report.estimatedGrade10Prob
                                            )
                                        }.getOrNull()
                                        ContextCompat.getMainExecutor(context).execute {
                                            centering = report
                                            gradingRoi = roi
                                            statusMessage = "G/D ${report.horizontalLeftPct.toInt()}/${report.horizontalRightPct.toInt()} · H/B ${report.verticalTopPct.toInt()}/${report.verticalBottomPct.toInt()}"
                                        }
                                    }
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    ContextCompat.getMainExecutor(context).execute {
                                        statusMessage = "Erreur capture : ${exception.message}"
                                    }
                                }
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mode == ScannerMode.CARD || mode == ScannerMode.PAGE_3X3) ObsidianPalette.Emerald else ObsidianPalette.ChampagneGold,
                        contentColor = Color(0xFF09090B)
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
                            ScannerMode.PAGE_3X3 -> "Scanner la page 3×3"
                            ScannerMode.CARD -> if (scanLocked) "Capturer une autre carte" else "Capturer (Haute Précision)"
                            else -> "Analyser centrage & ROI"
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
                    mode == ScannerMode.PREGRADE && centering?.psa10Eligible == true -> ObsidianPalette.Emerald
                    mode == ScannerMode.PREGRADE && centering?.psa10Eligible == false -> ObsidianPalette.ChampagneGold
                    mode == ScannerMode.CARD && candidates.isNotEmpty() -> ObsidianPalette.Emerald.copy(alpha = 0.5f)
                    else -> ObsidianPalette.Border
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == ScannerMode.CARD && candidates.isNotEmpty()) {
                        val top = candidates.first()
                        val topDetail = remember(top.cardId) {
                            runCatching { engine.getCardDetail(top.cardId).card }.getOrNull()
                        }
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
                                        topDetail?.marketPriceEurCents?.let {
                                            append(" · ${String.format("%.2f €", it / 100.0)}")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ObsidianPalette.EmeraldBright,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                                StatusPill(
                                    text = "${if (top.matchedByOcr) "OCR + Vision" else "Vision"} · $detectedLang · ${(top.confidence * 100).toInt()} %",
                                    textColor = ObsidianPalette.EmeraldBright,
                                    backgroundColor = ObsidianPalette.EmeraldTint
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { onOpenCard(top.cardId) },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, ObsidianPalette.Border),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Fiche", color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
                                }
                                Button(
                                    onClick = {
                                        pendingAddCandidate = top to topDetail
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ObsidianPalette.Emerald,
                                        contentColor = Color(0xFF042F1E)
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Text("Ajouter", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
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
                                        onClick = { onOpenCard(alt.cardId) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = ObsidianPalette.SurfaceElevated,
                                        border = BorderStroke(1.dp, ObsidianPalette.Border)
                                    ) {
                                        Text(
                                            text = "${alt.nameFr} #${alt.number}",
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            fontSize = 10.sp,
                                            color = ObsidianPalette.TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                            TextButton(
                                onClick = {
                                    correctionQuery = top.nameFr.substringBefore(" ")
                                    correctionResults = engine.searchCards(correctionQuery, 12u)
                                    showWrongCardSearch = true
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(14.dp), tint = ObsidianPalette.ChampagneGold)
                                Spacer(Modifier.width(4.dp))
                                Text("Pas la bonne ?", fontSize = 11.sp, color = ObsidianPalette.ChampagneGold)
                            }
                        }
                    } else if (mode == ScannerMode.PAGE_3X3 && pageMatches.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${pageMatches.size} carte(s) détectée(s)",
                                style = MaterialTheme.typography.titleMedium,
                                color = ObsidianPalette.TextPrimary
                            )
                            Button(
                                onClick = {
                                    pageMatches.forEach { m ->
                                        engine.addCardToCollection(
                                            FfiAddCardRequest(
                                                catalogId = m.cardId,
                                                binderId = null,
                                                language = "FR",
                                                finish = "normal",
                                                condition = "NM",
                                                gradedCompany = null,
                                                gradedScore = null,
                                                gradedCert = null,
                                                quantity = 1u,
                                                purchasePriceCents = null,
                                                purchaseCurrency = "EUR",
                                                notes = "Scan page 3×3"
                                            )
                                        )
                                    }
                                    onCollectionUpdated()
                                    statusMessage = "✓ ${pageMatches.size} carte(s) ajoutée(s) !"
                                    pageMatches = emptyList()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObsidianPalette.ChampagneGold,
                                    contentColor = ObsidianPalette.Background
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Tout ajouter", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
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
                                text = "Note centrage ${String.format("%.1f", c.centeringSubgrade)}/10",
                                style = MaterialTheme.typography.titleMedium,
                                color = ObsidianPalette.TextPrimary
                            )
                            StatusPill(
                                text = if (c.psa10Eligible) "PSA 10 Éligible" else "Plutôt PSA 9",
                                textColor = if (c.psa10Eligible) ObsidianPalette.EmeraldBright else ObsidianPalette.ChampagneGold,
                                backgroundColor = if (c.psa10Eligible) ObsidianPalette.EmeraldTint else ObsidianPalette.ChampagneTint
                            )
                        }
                        gradingRoi?.let { roi ->
                            Text(
                                text = roi.verdict,
                                color = if (roi.recommended) ObsidianPalette.EmeraldBright else ObsidianPalette.ChampagneGold,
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
                                            "Cote : ${String.format("%.2f €", it / 100.0)}",
                                            color = ObsidianPalette.EmeraldBright,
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
                                        Text("Fiche", color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            engine.addSealedToCollection(
                                                FfiAddSealedRequest(
                                                    catalogId = p.id,
                                                    language = p.language,
                                                    quantity = 1u,
                                                    purchasePriceCents = p.marketPriceEurCents,
                                                    purchaseCurrency = "EUR",
                                                    notes = "Scanné par EAN"
                                                )
                                            )
                                            onCollectionUpdated()
                                            statusMessage = "${p.nameFr} ajouté"
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ObsidianPalette.Emerald,
                                            contentColor = Color(0xFF042F1E)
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
                                        color = ObsidianPalette.ChampagneGold
                                    )
                                    Text(
                                        text = "Certificat détecté automatiquement",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianPalette.TextMuted
                                    )
                                }
                                Button(
                                    onClick = {
                                        slabQuery = ""
                                        slabResults = engine.searchCards("", 6u)
                                        showSlabSaveDialog = true
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ObsidianPalette.ChampagneGold,
                                        contentColor = ObsidianPalette.Background
                                    ),
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("Enregistrer", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                            }
                        }
                    } else {
                        Text(
                            text = when (mode) {
                                ScannerMode.CARD -> "Prêt · 57 700+ cartes FR/EN/JP · Touche pour focus, flash en haut à droite"
                                ScannerMode.PAGE_3X3 -> "Aligne une page de 9 pochettes : ajout en 1 photo (100 % gratuit)"
                                ScannerMode.PREGRADE -> "Aligne les 4 bordures dans le cadre pour calculer le centrage PSA/BGS"
                                ScannerMode.BARCODE_SLAB -> "Détection automatique EAN-13, QR PSA/PCA/CGC et QR Échange"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextSecondary
                        )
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
            title = { Text("Enregistrer Slab ${slab.company} #${slab.certNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(10.0f, 9.5f, 9.0f, 8.5f, 8.0f).forEach { g ->
                            val active = slabGrade == g
                            Surface(
                                onClick = { slabGrade = g },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) ObsidianPalette.ChampagneTint else ObsidianPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.Border)
                            ) {
                                Text(
                                    text = "$g",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    fontSize = 11.sp,
                                    color = if (active) ObsidianPalette.ChampagneGold else ObsidianPalette.TextSecondary
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = slabQuery,
                        onValueChange = {
                            slabQuery = it
                            slabResults = engine.searchCards(it, 6u)
                        },
                        label = { Text("Choisis la carte du slab") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    slabResults.take(4).forEach { card ->
                        Surface(
                            onClick = {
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
                                        notes = "Slab scanné #${slab.certNumber}"
                                    )
                                )
                                showSlabSaveDialog = false
                                onCollectionUpdated()
                                statusMessage = "✓ ${card.nameFr} (${slab.company} $slabGrade) ajouté !"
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
                                Text("${slab.company} $slabGrade", color = ObsidianPalette.ChampagneGold, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSlabSaveDialog = false }) {
                    Text("Fermer", color = ObsidianPalette.TextMuted)
                }
            }
        )
    }

    if (showWrongCardSearch) {
        AlertDialog(
            onDismissRequest = { showWrongCardSearch = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            title = { Text("Correction rapide") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = correctionQuery,
                        onValueChange = {
                            correctionQuery = it
                            correctionResults = engine.searchCards(it, 10u)
                        },
                        label = { Text("Nom ou n° (ex. 199/165)") },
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
                                    Text(String.format("%.2f €", it / 100.0), color = ObsidianPalette.EmeraldBright, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWrongCardSearch = false }) {
                    Text("Fermer", color = ObsidianPalette.TextMuted)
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
                runCatching {
                    engine.addCardToCollection(
                        FfiAddCardRequest(
                            catalogId = candidate.cardId,
                            binderId = null,
                            language = lang,
                            finish = "normal",
                            condition = cond,
                            gradedCompany = null,
                            gradedScore = null,
                            gradedCert = null,
                            quantity = qty,
                            purchasePriceCents = paidCents,
                            purchaseCurrency = "EUR",
                            notes = "Ajouté par scanner ($lang)"
                        )
                    )
                }
                pendingAddCandidate = null
                onCollectionUpdated()
                scanLocked = false
                val priceLabel = paidCents?.let { String.format("%.2f €", it / 100.0) } ?: "sans prix"
                statusMessage = "✓ ${candidate.nameFr} ($lang · $priceLabel) ajoutée au patrimoine"
            }
        )
    }
}

@Composable
private fun ObsidianCenteringOverlay(
    showCenteringGuides: Boolean,
    showBinderGrid: Boolean,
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
                color = ObsidianPalette.ChampagneGold.copy(alpha = 0.9f),
                topLeft = Offset(padX, padY),
                size = Size(gridW, gridH),
                cornerRadius = CornerRadius(14f, 14f),
                style = Stroke(width = 3.5f)
            )
            for (i in 1..2) {
                val x = padX + (gridW / 3f) * i
                drawLine(ObsidianPalette.ChampagneGold.copy(alpha = 0.65f), Offset(x, padY), Offset(x, padY + gridH), 2f)
                val y = padY + (gridH / 3f) * i
                drawLine(ObsidianPalette.ChampagneGold.copy(alpha = 0.65f), Offset(padX, y), Offset(padX + gridW, y), 2f)
            }
            return@Canvas
        }

        val cardAspect = 63f / 88f
        val frameWidth = size.width * 0.72f
        val frameHeight = (frameWidth / cardAspect).coerceAtMost(size.height * 0.68f)
        val adjustedWidth = frameHeight * cardAspect
        val left = (size.width - adjustedWidth) / 2f
        val top = (size.height - frameHeight) / 2f

        val borderColor = when {
            psaEligible == true -> ObsidianPalette.Emerald
            psaEligible == false -> ObsidianPalette.ChampagneGold
            else -> ObsidianPalette.Emerald.copy(alpha = 0.85f)
        }

        drawRoundRect(
            color = borderColor,
            topLeft = Offset(left, top),
            size = Size(adjustedWidth, frameHeight),
            cornerRadius = CornerRadius(20f, 20f),
            style = Stroke(width = 4.5f)
        )

        if (showCenteringGuides) {
            val insetX = adjustedWidth * 0.075f
            val insetY = frameHeight * 0.065f
            drawRoundRect(
                color = ObsidianPalette.ChampagneGold.copy(alpha = 0.85f),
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

private fun cropCardFrame(image: ImageProxy): Pair<Bitmap, ByteArray> {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: throw IllegalStateException("Impossible de décoder la frame caméra")
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)

    val cropped = cropCardRect(rotated)
    // Scale down giant 12MP camera captures to sharp ~720×1008 for fast ML Kit OCR + crisp Rust dHash
    val ocrBmp = if (cropped.width > 760) {
        val targetH = ((760f * cropped.height) / cropped.width).toInt().coerceAtLeast(64)
        Bitmap.createScaledBitmap(cropped, 760, targetH, true).also {
            if (it !== cropped) cropped.recycle()
        }
    } else {
        cropped
    }
    val dhashBmp = Bitmap.createScaledBitmap(ocrBmp, 220, 308, true)
    val out = ByteArrayOutputStream()
    dhashBmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
    dhashBmp.recycle()

    if (rotated !== rawBitmap && rotated !== ocrBmp) rotated.recycle()
    if (rawBitmap !== ocrBmp) rawBitmap.recycle()
    return Pair(ocrBmp, out.toByteArray())
}

private fun cropCardRect(rotated: Bitmap): Bitmap {
    val cardAspect = 63f / 88f
    val maxW = rotated.width * 0.78f
    val maxH = rotated.height * 0.74f
    val frameH = (maxW / cardAspect).coerceAtMost(maxH)
    val frameW = frameH * cardAspect
    val cropW = frameW.toInt().coerceIn(64, rotated.width)
    val cropH = frameH.toInt().coerceIn(64, rotated.height)
    val startX = ((rotated.width - cropW) / 2).coerceAtLeast(0)
    val startY = ((rotated.height - cropH) / 2).coerceAtLeast(0)
    return Bitmap.createBitmap(rotated, startX, startY, cropW, cropH)
}

private fun detectLanguageFromOcr(raw: String): String {
    if (raw.any { ch ->
            ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u4E00'..'\u9FFF'
        }
    ) {
        return "JP"
    }
    val upper = raw.uppercase()
    val hasFr = upper.contains("PV") || upper.contains("FAIBLESSE") ||
        upper.contains("RETRAITE") || upper.contains("DRESSEUR") || upper.contains("BASE")
    val hasEn = upper.contains("HP") || upper.contains("STAGE ") ||
        upper.contains("BASIC") || upper.contains("WEAKNESS") ||
        upper.contains("RESISTANCE") || upper.contains("RETREAT") ||
        upper.contains("TRAINER") || upper.contains("SUPPORTER")
    return if (hasEn && !hasFr) "EN" else "FR"
}

private fun cropImageProxyForCard(imageProxy: ImageProxy): Pair<Bitmap, ByteArray> {
    val bmp = imageProxy.toBitmap()
    val rot = imageProxy.imageInfo.rotationDegrees
    val rotated = if (rot != 0) {
        val matrix = Matrix().apply { postRotate(rot.toFloat()) }
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    } else {
        bmp
    }
    val cropped = cropCardRect(rotated)
    val dhashBmp = Bitmap.createScaledBitmap(cropped, 220, 308, true)
    val out = ByteArrayOutputStream()
    dhashBmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
    dhashBmp.recycle()
    if (rotated !== bmp && rotated !== cropped) rotated.recycle()
    if (bmp !== cropped) bmp.recycle()
    return Pair(cropped, out.toByteArray())
}


