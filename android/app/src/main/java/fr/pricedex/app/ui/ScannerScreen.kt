package fr.pricedex.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import uniffi.pricedex_ffi.FfiAddCardRequest
import uniffi.pricedex_ffi.FfiAddSealedRequest
import uniffi.pricedex_ffi.FfiCenteringReport
import uniffi.pricedex_ffi.FfiGradingRoi
import uniffi.pricedex_ffi.FfiParsedSlab
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

enum class ScannerMode(val label: String) {
    CARD("Carte IA/OCR"),
    PREGRADE("Centrage PSA"),
    BARCODE_SLAB("Scellé / QR")
}

@OptIn(ExperimentalGetImage::class)
@Composable
fun ScannerScreen(
    engine: PriceDexEngine,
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
    var candidates by remember { mutableStateOf<List<FfiScanCandidate>>(emptyList()) }
    var centering by remember { mutableStateOf<FfiCenteringReport?>(null) }
    var gradingRoi by remember { mutableStateOf<FfiGradingRoi?>(null) }
    var scannedSealed by remember { mutableStateOf<FfiSealedProduct?>(null) }
    var parsedSlab by remember { mutableStateOf<FfiParsedSlab?>(null) }
    var lastBarcode by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf("Aligne ta carte dans le cadre 63×88 mm") }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val barcodeScanner = remember { BarcodeScanning.getClient() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            barcodeScanner.close()
            textRecognizer.close()
            cameraExecutor.shutdown()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ScannerMode.entries.forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = {
                        mode = m
                        lastBarcode = null
                        statusMessage = when (m) {
                            ScannerMode.CARD -> "Aligne la carte (rectification 4 coins + OCR ML Kit)"
                            ScannerMode.PREGRADE -> "Centre bien la carte pour mesurer le ratio PSA/BGS"
                            ScannerMode.BARCODE_SLAB -> "Vise un code-barres EAN, un QR Slab ou un QR Échange"
                        }
                    },
                    label = { Text(m.label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Prévisualisation CameraX + ML Kit ImageAnalysis temps réel + Overlay 63:88
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black)
        ) {
            if (hasCameraPermission) {
                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx)
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()

                            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                if (currentMode != ScannerMode.BARCODE_SLAB) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                val mediaImage = imageProxy.image
                                if (mediaImage == null) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                val input = InputImage.fromMediaImage(
                                    mediaImage,
                                    imageProxy.imageInfo.rotationDegrees
                                )
                                barcodeScanner.process(input)
                                    .addOnSuccessListener { barcodes ->
                                        val raw = barcodes.firstOrNull()?.rawValue
                                        if (!raw.isNullOrBlank() && raw != lastBarcode) {
                                            lastBarcode = raw
                                            if (raw.startsWith("pricedex://trade/")) {
                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    statusMessage = "✓ Salon d'échange détecté !"
                                                    onTradeQrScanned(raw)
                                                }
                                            } else {
                                                val sealed = engine.scanSealedBarcode(raw)
                                                val slab = engine.parseSlabQr(raw)
                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    scannedSealed = sealed
                                                    parsedSlab = slab
                                                    statusMessage = when {
                                                        sealed != null -> "✓ Scellé détecté : ${sealed.nameFr}"
                                                        slab != null -> "✓ Slab ${slab.company} #${slab.certNumber}"
                                                        else -> "Code lu : $raw"
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            }

                            cameraProvider.unbindAll()
                            cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageCapture,
                                analysis
                            )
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
                    Text(
                        "Accès caméra requis pour scanner tes cartes, mesurer le centrage et lire les codes-barres",
                        color = Color.White
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("Autoriser la caméra")
                    }
                }
            }

            if (mode != ScannerMode.BARCODE_SLAB) {
                CardCenteringOverlay(
                    showCenteringGuides = mode == ScannerMode.PREGRADE,
                    psaEligible = centering?.psa10Eligible,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Barre d'action sur la caméra
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xBB000000))
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(statusMessage, color = Color.White, style = MaterialTheme.typography.bodySmall)
                if (mode != ScannerMode.BARCODE_SLAB) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        enabled = hasCameraPermission,
                        onClick = {
                            statusMessage = "Capture + OCR ML Kit + Vision Rust..."
                            imageCapture.takePicture(
                                cameraExecutor,
                                object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        val (croppedBitmap, croppedJpeg) = cropCardFrame(image)
                                        image.close()

                                        if (mode == ScannerMode.CARD) {
                                            val mlInput = InputImage.fromBitmap(croppedBitmap, 0)
                                            textRecognizer.process(mlInput)
                                                .addOnSuccessListener { visionText ->
                                                    val ocrHint = visionText.text.takeIf { it.isNotBlank() }
                                                    val res = engine.scanCardHybrid(croppedJpeg, ocrHint, 3u)
                                                    ContextCompat.getMainExecutor(context).execute {
                                                        candidates = res
                                                        statusMessage = res.firstOrNull()?.let {
                                                            val tag = if (it.matchedByOcr) "OCR+Vision" else "Vision"
                                                            "[$tag] ${it.nameFr} (${(it.confidence * 100).toInt()}%)"
                                                        } ?: "Aucune correspondance"
                                                    }
                                                }
                                                .addOnFailureListener {
                                                    val res = engine.scanCardHybrid(croppedJpeg, null, 3u)
                                                    ContextCompat.getMainExecutor(context).execute {
                                                        candidates = res
                                                        statusMessage = res.firstOrNull()?.let {
                                                            "[Vision] ${it.nameFr} (${(it.confidence * 100).toInt()}%)"
                                                        } ?: "Aucune correspondance"
                                                    }
                                                }
                                        } else {
                                            val report = engine.analyzeCentering(croppedJpeg)
                                            val bestCardId = candidates.firstOrNull()?.cardId ?: "pkmn-sv3pt5-199"
                                            val roi = engine.estimateGradingRoi(
                                                catalogId = bestCardId,
                                                language = "FR",
                                                company = "PSA",
                                                probGrade10 = report.estimatedGrade10Prob
                                            )
                                            ContextCompat.getMainExecutor(context).execute {
                                                centering = report
                                                gradingRoi = roi
                                                statusMessage = report.summary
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
                        }
                    ) {
                        Text(if (mode == ScannerMode.CARD) "Scanner la carte" else "Mesurer le centrage + ROI")
                    }
                }
            }
        }

        // Panneau résultats sous la caméra
        Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (mode == ScannerMode.CARD && candidates.isNotEmpty()) {
                    val top = candidates.first()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${top.nameFr} (${top.number})", fontWeight = FontWeight.Bold)
                            Text(
                                "${if (top.matchedByOcr) "OCR + Vision" else "Vision"} · Confiance ${(top.confidence * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(onClick = {
                            engine.addCardToCollection(
                                FfiAddCardRequest(
                                    catalogId = top.cardId,
                                    binderId = "binder-default-151-fr",
                                    language = "FR",
                                    finish = "alt_art",
                                    condition = "NM",
                                    gradedCompany = null,
                                    gradedScore = null,
                                    gradedCert = null,
                                    quantity = 1u,
                                    purchasePriceCents = null,
                                    purchaseCurrency = "EUR",
                                    notes = "Ajouté par scanner"
                                )
                            )
                            onCollectionUpdated()
                            statusMessage = "✓ ${top.nameFr} ajoutée à ta collection !"
                        }) {
                            Text("Ajouter")
                        }
                    }
                } else if (mode == ScannerMode.PREGRADE && centering != null) {
                    val c = centering!!
                    Text(
                        "G/D ${c.horizontalLeftPct.toInt()}/${c.horizontalRightPct.toInt()} · H/B ${c.verticalTopPct.toInt()}/${c.verticalBottomPct.toInt()} · Note ${c.centeringSubgrade}/10",
                        fontWeight = FontWeight.Bold
                    )
                    gradingRoi?.let { roi ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = roi.verdict,
                            color = if (roi.recommended) Color(0xFF4CAF50) else Color(0xFFFFB74D),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else if (mode == ScannerMode.BARCODE_SLAB) {
                    scannedSealed?.let { p ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(p.nameFr, fontWeight = FontWeight.Bold)
                                p.marketPriceEurCents?.let {
                                    Text("Cote : ${String.format("%.2f €", it / 100.0)}")
                                }
                            }
                            Button(onClick = {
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
                                statusMessage = "✓ ${p.nameFr} ajouté !"
                            }) {
                                Text("+1")
                            }
                        }
                    }
                    parsedSlab?.let { s ->
                        Text("Slab ${s.company} · Certificat #${s.certNumber}", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun CardCenteringOverlay(
    showCenteringGuides: Boolean,
    psaEligible: Boolean?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val cardAspect = 63f / 88f
        val frameWidth = size.width * 0.74f
        val frameHeight = (frameWidth / cardAspect).coerceAtMost(size.height * 0.72f)
        val adjustedWidth = frameHeight * cardAspect
        val left = (size.width - adjustedWidth) / 2f
        val top = (size.height - frameHeight) / 2f - 24f

        val borderColor = when {
            psaEligible == true -> Color(0xFF00E676)
            psaEligible == false -> Color(0xFFFF9100)
            else -> Color.White
        }

        drawRoundRect(
            color = borderColor,
            topLeft = Offset(left, top),
            size = Size(adjustedWidth, frameHeight),
            cornerRadius = CornerRadius(24f, 24f),
            style = Stroke(width = 5f)
        )

        if (showCenteringGuides) {
            val insetX = adjustedWidth * 0.075f
            val insetY = frameHeight * 0.065f
            drawRoundRect(
                color = Color(0xCC00E5FF),
                topLeft = Offset(left + insetX, top + insetY),
                size = Size(adjustedWidth - insetX * 2, frameHeight - insetY * 2),
                cornerRadius = CornerRadius(12f, 12f),
                style = Stroke(
                    width = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                )
            )
            drawLine(
                color = Color(0x88FFFFFF),
                start = Offset(left + adjustedWidth / 2f, top),
                end = Offset(left + adjustedWidth / 2f, top + frameHeight),
                strokeWidth = 2f
            )
            drawLine(
                color = Color(0x88FFFFFF),
                start = Offset(left, top + frameHeight / 2f),
                end = Offset(left + adjustedWidth, top + frameHeight / 2f),
                strokeWidth = 2f
            )
        }
    }
}

private fun cropCardFrame(image: ImageProxy): Pair<Bitmap, ByteArray> {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)

    val cropW = (rotated.width * 0.74f).toInt().coerceAtLeast(64)
    val cropH = ((cropW * 88f) / 63f).toInt().coerceAtMost(rotated.height)
    val startX = ((rotated.width - cropW) / 2).coerceAtLeast(0)
    val startY = ((rotated.height - cropH) / 2).coerceAtLeast(0)
    val cropped = Bitmap.createBitmap(rotated, startX, startY, cropW, cropH)

    val out = ByteArrayOutputStream()
    cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)
    return Pair(cropped, out.toByteArray())
}
