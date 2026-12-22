package org.audiofonyx.app

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
internal fun <T> motion(durationMs: Int): androidx.compose.animation.core.FiniteAnimationSpec<T> =
    if (LocalReducedMotion.current) androidx.compose.animation.core.snap() else tween(durationMs)

internal suspend fun androidx.compose.foundation.lazy.LazyListState.revealItem(index: Int, reduced: Boolean) {
    if (reduced) scrollToItem(index) else animateScrollToItem(index)
}

internal val Ink = Color(0xFF142139)
internal val Lagoon = Color(0xFF205454)
internal val Mint = Color(0xFF95F4D6)
internal val LocalCoverTint = compositionLocalOf { Color(0xFF40C8A9) }

// Only sample the small software bitmap already decoded by rememberArtwork.
private fun coverTint(image: ImageBitmap): Color? {
    val source = image.asAndroidBitmap()
    val small = Bitmap.createScaledBitmap(source, 12, 12, true)
    val pixels = IntArray(144)
    small.getPixels(pixels, 0, 12, 0, 0, 12, 12)
    var red = 0
    var green = 0
    var blue = 0
    var total = 0
    for (pixel in pixels) {
        if ((pixel ushr 24) < 128) continue
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        val weight = maxOf(r, g, b) - minOf(r, g, b)
        if (weight < 32) continue
        red += weight * r
        green += weight * g
        blue += weight * b
        total += weight
    }
    return if (total == 0) null else Color(red / total, green / total, blue / total)
}

@Composable
internal fun ListeningAtmosphere(picture: ImageBitmap?, content: @Composable () -> Unit) {
    val fallback = Color(0xFF40C8A9)
    var tint by remember { mutableStateOf(fallback) }
    LaunchedEffect(picture) {
        tint = picture?.let { withContext(Dispatchers.Default) { coverTint(it) } } ?: fallback
    }
    val animated by animateColorAsState(tint, motion(480), label = uiText(R.string.ui_cover_color))
    CompositionLocalProvider(LocalCoverTint provides animated, content = content)
}

@Composable
internal fun Modifier.libraryLight(): Modifier {
    val tint = LocalCoverTint.current
    val strength = if (androidx.compose.material3.MaterialTheme.colorScheme.surface.luminance() < .5f) .16f else .09f
    return drawWithCache {
        val glow = Brush.radialGradient(
            listOf(tint.copy(alpha = strength), Color.Transparent),
            center = Offset(size.width * .88f, 0f),
            radius = size.minDimension.coerceAtLeast(1f) * .95f,
        )
        onDrawBehind { drawRect(glow) }
    }
}

@Composable
internal fun Modifier.pageEntrance(destination: String, detail: String?): Modifier {
    if (LocalReducedMotion.current) return this
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(destination, detail) {
        reveal.snapTo(0f)
        reveal.animateTo(1f, tween(210))
    }
    return graphicsLayer {
        alpha = .35f + .65f * reveal.value
        translationY = (1f - reveal.value) * 10.dp.toPx()
    }
}
