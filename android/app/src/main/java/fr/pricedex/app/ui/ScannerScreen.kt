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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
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
import uniffi.pricedex_ffi.FfiCenteringReport
import uniffi.pricedex_ffi.FfiGradingRoi
import uniffi.pricedex_ffi.FfiParsedSlab
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

enum class ScannerMode(val label: String) {
    CARD("Carte OCR"),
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
                                statusMessage = when (m) {
                                    ScannerMode.CARD -> "Aligne la carte · Rectification 4 coins + OCR hors-ligne"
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

        // Zone Caméra dans un cadre élégant arrondi
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF050507))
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
                                                    statusMessage = "Salon d'échange importé"
                                                    onTradeQrScanned(raw)
                                                }
                                            } else {
                                                val sealed = engine.scanSealedBarcode(raw)
                                                val slab = engine.parseSlabQr(raw)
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
                    psaEligible = centering?.psa10Eligible,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Badge statut discret en haut
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCC09090B))
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(
                    text = statusMessage,
                    color = ObsidianPalette.TextPrimary,
                    style = MaterialTheme.typography.labelSmall
                )
            }

            // Bouton d'action flottant en bas du viseur
            if (mode != ScannerMode.BARCODE_SLAB) {
                Button(
                    enabled = hasCameraPermission,
                    onClick = {
                        statusMessage = "Analyse Rust + OCR en cours..."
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
                                                        "${it.nameFr} · ${(it.confidence * 100).toInt()} %"
                                                    } ?: "Aucune correspondance"
                                                }
                                            }
                                            .addOnFailureListener {
                                                val res = engine.scanCardHybrid(croppedJpeg, null, 3u)
                                                ContextCompat.getMainExecutor(context).execute {
                                                    candidates = res
                                                    statusMessage = res.firstOrNull()?.let {
                                                        "${it.nameFr} · ${(it.confidence * 100).toInt()} %"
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
                        containerColor = if (mode == ScannerMode.CARD) ObsidianPalette.Emerald else ObsidianPalette.ChampagneGold,
                        contentColor = Color(0xFF09090B)
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                ) {
                    Icon(
                        imageVector = if (mode == ScannerMode.CARD) Icons.Rounded.QrCodeScanner else Icons.Rounded.CenterFocusStrong,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (mode == ScannerMode.CARD) "Scanner la carte" else "Analyser centrage & ROI",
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
                    else -> ObsidianPalette.Border
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (mode == ScannerMode.CARD && candidates.isNotEmpty()) {
                        val top = candidates.first()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${top.nameFr} · ${top.number}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ObsidianPalette.TextPrimary
                                )
                                Spacer(Modifier.height(3.dp))
                                StatusPill(
                                    text = "${if (top.matchedByOcr) "OCR + Vision" else "Vision"} · ${(top.confidence * 100).toInt()} %",
                                    textColor = ObsidianPalette.EmeraldBright,
                                    backgroundColor = ObsidianPalette.EmeraldTint
                                )
                            }
                            Button(
                                onClick = {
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
                                    statusMessage = "${top.nameFr} ajoutée au patrimoine"
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ObsidianPalette.Emerald,
                                    contentColor = Color(0xFF042F1E)
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Ajouter", fontWeight = FontWeight.SemiBold)
                            }
                        }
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
                            Spacer(Modifier.height(6.dp))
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
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("+1") }
                            }
                        }
                        parsedSlab?.let { s ->
                            Text(
                                text = "Slab ${s.company} · Certificat #${s.certNumber}",
                                style = MaterialTheme.typography.titleMedium,
                                color = ObsidianPalette.ChampagneGold
                            )
                        }
                    } else {
                        Text(
                            text = when (mode) {
                                ScannerMode.CARD -> "Prêt à identifier · 1 313 cartes FR/EN/JP indexées hors-ligne"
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
}

@Composable
private fun ObsidianCenteringOverlay(
    showCenteringGuides: Boolean,
    psaEligible: Boolean?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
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

private fun cropCardFrame(image: ImageProxy): Pair<Bitmap, ByteArray> {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)

    val cropW = (rotated.width * 0.72f).toInt().coerceAtLeast(64)
    val cropH = ((cropW * 88f) / 63f).toInt().coerceAtMost(rotated.height)
    val startX = ((rotated.width - cropW) / 2).coerceAtLeast(0)
    val startY = ((rotated.height - cropH) / 2).coerceAtLeast(0)
    val cropped = Bitmap.createBitmap(rotated, startX, startY, cropW, cropH)

    val out = ByteArrayOutputStream()
    cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)
    return Pair(cropped, out.toByteArray())
}
