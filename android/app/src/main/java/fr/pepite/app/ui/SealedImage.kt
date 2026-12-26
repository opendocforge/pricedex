package fr.pepite.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.transform.Transformation
import fr.pepite.app.ui.theme.ObsidianPalette
import uniffi.pricedex_ffi.cutOutProduct

// Les produits scellés : montrés entiers et sans leur fond blanc, jamais recadrés comme une carte.

private const val SMALL_PHOTO = "_in_400x400.jpg"
private const val LARGE_PHOTO = "_in_1000x1000.jpg"

/** Adresses à essayer pour la photo d'un produit : la grande quand elle doit remplir l'écran, puis la petite. */
internal fun productPhotoCandidates(imageUrl: String?, thumbnail: Boolean): List<String> {
    val url = imageUrl?.trim().orEmpty()
    return when {
        url.isEmpty() -> emptyList()
        !thumbnail && url.endsWith(SMALL_PHOTO) -> listOf(url.removeSuffix(SMALL_PHOTO) + LARGE_PHOTO, url)
        else -> listOf(url)
    }
}

/** Retire le fond blanc d'une photo de produit et la recadre au plus près (moteur `cutOutProduct`). */
internal object ProductCutout : Transformation {
    override val cacheKey = "product-cutout-1"

    override suspend fun transform(input: Bitmap, size: coil.size.Size): Bitmap {
        val pixels = IntArray(input.width * input.height)
        input.getPixels(pixels, 0, input.width, 0, 0, input.width, input.height)
        // Rouge, vert, bleu, opacité : l'ordre en mémoire du bitmap, lui, dépend de l'appareil.
        val rgba = ByteArray(pixels.size * 4)
        pixels.forEachIndexed { i, p ->
            rgba[i * 4] = (p shr 16).toByte()
            rgba[i * 4 + 1] = (p shr 8).toByte()
            rgba[i * 4 + 2] = p.toByte()
            rgba[i * 4 + 3] = (p ushr 24).toByte()
        }
        val cut = cutOutProduct(rgba, input.width.toUInt()) ?: return input
        val out = IntArray(cut.rgba.size / 4) { i ->
            fun channel(k: Int) = cut.rgba[i * 4 + k].toInt() and 0xFF
            (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
        }
        return Bitmap.createBitmap(out, cut.width.toInt(), cut.height.toInt(), Bitmap.Config.ARGB_8888)
    }
}

/** Plus grande dimension demandée pour un produit en grand : assez pour l'écran, vite détourée. */
private const val LARGE_PRODUCT_PX = 800

/**
 * Un produit debout, à sa taille naturelle dans [roomWidth] × [roomHeight], avec son ombre au pied.
 * [onHeight] donne la hauteur qu'il occupe, une fois la photo reçue.
 */
@Composable
internal fun StandingProduct(
    imageUrl: String?,
    name: String,
    roomWidth: Dp,
    roomHeight: Dp,
    modifier: Modifier = Modifier,
    onHeight: (Dp) -> Unit = {}
) {
    val context = LocalContext.current
    val candidates = remember(imageUrl) { productPhotoCandidates(imageUrl, thumbnail = false) }
    var tried by remember(imageUrl) { mutableIntStateOf(0) }
    // Largeur sur hauteur du produit, une fois chargé.
    var ratio by remember(imageUrl) { mutableStateOf<Float?>(null) }
    val shape = ratio ?: 1f
    val width = minOf(roomWidth, roomHeight * shape)
    val height = width / shape
    LaunchedEffect(ratio, height) { if (ratio != null) onHeight(height) }
    Box(modifier.size(width, height), contentAlignment = Alignment.BottomCenter) {
        val url = candidates.getOrNull(tried)
        if (url == null) {
            Icon(Icons.Outlined.Inventory2, contentDescription = name, tint = ObsidianPalette.TextSecondary, modifier = Modifier.size(minOf(width, 120.dp)))
            return@Box
        }
        ContactShadow(width, Modifier.graphicsLayer { alpha = if (ratio == null) 0f else 1f })
        val request = remember(url) { ImageRequest.Builder(context).data(url).size(LARGE_PRODUCT_PX).transformations(ProductCutout).crossfade(true).build() }
        AsyncImage(
            model = request,
            contentDescription = name,
            contentScale = ContentScale.Fit,
            onSuccess = { ratio = it.painter.intrinsicSize.let { size -> if (size.isSpecified && size.height > 0f) size.width / size.height else 1f } },
            onError = { tried += 1 },
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Ombre au pied d'un produit large de [width] : c'est elle qui le pose, sans cadre. */
@Composable
private fun ContactShadow(width: Dp, modifier: Modifier) {
    Box(
        modifier
            .offset(y = 11.dp)
            .requiredSize(width * 1.1f, 24.dp)
            .drawBehind {
                val centre = Offset(size.width / 2, size.height / 2)
                val shade = Brush.radialGradient(
                    0f to Color.Black.copy(alpha = 0.6f),
                    0.6f to Color.Black.copy(alpha = 0.32f),
                    1f to Color.Transparent,
                    center = centre,
                    radius = size.width / 2
                )
                scale(1f, size.height / size.width, centre) { drawCircle(shade, size.width / 2, centre) }
            }
    )
}

/** La planche de l'étagère, sur toute la largeur : le dessus éclairé, puis le chant dans l'ombre. */
@Composable
private fun Plank(color: Color, modifier: Modifier) {
    Box(
        modifier.fillMaxWidth().height(PLANK_HEIGHT).drawBehind {
            val top = size.height * 0.5f
            val edge = size.height * 0.28f
            drawRect(Brush.verticalGradient(listOf(color.copy(alpha = 0.55f), color), 0f, top), Offset.Zero, Size(size.width, top))
            drawRect(Color.Black.copy(alpha = 0.42f), Offset(0f, top), Size(size.width, edge))
            drawRect(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Transparent), top + edge, size.height),
                Offset(0f, top + edge),
                Size(size.width, size.height - top - edge)
            )
        }
    )
}

private val PLANK_HEIGHT = 34.dp
private val PLANK_BOTTOM = 6.dp
/** Le produit est posé un peu en arrière du chant. */
private val PRODUCT_BOTTOM = 26.dp

/** Accueil « Vitrine » : un produit scellé posé sur l'étagère, son prix géant derrière. */
@Composable
internal fun ShelfPage(item: OwnedItem, price: String, slide: () -> Float, onOpen: () -> Unit) {
    val density = LocalDensity.current
    val glow = (CardTones[item.imageUrl] ?: ObsidianPalette.tone).glow(ObsidianPalette.darkMode)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stage = maxHeight
        var tall by remember(item.imageUrl, stage) { mutableStateOf(stage * 0.6f) }
        var digits by remember(price) { mutableStateOf(0.dp) }
        // Le haut du produit recouvre toujours un peu le prix, comme une carte : le prix descend avec les produits bas.
        val drop = (stage - PRODUCT_BOTTOM - tall - digits * 0.7f).coerceIn(0.dp, stage * 0.3f)
        GiantPrice(
            text = price,
            color = glow,
            maxHeight = stage * 0.46f,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = drop)
                .onSizeChanged { digits = with(density) { it.height.toDp() } }
                .graphicsLayer { slidePrice(slide()) }
        )
        Plank(glow, Modifier.align(Alignment.BottomCenter).padding(bottom = PLANK_BOTTOM))
        StandingProduct(
            imageUrl = item.imageUrl,
            name = item.name,
            roomWidth = maxWidth * 0.84f,
            roomHeight = stage * 0.68f,
            onHeight = { tall = it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = PRODUCT_BOTTOM).clickable(onClick = onOpen)
        )
    }
}
