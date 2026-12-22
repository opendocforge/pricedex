package fr.pepite.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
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

/** Texte lu sur la carte, par zone (format attendu par le moteur), et indices affichables. */
data class CardReading(val taggedOcr: String, val signals: OcrLiveSignals)

/**
 * Lit une carte déjà redressée bord à bord :
 *  1. bande du haut, agrandie et contrastée : nom et PV, en latin puis en japonais ;
 *  2. bande du bas : numéro, code de série, année, illustrateur ; lue aussi en négatif, pour le
 *     texte clair sur fond sombre (Full Art, SAR, VMAX, Gold) ;
 *  3. carte entière : encadrés « Pokémon-EX », « VMAX »… et cartes de format inhabituel.
 *
 * À appeler hors du thread principal.
 */
fun readCardText(card: Bitmap, recognizer: TextRecognizer, japaneseRecognizer: TextRecognizer): CardReading {
    val w = card.width
    val h = card.height
    if (w < 48 || h < 64) return CardReading("", OcrLiveSignals())
    val band = (h * 0.17f).toInt().coerceIn(32, h)

    val headerZone = Bitmap.createBitmap(card, 0, 0, w, band)
    val header = readZone(headerZone, targetWidth = 960, contrast = 1.42f, invert = false) { zone ->
        val latin = runMlKitSync(recognizer, zone)
        // Les noms japonais sont illisibles pour le modèle latin.
        val japanese = runMlKitSync(japaneseRecognizer, zone).takeIf { it.any(::isJapaneseChar) }.orEmpty()
        joinText(japanese, latin)
    }
    headerZone.recycle()

    val footerZone = Bitmap.createBitmap(card, 0, h - band, w, band)
    val footer = joinText(
        readZone(footerZone, targetWidth = 1280, contrast = 1.62f, invert = false) { runMlKitSync(recognizer, it) },
        readZone(footerZone, targetWidth = 1280, contrast = 1.75f, invert = true) { runMlKitSync(recognizer, it) }
    )
    footerZone.recycle()

    val whole = if (w > 840) Bitmap.createScaledBitmap(card, 840, (840f * h / w).toInt(), true) else card
    val body = runMlKitSync(recognizer, whole)
    if (whole !== card) whole.recycle()

    return CardReading(formatTaggedOcr(header, footer, body), extractLiveSignals(header, footer, body))
}

/** Lit tout le texte d'une image : étiquette d'un boîtier, emballage d'un produit scellé. */
fun readPlainText(image: Bitmap, recognizer: TextRecognizer): String = runMlKitSync(recognizer, image)

private fun readZone(zone: Bitmap, targetWidth: Int, contrast: Float, invert: Boolean, read: (Bitmap) -> String): String {
    val prepared = prepareZoneBitmap(zone, targetWidth, contrast, invert)
    return read(prepared).also { prepared.recycle() }
}

private fun joinText(vararg parts: String): String = parts.filter { it.isNotBlank() }.joinToString("\n")

private fun isJapaneseChar(ch: Char): Boolean =
    ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u4E00'..'\u9FFF'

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
