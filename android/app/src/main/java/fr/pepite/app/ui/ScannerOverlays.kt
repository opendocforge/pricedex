package fr.pepite.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Size as AndroidSize
import androidx.camera.core.ImageProxy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import fr.pepite.app.ui.theme.DarkPriceDexColors
import java.io.ByteArrayOutputStream

// Surcouche du scanner : cadre de centrage et grille de classeur.

@Composable
internal fun ObsidianCenteringOverlay(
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
