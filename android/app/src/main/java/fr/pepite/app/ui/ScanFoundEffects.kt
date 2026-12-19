package fr.pepite.app.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fr.pepite.app.R
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

/** Cote à partir de laquelle une carte scannée est saluée d'un « Pépite ! » (20 €). */
internal const val PEPITE_THRESHOLD_CENTS = 2_000L

/** Or des étincelles et du badge : lisible sur fond clair comme sur fond sombre. */
internal val PepiteGold = Color(0xFFF5B82E)
private val PepiteGoldLight = Color(0xFFFFD970)
private val PepiteInk = Color(0xFF2B1D00)
private val ScanMint = Color(0xFF2EE6A6)

/** Couleurs d'une carte holographique : cyan, violet, rose, or. */
private val HoloColors = listOf(
    Color(0xFF3FE0FF), Color(0xFF8A7BFF), Color(0xFFFF5FCB), Color(0xFFFFD45C), Color(0xFF3FE0FF)
)

/** Les trois animations proposées quand le scanner trouve une carte ; le choix se fait dans Plus. */
internal enum class RevealStyle(val key: String, val labelRes: Int, val descriptionRes: Int) {
    HOLO("holo", R.string.reveal_holo, R.string.reveal_holo_desc),
    BURST("burst", R.string.reveal_burst, R.string.reveal_burst_desc),
    SCAN("scan", R.string.reveal_scan, R.string.reveal_scan_desc);

    companion object {
        fun fromKey(key: String?): RevealStyle = entries.firstOrNull { it.key == key } ?: HOLO
    }
}

private const val PREFS = "pricedex_prefs"
private const val REVEAL_STYLE_KEY = "scan_reveal_style"

internal fun loadRevealStyle(context: Context): RevealStyle =
    RevealStyle.fromKey(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(REVEAL_STYLE_KEY, null))

internal fun saveRevealStyle(context: Context, style: RevealStyle) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(REVEAL_STYLE_KEY, style.key).apply()
}

/** Courbe « easeOutExpo » : départ vif, arrivée très douce. */
private val EaseOutExpo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** Courbe « easeOutBack » : léger dépassement avant de se poser. */
private val EaseOutBack = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)

/** Flash blanc bref sur la photo figée, comme un déclencheur, au moment où la carte est trouvée. */
@Composable
internal fun ScanFoundFlash(modifier: Modifier = Modifier) {
    val alpha = remember { Animatable(0.7f) }
    LaunchedEffect(Unit) { alpha.animateTo(0f, tween(450, easing = LinearOutSlowInEasing)) }
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha.value }
            .background(Color.White)
    )
}

/**
 * Apparition de la carte trouvée, dans le style choisi. Rejouée à chaque nouvelle carte
 * (`revealKey`). Les retards passent par les animations (delayMillis) : tout suit l'échelle
 * d'animation du système.
 */
@Composable
internal fun CardReveal(
    revealKey: Any,
    style: RevealStyle,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit
) {
    when (style) {
        RevealStyle.HOLO -> HoloReveal(revealKey, modifier, cornerRadius, content)
        RevealStyle.BURST -> BurstReveal(revealKey, modifier, cornerRadius, content)
        RevealStyle.SCAN -> ScanReveal(revealKey, modifier, cornerRadius, content)
    }
}

/**
 * « Holo » : la carte monte en basculant en 3D puis se pose avec un léger balancement ; un
 * halo arc-en-ciel tourne autour d'elle et un reflet holographique la traverse.
 */
@Composable
private fun HoloReveal(revealKey: Any, modifier: Modifier, cornerRadius: Dp, content: @Composable BoxScope.() -> Unit) {
    val rise = remember(revealKey) { Animatable(1f) }
    val tilt = remember(revealKey) { Animatable(1f) }
    val spin = remember(revealKey) { Animatable(0f) }
    val glow = remember(revealKey) { Animatable(0f) }
    val sheen = remember(revealKey) { Animatable(0f) }
    LaunchedEffect(revealKey) {
        launch { rise.animateTo(0f, tween(700, easing = EaseOutExpo)) }
        launch { tilt.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 110f)) }
        launch { spin.animateTo(1f, tween(2600, easing = LinearOutSlowInEasing)) }
        launch {
            glow.animateTo(1f, tween(350))
            glow.animateTo(0.3f, tween(1300, delayMillis = 900, easing = FastOutSlowInEasing))
        }
        sheen.animateTo(1f, tween(1200, delayMillis = 380, easing = FastOutSlowInEasing))
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val r = rise.value
                    translationY = r * 90.dp.toPx()
                    rotationX = tilt.value * 26f
                    rotationY = -tilt.value * 20f
                    val s = 0.82f + 0.18f * (1f - r)
                    scaleX = s
                    scaleY = s
                    alpha = (1f - r * 1.4f).coerceIn(0f, 1f)
                    cameraDistance = 12f * density
                }
                .drawBehind { drawHoloHalo(spin.value * 540f, glow.value, cornerRadius.toPx()) },
            contentAlignment = Alignment.Center
        ) {
            content()
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(cornerRadius))
                    .drawBehind { drawHoloSheen(sheen.value) }
            )
        }
    }
}

/** Halo arc-en-ciel qui tourne autour de la carte : plusieurs contours de plus en plus pâles. */
private fun DrawScope.drawHoloHalo(angleDegrees: Float, intensity: Float, radius: Float) {
    if (intensity <= 0.01f) return
    val shader = android.graphics.SweepGradient(
        size.width / 2f,
        size.height / 2f,
        HoloColors.map { it.toArgb() }.toIntArray(),
        null
    ).apply {
        setLocalMatrix(android.graphics.Matrix().apply { setRotate(angleDegrees, size.width / 2f, size.height / 2f) })
    }
    val brush = ShaderBrush(shader)
    val step = 3.dp.toPx()
    for (i in 5 downTo 0) {
        val inflate = step * (i + 0.6f)
        drawRoundRect(
            brush = brush,
            topLeft = Offset(-inflate, -inflate),
            size = Size(size.width + inflate * 2, size.height + inflate * 2),
            cornerRadius = CornerRadius(radius + inflate),
            alpha = (intensity * (0.5f - i * 0.08f)).coerceIn(0f, 1f),
            style = Stroke(width = step * 1.3f)
        )
    }
}

/** Reflet holographique : une bande arc-en-ciel à cœur blanc, en diagonale, qui traverse une fois. */
private fun DrawScope.drawHoloSheen(progress: Float) {
    if (progress <= 0f || progress >= 1f) return
    val w = size.width
    val x = -0.7f * w + progress * 2.4f * w
    drawRect(
        brush = Brush.linearGradient(
            0.30f to Color.Transparent,
            0.38f to HoloColors[0].copy(alpha = 0.45f),
            0.45f to HoloColors[2].copy(alpha = 0.5f),
            0.50f to Color.White.copy(alpha = 0.7f),
            0.55f to HoloColors[3].copy(alpha = 0.5f),
            0.62f to HoloColors[1].copy(alpha = 0.45f),
            0.70f to Color.Transparent,
            start = Offset(x - 0.6f * w, 0f),
            end = Offset(x + 0.6f * w, size.height)
        ),
        blendMode = BlendMode.Screen
    )
}

private enum class ConfettoShape { RECT, DOT, STAR }

private class Confetto(
    val vx: Float,
    val vy: Float,
    val sizeDp: Float,
    val color: Color,
    val shape: ConfettoShape,
    val spin: Float,
    val delay: Float
)

/**
 * « Éclat » : la carte jaillit avec un rebond, une onde de choc dorée part de son centre et
 * une pluie de confettis retombe autour d'elle.
 */
@Composable
private fun BurstReveal(revealKey: Any, modifier: Modifier, cornerRadius: Dp, content: @Composable BoxScope.() -> Unit) {
    val pop = remember(revealKey) { Animatable(0f) }
    val wave = remember(revealKey) { Animatable(0f) }
    val glow = remember(revealKey) { Animatable(0f) }
    val fall = remember(revealKey) { Animatable(0f) }
    val confetti = remember(revealKey) {
        val rnd = Random(revealKey.hashCode())
        val palette = listOf(PepiteGold, PepiteGoldLight, Color.White, Color(0xFFFF6FA8), Color(0xFF3FE0FF), Color(0xFF8A7BFF))
        List(44) { i ->
            // Surtout vers le haut, en éventail ; quelques-uns sur les côtés.
            val angle = Math.toRadians(-90.0 + (rnd.nextDouble() - 0.5) * (if (i % 4 == 0) 250.0 else 150.0))
            val speed = 0.9f + rnd.nextFloat() * 1.1f
            Confetto(
                vx = (cos(angle) * speed).toFloat(),
                vy = (sin(angle) * speed).toFloat(),
                sizeDp = 4f + rnd.nextFloat() * 5f,
                color = palette[i % palette.size],
                shape = ConfettoShape.entries[i % 3],
                spin = (rnd.nextFloat() - 0.5f) * 1440f,
                delay = rnd.nextFloat() * 0.08f
            )
        }
    }
    LaunchedEffect(revealKey) {
        launch { pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 300f)) }
        launch { wave.animateTo(1f, tween(950, easing = LinearOutSlowInEasing)) }
        launch {
            glow.animateTo(1f, tween(220))
            glow.animateTo(0.25f, tween(1400, easing = FastOutSlowInEasing))
        }
        fall.animateTo(1f, tween(2000, easing = LinearEasing))
    }
    Box(
        modifier = modifier
            .drawBehind {
                val c = Offset(size.width / 2f, size.height / 2f)
                // Lueur dorée derrière la carte.
                if (glow.value > 0.01f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to PepiteGold.copy(alpha = 0.55f * glow.value),
                            1f to Color.Transparent,
                            center = c,
                            radius = size.width * 1.05f
                        ),
                        radius = size.width * 1.05f,
                        center = c
                    )
                }
                // Deux ondes de choc, la seconde un peu après la première.
                for (k in 0..1) {
                    val p = ((wave.value - k * 0.18f) / (1f - k * 0.18f)).coerceIn(0f, 1f)
                    if (p <= 0f || p >= 1f) continue
                    drawCircle(
                        color = (if (k == 0) PepiteGold else Color.White).copy(alpha = (1f - p) * 0.85f),
                        radius = size.width * (0.35f + 1.05f * p),
                        center = c,
                        style = Stroke(width = (4.dp.toPx() * (1f - p)).coerceAtLeast(0.5f))
                    )
                }
            }
            .drawWithContent {
                drawContent()
                drawConfetti(confetti, fall.value)
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = pop.value
                    val s = 0.25f + 0.75f * p
                    scaleX = s
                    scaleY = s
                    rotationZ = (1f - p) * -14f
                    alpha = p.coerceIn(0f, 1f)
                },
            contentAlignment = Alignment.Center
        ) {
            content()
            // Éclat blanc sur la carte au moment où elle sort.
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(cornerRadius))
                    .drawBehind {
                        val a = ((1f - wave.value * 3f) * 0.8f).coerceIn(0f, 1f)
                        if (a > 0f) drawRect(Color.White.copy(alpha = a))
                    }
            )
        }
    }
}

/** Confettis lancés du centre de la carte, ralentis par l'air et ramenés par la gravité. */
private fun DrawScope.drawConfetti(confetti: List<Confetto>, progress: Float) {
    if (progress <= 0f || progress >= 1f) return
    val unit = size.width
    val c = Offset(size.width / 2f, size.height * 0.45f)
    for (p in confetti) {
        val t = ((progress - p.delay) / (1f - p.delay)).coerceIn(0f, 1f) * 2f
        if (t <= 0f) continue
        val drag = (1f - kotlin.math.exp(-2.2f * t)) / 2.2f
        val x = c.x + p.vx * unit * 1.25f * drag
        val y = c.y + p.vy * unit * 1.25f * drag + 0.55f * unit * t * t * 0.5f
        val alpha = when {
            progress < 0.05f -> progress / 0.05f
            progress > 0.65f -> (1f - progress) / 0.35f
            else -> 1f
        }.coerceIn(0f, 1f)
        val s = p.sizeDp.dp.toPx()
        val color = p.color.copy(alpha = alpha)
        when (p.shape) {
            ConfettoShape.RECT -> rotate(p.spin * t, Offset(x, y)) {
                drawRect(color, topLeft = Offset(x - s / 2f, y - s / 4f), size = Size(s, s / 2f))
            }
            ConfettoShape.DOT -> drawCircle(color, radius = s / 2.6f, center = Offset(x, y))
            ConfettoShape.STAR -> rotate(p.spin * t * 0.5f, Offset(x, y)) {
                drawPath(sparklePath(Offset(x, y), s * 0.8f), color)
            }
        }
    }
}

/**
 * « Révélation » : un trait lumineux balaie la carte de haut en bas et la dévoile ; dessous,
 * une trame de scanner. Puis des coins de viseur se referment sur elle et une aura l'entoure.
 */
@Composable
private fun ScanReveal(revealKey: Any, modifier: Modifier, cornerRadius: Dp, content: @Composable BoxScope.() -> Unit) {
    val line = remember(revealKey) { Animatable(0f) }
    val aura = remember(revealKey) { Animatable(0f) }
    val corners = remember(revealKey) { Animatable(0f) }
    val cornersAlpha = remember(revealKey) { Animatable(0f) }
    LaunchedEffect(revealKey) {
        launch { line.animateTo(1f, tween(1000, delayMillis = 120, easing = FastOutSlowInEasing)) }
        launch { aura.animateTo(1f, tween(1300, delayMillis = 700, easing = FastOutSlowInEasing)) }
        launch { corners.animateTo(1f, tween(650, delayMillis = 950, easing = EaseOutBack)) }
        cornersAlpha.animateTo(1f, tween(200, delayMillis = 950))
        cornersAlpha.animateTo(0f, tween(700, delayMillis = 900))
    }
    Box(
        modifier = modifier
            .drawBehind {
                val a = aura.value
                if (a > 0.01f) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to ScanMint.copy(alpha = 0.4f * a),
                            0.6f to ScanMint.copy(alpha = 0.12f * a),
                            1f to Color.Transparent,
                            center = c,
                            radius = size.height * 0.8f
                        ),
                        radius = size.height * 0.8f,
                        center = c
                    )
                }
            }
            .drawWithContent {
                val p = line.value
                val y = size.height * p
                val r = cornerRadius.toPx()
                // Partie pas encore lue : trame de scanner.
                if (p < 1f) {
                    clipRect(top = y) {
                        drawRoundRect(Color(0xFF0E1A16), cornerRadius = CornerRadius(r))
                        val step = 12.dp.toPx()
                        var gx = step
                        while (gx < size.width) {
                            drawLine(ScanMint.copy(alpha = 0.18f), Offset(gx, 0f), Offset(gx, size.height), 1f)
                            gx += step
                        }
                        var gy = step
                        while (gy < size.height) {
                            drawLine(ScanMint.copy(alpha = 0.18f), Offset(0f, gy), Offset(size.width, gy), 1f)
                            gy += step
                        }
                    }
                }
                // Partie lue : la carte.
                clipRect(bottom = if (p >= 1f) size.height else y) { this@drawWithContent.drawContent() }
                // Le trait lumineux et sa traînée.
                if (p > 0f && p < 1f) {
                    val trail = 46.dp.toPx()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to ScanMint.copy(alpha = 0.45f),
                            startY = y - trail,
                            endY = y
                        ),
                        topLeft = Offset(0f, (y - trail).coerceAtLeast(0f)),
                        size = Size(size.width, (y - (y - trail).coerceAtLeast(0f)))
                    )
                    val over = 10.dp.toPx()
                    drawLine(ScanMint.copy(alpha = 0.5f), Offset(-over, y), Offset(size.width + over, y), 7.dp.toPx())
                    drawLine(Color.White, Offset(-over, y), Offset(size.width + over, y), 2.dp.toPx())
                }
                // Coins du viseur qui se referment sur la carte.
                val ca = cornersAlpha.value
                if (ca > 0f) {
                    val inset = (1f - corners.value) * 22.dp.toPx() + 5.dp.toPx()
                    drawViewfinderCorners(inset, 22.dp.toPx(), 3.dp.toPx(), ScanMint.copy(alpha = ca))
                }
            },
        contentAlignment = Alignment.Center,
        content = content
    )
}

private fun DrawScope.drawViewfinderCorners(inset: Float, arm: Float, stroke: Float, color: Color) {
    val l = -inset
    val t = -inset
    val r = size.width + inset
    val b = size.height + inset
    val corners = listOf(
        Triple(Offset(l, t), 1f, 1f),
        Triple(Offset(r, t), -1f, 1f),
        Triple(Offset(l, b), 1f, -1f),
        Triple(Offset(r, b), -1f, -1f)
    )
    for ((o, dx, dy) in corners) {
        drawLine(color, o, Offset(o.x + dx * arm, o.y), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(color, o, Offset(o.x, o.y + dy * arm), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

private fun sparklePath(c: Offset, r: Float): Path = Path().apply {
    val k = r * 0.28f
    moveTo(c.x, c.y - r)
    lineTo(c.x + k, c.y - k)
    lineTo(c.x + r, c.y)
    lineTo(c.x + k, c.y + k)
    lineTo(c.x, c.y + r)
    lineTo(c.x - k, c.y + k)
    lineTo(c.x - r, c.y)
    lineTo(c.x - k, c.y - k)
    close()
}

/** Prix qui défile de 0 jusqu'à la cote, rejoué à chaque nouvelle carte (`key`). */
@Composable
internal fun animatedCents(target: Long?, key: Any, delayMillis: Int = 150): Long? {
    val anim = remember(key) { Animatable(0f) }
    LaunchedEffect(key, target) {
        if (target != null) anim.animateTo(target.toFloat(), tween(900, delayMillis = delayMillis, easing = EaseOutExpo))
    }
    return target?.let { anim.value.roundToLong() }
}

/** Le prix démarre quand la carte est visible : plus tard pour la Révélation, qui la dévoile d'abord. */
internal fun RevealStyle.priceDelayMillis(): Int = when (this) {
    RevealStyle.HOLO -> 250
    RevealStyle.BURST -> 150
    RevealStyle.SCAN -> 900
}

/** Badge « Pépite ! » collé en biais sur la carte, quand elle vaut au moins [PEPITE_THRESHOLD_CENTS]. */
@Composable
internal fun PepiteBadge(revealKey: Any, modifier: Modifier = Modifier, delayMillis: Int = 750) {
    val pop = remember(revealKey) { Animatable(0f) }
    LaunchedEffect(revealKey) {
        pop.animateTo(1f, tween(520, delayMillis = delayMillis, easing = EaseOutBack))
    }
    Surface(
        modifier = modifier.graphicsLayer {
            val v = pop.value
            scaleX = v
            scaleY = v
            alpha = v.coerceIn(0f, 1f)
            rotationZ = -8f - (1f - v) * 20f
        },
        shape = RoundedCornerShape(50),
        color = PepiteGold,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = PepiteInk, modifier = Modifier.size(14.dp))
            Text(
                text = stringResource(R.string.scan_pepite_badge),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.ExtraBold,
                color = PepiteInk
            )
        }
    }
}

/** Le badge arrive après la carte : son délai suit la durée de chaque animation. */
internal fun RevealStyle.badgeDelayMillis(): Int = when (this) {
    RevealStyle.HOLO -> 850
    RevealStyle.BURST -> 550
    RevealStyle.SCAN -> 1300
}
