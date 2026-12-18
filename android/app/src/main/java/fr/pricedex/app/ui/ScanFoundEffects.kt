package fr.pricedex.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.pricedex.app.R
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** Cote à partir de laquelle une carte scannée est saluée d'un « Pépite ! » (20 €). */
internal const val PEPITE_THRESHOLD_CENTS = 2_000L

/** Or des étincelles et du badge : lisible sur fond clair comme sur fond sombre. */
internal val PepiteGold = Color(0xFFF5B82E)
private val PepiteGoldLight = Color(0xFFFFD970)
private val PepiteInk = Color(0xFF2B1D00)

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
 * Apparition de la carte trouvée : elle se retourne en grandissant (léger rebond), un reflet
 * holographique la traverse, et des étincelles dorées partent de ses bords.
 * Rejouée à chaque nouvelle carte (`revealKey`).
 */
@Composable
internal fun CardReveal(
    revealKey: Any,
    modifier: Modifier = Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val flip = remember(revealKey) { Animatable(-90f) }
    val scale = remember(revealKey) { Animatable(0.7f) }
    val shine = remember(revealKey) { Animatable(0f) }
    val burst = remember(revealKey) { Animatable(0f) }
    // Les retards passent par les animations (delayMillis) : tout suit l'échelle d'animation du système.
    LaunchedEffect(revealKey) {
        launch { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)) }
        launch { flip.animateTo(0f, tween(560, easing = FastOutSlowInEasing)) }
        launch { burst.animateTo(1f, tween(950, delayMillis = 240, easing = LinearOutSlowInEasing)) }
        shine.animateTo(1f, tween(900, delayMillis = 500, easing = FastOutSlowInEasing))
    }
    Box(
        modifier = modifier.drawBehind {
            // Étincelles : douze étoiles à quatre branches qui s'éloignent et s'éteignent.
            val p = burst.value
            if (p <= 0f || p >= 1f) return@drawBehind
            val c = Offset(size.width / 2f, size.height / 2f)
            val rx0 = size.width * 0.45f
            val ry0 = size.height * 0.45f
            val travel = 1f + 0.55f * p
            val fade = if (p < 0.2f) p / 0.2f else 1f - (p - 0.2f) / 0.8f
            for (i in 0 until 12) {
                val angle = Math.toRadians(i * 30.0 + if (i % 2 == 0) 8.0 else -6.0)
                val spread = if (i % 3 == 0) 1.12f else 1f
                val pos = Offset(
                    c.x + (cos(angle) * rx0 * travel * spread).toFloat(),
                    c.y + (sin(angle) * ry0 * travel * spread).toFloat()
                )
                val r = (if (i % 2 == 0) 7.dp else 4.5.dp).toPx() * (1f - 0.4f * p)
                drawPath(sparklePath(pos, r), color = (if (i % 2 == 0) PepiteGold else PepiteGoldLight).copy(alpha = fade.coerceIn(0f, 1f)))
            }
        },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationY = flip.value
                    scaleX = scale.value
                    scaleY = scale.value
                    cameraDistance = 14f * density
                },
            contentAlignment = Alignment.Center
        ) {
            content()
            // Reflet holographique : une bande claire en diagonale qui traverse la carte une fois.
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(cornerRadius))
                    .drawBehind {
                        val s = shine.value
                        if (s <= 0f || s >= 1f) return@drawBehind
                        val w = size.width
                        val x = -0.6f * w + s * 2.2f * w
                        drawRect(
                            brush = Brush.linearGradient(
                                0f to Color.Transparent,
                                0.42f to Color.White.copy(alpha = 0f),
                                0.5f to Color.White.copy(alpha = 0.5f),
                                0.58f to Color.White.copy(alpha = 0f),
                                1f to Color.Transparent,
                                start = Offset(x - 0.5f * w, 0f),
                                end = Offset(x + 0.5f * w, size.height)
                            )
                        )
                    }
            )
        }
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
internal fun animatedCents(target: Long?, key: Any): Long? {
    val anim = remember(key) { Animatable(0f) }
    LaunchedEffect(key, target) {
        if (target != null) anim.animateTo(target.toFloat(), tween(850, delayMillis = 150, easing = FastOutSlowInEasing))
    }
    return target?.let { anim.value.roundToLong() }
}

/** Badge « Pépite ! » collé en biais sur la carte, quand elle vaut au moins [PEPITE_THRESHOLD_CENTS]. */
@Composable
internal fun PepiteBadge(revealKey: Any, modifier: Modifier = Modifier) {
    val pop = remember(revealKey) { Animatable(0f) }
    LaunchedEffect(revealKey) {
        // Apparition avec dépassement (« easeOutBack ») après la carte.
        pop.animateTo(1f, tween(520, delayMillis = 750, easing = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)))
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
