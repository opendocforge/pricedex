package fr.pepite.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiBinderPageMatch
import uniffi.pricedex_ffi.FfiCard
import uniffi.pricedex_ffi.FfiCenteringReport
import uniffi.pricedex_ffi.FfiGradingRoi
import uniffi.pricedex_ffi.FfiParsedSlab
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var rebindCameraCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    val isAnalyzingFrame = remember { AtomicBoolean(false) }
    var pageMatches by remember { mutableStateOf<List<FfiBinderPageMatch>>(emptyList()) }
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

    // Recherche de la carte d'un slab : lancée hors du thread principal, avec un court délai
    // pour ne pas interroger la base à chaque frappe.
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
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }
    val barcodeScanner = remember { BarcodeScanning.getClient() }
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
                                lastBarcode = null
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
                onOpenSealed = onOpenSealed,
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
                                    if (activeMode != ScannerMode.BARCODE_SLAB) {
                                        imageProxy.close()
                                        return@setAnalyzer
                                    }
                                    if (!isAnalyzingFrame.compareAndSet(false, true)) {
                                        imageProxy.close()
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
                                                            sealed != null -> context.getString(R.string.scan_sealed_found, sealed.name)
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
                            end = 60.dp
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

                // Lampe, en haut à droite
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                }

                // Bouton d'action flottant en bas du viseur
                if (mode != ScannerMode.BARCODE_SLAB) {
                    Button(
                        enabled = hasCameraPermission,
                        onClick = {
                            statusMessage = context.getString(
                                if (mode == ScannerMode.PAGE_3X3) R.string.scan_processing_page else R.string.scan_processing_pregrade
                            )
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
                                            val located = jpeg?.let { runCatching { engine.locateCardInPhoto(it, measureEdges = true) }.getOrNull() }
                                            val report = located?.let { runCatching { engine.analyzeCentering(it.cardJpeg) }.getOrNull() }
                                            if (located == null || report == null) {
                                                ContextCompat.getMainExecutor(context).execute {
                                                    statusMessage = context.getString(R.string.scan_borders_failed)
                                                }
                                                return
                                            }
                                            val identified = runCatching { engine.identifyCard(located.visualSignature, null, 3u) }.getOrDefault(emptyList())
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
                                                gradedCardLabel = best?.let { listOfNotNull(it.name, numberTag(it.number)).joinToString(" ") }
                                                statusMessage = "G/D ${report.horizontalLeftPct.toInt()}/${report.horizontalRightPct.toInt()} · H/B ${report.verticalTopPct.toInt()}/${report.verticalBottomPct.toInt()}"
                                            }
                                            return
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
                            containerColor = ObsidianPalette.Accent,
                            contentColor = ObsidianPalette.Background
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 14.dp)
                    ) {
                        Icon(
                            imageVector = if (mode == ScannerMode.PAGE_3X3) Icons.Rounded.GridOn else Icons.Rounded.CenterFocusStrong,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(if (mode == ScannerMode.PAGE_3X3) R.string.scan_btn_page else R.string.scan_btn_pregrade),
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
                        else -> ObsidianPalette.Border
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (mode == ScannerMode.PAGE_3X3 && pageMatches.isNotEmpty()) {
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
                                                    language = defaultAddLanguage(context, m.cardId),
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
                                text = pageMatches.joinToString(" · ") { "#${it.slotIndex + 1u} ${it.name}" },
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
                                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                                        p.marketPriceEurCents?.let {
                                            Text(
                                                context.getString(if (p.marketPriceIsEstimate) R.string.scan_sealed_estimated_value else R.string.scan_sealed_price, formatCents(it)),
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
                                                addToCollection(context.getString(R.string.scan_item_added, p.name)) {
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
                                addToCollection(context.getString(R.string.scan_slab_added, card.name, slab.company, slabGrade)) {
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
                                Text(nameWithNumber(card.name, card.number), color = ObsidianPalette.TextPrimary, fontSize = 12.sp)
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
}
