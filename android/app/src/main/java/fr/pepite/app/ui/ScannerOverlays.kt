package fr.pepite.app.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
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
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.DarkPriceDexColors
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
import uniffi.pricedex_ffi.FfiScanCandidate
import uniffi.pricedex_ffi.FfiSealedProduct
import uniffi.pricedex_ffi.PriceDexEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// Surcouches du scanner en direct : signaux de lecture et cadre de centrage.

@Composable
internal fun OcrSignalsRow(signals: OcrLiveSignals) {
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
internal fun ObsidianCenteringOverlay(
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

internal fun extractFullFrameJpeg(image: ImageProxy): ByteArray {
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
