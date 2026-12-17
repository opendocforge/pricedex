package fr.pricedex.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Résumé lisible en temps réel des ancres détectées par l'OCR multi-zones
 * (affiché sous forme de puces dans l'UI du scanner).
 */
data class OcrLiveSignals(
    val detectedName: String? = null,
    val detectedNumber: String? = null,
    val detectedSetCode: String? = null,
    val detectedYear: String? = null,
    val detectedLang: String = "FR"
)

data class MultiZoneOcrResult(
    val headerText: String,
    val footerText: String,
    val bodyText: String,
    val taggedOcr: String,
    val signals: OcrLiveSignals
)

/**
 * Accumulateur multi-frames (fenêtre glissante ~3,5 s) :
 * fusionne les indices lus sur plusieurs images consécutives (ex. Nom sur frame 1,
 * Numéro `199/165` sur frame 2, Année/Série sur frame 3) et exige un consensus
 * avant verrouillage automatique.
 */
class ScanConsensusAccumulator {
    private val headerHistory = ArrayDeque<String>()
    private val footerHistory = ArrayDeque<String>()
    private val bodyHistory = ArrayDeque<String>()
    private var lastUpdateMs: Long = 0L
    private var lastTopCardId: String? = null
    private var consecutiveHits: Int = 0

    @Synchronized
    fun reset() {
        headerHistory.clear()
        footerHistory.clear()
        bodyHistory.clear()
        lastUpdateMs = 0L
        lastTopCardId = null
        consecutiveHits = 0
    }

    @Synchronized
    fun mergeFrame(result: MultiZoneOcrResult, nowMs: Long = System.currentTimeMillis()): MultiZoneOcrResult {
        if (lastUpdateMs > 0L && nowMs - lastUpdateMs > 3800L) {
            reset()
        }
        lastUpdateMs = nowMs

        if (result.headerText.isNotBlank()) {
            pushBounded(headerHistory, result.headerText, 3)
        }
        if (result.footerText.isNotBlank()) {
            // Garde en priorité les footers contenant un numéro ou code série
            pushBounded(footerHistory, result.footerText, 4)
        }
        if (result.bodyText.isNotBlank()) {
            pushBounded(bodyHistory, result.bodyText, 2)
        }

        val mergedHeader = dedupLines(headerHistory)
        val mergedFooter = dedupLines(footerHistory)
        val mergedBody = dedupLines(bodyHistory)
        val tagged = formatTaggedOcr(mergedHeader, mergedFooter, mergedBody)
        val signals = extractLiveSignals(mergedHeader, mergedFooter, mergedBody)

        return MultiZoneOcrResult(
            headerText = mergedHeader,
            footerText = mergedFooter,
            bodyText = mergedBody,
            taggedOcr = tagged,
            signals = signals
        )
    }

    @Synchronized
    fun recordCandidateVote(topCardId: String?): Int {
        if (topCardId == null) {
            lastTopCardId = null
            consecutiveHits = 0
            return 0
        }
        if (topCardId == lastTopCardId) {
            consecutiveHits++
        } else {
            lastTopCardId = topCardId
            consecutiveHits = 1
        }
        return consecutiveHits
    }

    private fun pushBounded(queue: ArrayDeque<String>, value: String, maxSize: Int) {
        if (queue.lastOrNull() == value) return
        queue.addLast(value)
        while (queue.size > maxSize) queue.removeFirst()
    }

    private fun dedupLines(chunks: ArrayDeque<String>): String {
        val seen = LinkedHashSet<String>()
        for (chunk in chunks) {
            chunk.lines()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .forEach { seen.add(it) }
        }
        return seen.joinToString("\n")
    }
}

/**
 * Exécute la lecture OCR ciblée Multi-Zones sur un bitmap de carte déjà redressé (portrait) :
 *  1. Bande HAUT (`0..28%`) zoomée & contrastée → Nom + PV/HP
 *  2. Bande BAS (`70..100%`) zoomée (`~1040 px`) & contrastée → Numéro + Code série + ©Année + Illustrateur
 *  3. Passe inversée automatique sur Bande BAS si aucun numéro détecté (sauve les Full Art / SAR / VMAX fond noir !)
 *  4. Passe globale rapide si demandé (capture HD) ou si peu de texte trouvé.
 *
 * Doit être appelé depuis un thread background (`cameraExecutor`).
 */
fun runMultiZoneCardOcr(
    cardBitmap: Bitmap,
    recognizer: TextRecognizer,
    isHighPrecisionCapture: Boolean,
    japaneseRecognizer: TextRecognizer? = null,
    /** Vrai quand `cardBitmap` est la carte redressée bord à bord : bandes resserrées sur le nom et le numéro. */
    rectifiedCard: Boolean = false
): MultiZoneOcrResult {
    val w = cardBitmap.width
    val h = cardBitmap.height
    if (w < 48 || h < 64) {
        return MultiZoneOcrResult("", "", "", "", OcrLiveSignals())
    }

    // --- ZONE 1 : BANDE HAUT (Nom + PV/HP, y: 0%..28%, 0%..17% sur carte redressée) ---
    val headerH = (h * (if (rectifiedCard) 0.17f else 0.28f)).toInt().coerceIn(32, h)
    val rawHeader = Bitmap.createBitmap(cardBitmap, 0, 0, w, headerH)
    val prepHeader = prepareZoneBitmap(rawHeader, targetWidth = if (isHighPrecisionCapture) 960 else 760, contrast = 1.42f, invert = false)
    rawHeader.recycle()
    val latinHeaderText = runMlKitSync(recognizer, prepHeader)
    // Les noms japonais (kana/kanji) sont illisibles pour le modèle latin : seconde passe avec
    // le modèle japonais en capture HD, ou en direct quand l'en-tête ne contient aucun nom latin.
    val headerText = if (japaneseRecognizer != null && (isHighPrecisionCapture || !hasLatinName(latinHeaderText))) {
        val japaneseHeader = runMlKitSync(japaneseRecognizer, prepHeader)
        if (japaneseHeader.any(::isJapaneseChar)) {
            listOf(japaneseHeader, latinHeaderText).filter { it.isNotBlank() }.joinToString("\n")
        } else {
            latinHeaderText
        }
    } else {
        latinHeaderText
    }
    prepHeader.recycle()

    // --- ZONE 2A : BANDE BAS NORMALE (Numéro + Code Série + ©Année + Illus., y: 69%..100%, 83%..100% redressée) ---
    val footerY = (h * (if (rectifiedCard) 0.83f else 0.69f)).toInt().coerceIn(0, h - 32)
    val footerH = (h - footerY).coerceAtLeast(32)
    val rawFooter = Bitmap.createBitmap(cardBitmap, 0, footerY, w, footerH)

    val footerTargetW = if (isHighPrecisionCapture) 1280 else 1040
    val prepFooterNormal = prepareZoneBitmap(rawFooter, targetWidth = footerTargetW, contrast = 1.62f, invert = false)
    val footerNormalText = runMlKitSync(recognizer, prepFooterNormal)
    prepFooterNormal.recycle()

    // --- ZONE 2B : BANDE BAS INVERSÉE (sauve texte blanc/argent sur fond sombre : Full Art, SAR, VMAX, Gold) ---
    val hasNumberAlready = NUMBER_REGEX.containsMatchIn(footerNormalText) || PROMO_REGEX.containsMatchIn(footerNormalText)
    val footerInvertedText = if (!hasNumberAlready || isHighPrecisionCapture) {
        val prepFooterInv = prepareZoneBitmap(rawFooter, targetWidth = footerTargetW, contrast = 1.75f, invert = true)
        val txt = runMlKitSync(recognizer, prepFooterInv)
        prepFooterInv.recycle()
        txt
    } else {
        ""
    }
    rawFooter.recycle()

    val combinedFooter = listOf(footerNormalText, footerInvertedText)
        .filter { it.isNotBlank() }
        .joinToString("\n")

    // --- ZONE 3 : CORPS / CARTE ENTIÈRE (pour encadrés « Pokémon-EX / VMAX » et cartes non-standard) ---
    val bodyText = if (isHighPrecisionCapture || (headerText.length < 4 && combinedFooter.length < 5)) {
        val fullScaled = if (w > 840) {
            val th = ((840f * h) / w).toInt().coerceAtLeast(64)
            Bitmap.createScaledBitmap(cardBitmap, 840, th, true)
        } else {
            cardBitmap
        }
        val txt = runMlKitSync(recognizer, fullScaled)
        if (fullScaled !== cardBitmap) fullScaled.recycle()
        txt
    } else {
        ""
    }

    val tagged = formatTaggedOcr(headerText, combinedFooter, bodyText)
    val signals = extractLiveSignals(headerText, combinedFooter, bodyText)
    return MultiZoneOcrResult(
        headerText = headerText,
        footerText = combinedFooter,
        bodyText = bodyText,
        taggedOcr = tagged,
        signals = signals
    )
}

private fun isJapaneseChar(ch: Char): Boolean =
    ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u4E00'..'\u9FFF'

/** Vrai si l'en-tête contient un mot latin d'au moins 3 lettres (nom FR/EN plausible). */
private fun hasLatinName(header: String): Boolean =
    Regex("""[A-Za-zÀ-ÿ]{3,}""").containsMatchIn(header)

private fun runMlKitSync(recognizer: TextRecognizer, bmp: Bitmap): String {
    return runCatching {
        val text = Tasks.await(
            recognizer.process(InputImage.fromBitmap(bmp, 0)),
            2400L,
            TimeUnit.MILLISECONDS
        )
        text.text.trim()
    }.getOrDefault("")
}

/**
 * Agrandit une bande (Nom ou Numéro/Série) à haute résolution, convertit en luminance contrastée
 * (réduit les reflets arc-en-ciel holo) et inverse optionnellement les couleurs pour le texte clair sur fond noir.
 */
private fun prepareZoneBitmap(
    src: Bitmap,
    targetWidth: Int,
    contrast: Float,
    invert: Boolean
): Bitmap {
    val scale = (targetWidth.toFloat() / src.width.coerceAtLeast(1)).coerceIn(1.0f, 3.2f)
    val outW = (src.width * scale).toInt().coerceAtLeast(64)
    val outH = (src.height * scale).toInt().coerceAtLeast(32)
    val scaled = Bitmap.createScaledBitmap(src, outW, outH, true)

    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    val gray = ColorMatrix().apply { setSaturation(0.12f) }
    val c = if (invert) -contrast else contrast
    val t = if (invert) {
        255f * (1f + contrast) / 2f
    } else {
        (-0.5f * contrast + 0.5f) * 255f
    }
    val adjust = ColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f
        )
    )
    gray.postConcat(adjust)
    paint.colorFilter = ColorMatrixColorFilter(gray)
    canvas.drawBitmap(scaled, 0f, 0f, paint)
    if (scaled !== src) scaled.recycle()
    return out
}

fun formatTaggedOcr(header: String, footer: String, body: String): String = buildString {
    if (header.isNotBlank()) {
        append("[HEADER]\n")
        append(header.trim())
        append('\n')
    }
    if (footer.isNotBlank()) {
        append("[FOOTER]\n")
        append(footer.trim())
        append('\n')
    }
    if (body.isNotBlank()) {
        append("[BODY]\n")
        append(body.trim())
        append('\n')
    }
}.trim()

private val NUMBER_REGEX = Regex("""(?i)\b([A-Z]{0,4}\d{1,4})\s*[/|\\]\s*([A-Z]{0,4}\d{2,4})\b""")
private val PROMO_REGEX = Regex("""(?i)\b((?:XY|SWSH|SVP|MEP|SM|BW|DP|HGSS|OP\d{2}-|ST\d{2}-)\s*\d{1,4})\b""")
private val YEAR_REGEX = Regex("""\b(199[5-9]|20[0-2]\d)\b""")
private val KNOWN_SET_CODES = setOf(
    "SVI", "PAL", "OBF", "MEW", "PAR", "PAF", "TEF", "TWM", "SFA", "SCR", "SSP", "PRE", "JTG", "DRI", "BLK", "WHT", "SVP", "SVE",
    "MEG", "PFL", "ASC", "POR", "CHR", "PTB", "DLR", "MEP",
    "SSH", "RCL", "DAA", "CPA", "VIV", "SHF", "BST", "CRE", "EVS", "FST", "CEL", "BRS", "ASR", "PGO", "LOR", "SIT", "CRZ",
    "SUM", "GRI", "BUS", "SLG", "CIN", "UPR", "FLI", "CES", "DRM", "LOT", "TEU", "DET", "UNB", "UNM", "HIF", "CEC",
    "XY", "FLF", "FFI", "PHF", "PRC", "ROS", "AOR", "BKT", "BKP", "GEN", "FCO", "STS", "EVO",
    "SV1S", "SV1V", "SV1A", "SV2P", "SV2D", "SV2A", "SV3", "SV3A", "SV4K", "SV4M", "SV4A",
    "SV5K", "SV5M", "SV5A", "SV6", "SV6A", "SV7", "SV7A", "SV8", "SV8A", "SV9", "SV9A", "SV10", "SV11W", "SV11B",
    "S8B", "S12A", "M1L", "M1S", "M2", "M2A", "M3", "M4", "M5", "M6", "M6A", "SM12A"
)
private val HEADER_NOISE_LINES = setOf("BASE", "BASIC", "NIVEAU 1", "NIVEAU 2", "STAGE 1", "STAGE 2", "DRESSEUR", "TRAINER")

fun extractLiveSignals(header: String, footer: String, body: String): OcrLiveSignals {
    val all = "$header\n$footer\n$body"
    val detectedNum = NUMBER_REGEX.find(footer)?.let { m ->
        "${m.groupValues[1].uppercase()}/${m.groupValues[2].uppercase()}"
    } ?: PROMO_REGEX.find(footer)?.groupValues?.get(1)?.replace(" ", "")?.uppercase()
        ?: NUMBER_REGEX.find(all)?.let { m ->
            "${m.groupValues[1].uppercase()}/${m.groupValues[2].uppercase()}"
        } ?: PROMO_REGEX.find(all)?.groupValues?.get(1)?.replace(" ", "")?.uppercase()

    val footerTokens = footer.split(Regex("""[^A-Za-z0-9]+""")).map { it.uppercase() }
    val detectedSet = footerTokens.firstOrNull { it in KNOWN_SET_CODES }
    val detectedYear = YEAR_REGEX.find(footer)?.groupValues?.get(1) ?: YEAR_REGEX.find(all)?.groupValues?.get(1)

    val detectedName = header.lines()
        .map { it.trim() }
        .map { line ->
            // Retire les préfixes/suffixes de ligne d'en-tête ("BASE ", "PV 170", "HP 330")
            line.replace(Regex("""(?i)\b(BASE|BASIC|NIVEAU\s*\d|STAGE\s*\d|PV\s*\d+|HP\s*\d+|\d+\s*PV|\d+\s*HP)\b"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
        .firstOrNull { cleaned ->
            cleaned.length >= 3 &&
                cleaned.uppercase() !in HEADER_NOISE_LINES &&
                cleaned.any { it.isLetter() }
        }
        ?.take(22)

    val lang = detectCardLanguageV2(all, detectedSet)
    return OcrLiveSignals(
        detectedName = detectedName,
        detectedNumber = detectedNum,
        detectedSetCode = detectedSet,
        detectedYear = detectedYear,
        detectedLang = lang
    )
}

fun detectCardLanguageV2(raw: String, detectedSetCode: String?): String {
    if (raw.any(::isJapaneseChar)) {
        return "JP"
    }
    if (detectedSetCode != null && (detectedSetCode.startsWith("SV") && detectedSetCode.length >= 4 || detectedSetCode in setOf("S8B", "S12A", "M1L", "M1S", "M2A", "M6A", "SM12A"))) {
        return "JP"
    }
    val upper = raw.uppercase()
    val hasFr = Regex("""\b(FR|PV|FAIBLESSE|RETRAITE|DRESSEUR|NIVEAU)\b""").containsMatchIn(upper)
    val hasEn = Regex("""\b(EN|HP|WEAKNESS|RETREAT|TRAINER|STAGE|BASIC)\b""").containsMatchIn(upper)
    return if (hasEn && !hasFr) "EN" else "FR"
}

/**
 * Recadrage généreux (`88 % × 88 %` en ratio carte 63:88) pour ne JAMAIS couper le nom en haut
 * ni le numéro/code série en bas, quelle que soit la différence de ratio entre PreviewView et ImageAnalysis.
 */
fun cropCardRectGenerous(rotated: Bitmap): Bitmap {
    val cardAspect = 63f / 88f
    val maxW = rotated.width * 0.90f
    val maxH = rotated.height * 0.88f
    val frameH = (maxW / cardAspect).coerceAtMost(maxH)
    val frameW = frameH * cardAspect
    val cropW = frameW.toInt().coerceIn(64, rotated.width)
    val cropH = frameH.toInt().coerceIn(64, rotated.height)
    val startX = ((rotated.width - cropW) / 2).coerceAtLeast(0)
    val startY = ((rotated.height - cropH) / 2).coerceAtLeast(0)
    return Bitmap.createBitmap(rotated, startX, startY, cropW, cropH)
}

fun cropImageProxyForCardV2(imageProxy: ImageProxy): Pair<Bitmap, ByteArray> {
    val bmp = imageProxy.toBitmap()
    val rot = imageProxy.imageInfo.rotationDegrees
    val rotated = if (rot != 0) {
        val matrix = Matrix().apply { postRotate(rot.toFloat()) }
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    } else {
        bmp
    }
    val cropped = cropCardRectGenerous(rotated)
    val dhashBmp = Bitmap.createScaledBitmap(cropped, 220, 308, true)
    val out = ByteArrayOutputStream()
    dhashBmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
    dhashBmp.recycle()
    if (rotated !== bmp && rotated !== cropped) rotated.recycle()
    if (bmp !== cropped) bmp.recycle()
    return Pair(cropped, out.toByteArray())
}

fun cropHighResCaptureForCardV2(image: ImageProxy): Pair<Bitmap, ByteArray> {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: throw IllegalStateException("Could not decode the HD capture")
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)

    val cropped = cropCardRectGenerous(rotated)
    // Conserve jusqu'à 1200 px de large sur la capture HD pour des numéros microscopiques ultra-nets !
    val ocrBmp = if (cropped.width > 1200) {
        val targetH = ((1200f * cropped.height) / cropped.width).toInt().coerceAtLeast(64)
        Bitmap.createScaledBitmap(cropped, 1200, targetH, true).also {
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
