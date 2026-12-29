package com.fitapp.nativeapp

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.LruCache
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.*
import kotlin.math.ceil
import kotlin.math.roundToInt

// Only the static theme is sampled. Never capture the window, text, photos or a scrolling list.
internal val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

internal data class ShadowKey(
    val shape: Shape, val size: Size, val density: Float, val fontScale: Float,
    val direction: LayoutDirection, val floating: Boolean, val spread: Float
)

internal class GlassBackdrop {
    // Page transitions can recreate the same cards in the first frame. Retain only
    // static shape masks, never a page bitmap. A visible layer may outlive eviction.
    private val masks = object : LruCache<ShadowKey, ImageBitmap>(1024 * 1024) {
        override fun sizeOf(key: ShadowKey, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
    }

    fun mask(key: ShadowKey, create: () -> ImageBitmap): ImageBitmap {
        masks.get(key)?.let { return it }
        val image = create()
        if (image.asAndroidBitmap().allocationByteCount <= masks.maxSize()) masks.put(key, image)
        return image
    }

    var viewport by mutableStateOf(IntSize.Zero)
    private var key: Pair<IntSize, Float>? = null
    private lateinit var sky: ImageBitmap

    fun filtered(size: IntSize, density: Density): ImageBitmap {
        val requested = size to density.density
        if (key == requested) return sky
        // Sample a smooth gradient every 10 dp. Three 7-tap box passes approximate sigma 30 dp.
        val step = 10f * density.density
        val w = ceil(size.width / step).toInt().coerceAtLeast(1)
        val h = ceil(size.height / step).toInt().coerceAtLeast(1)
        val image = ImageBitmap(w, h)
        val extent = Size(w.toFloat(), h.toFloat())
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), extent, skyPainter(extent))
        val pixels = IntArray(w * h)
        image.readPixels(pixels)
        val scratch = IntArray(pixels.size)
        fun smooth(src: IntArray, dst: IntArray, width: Int, height: Int) {
            for (y in 0 until height) for (x in 0 until width) {
                var r = 0
                var g = 0
                var b = 0
                for (dx in -3..3) {
                    val c = src[y * width + (x + dx).coerceIn(0, width - 1)]
                    r += (c shr 16) and 255
                    g += (c shr 8) and 255
                    b += c and 255
                }
                dst[x * height + y] = android.graphics.Color.rgb((r + 3) / 7, (g + 3) / 7, (b + 3) / 7)
            }
        }
        repeat(3) {
            smooth(pixels, scratch, w, h)
            smooth(scratch, pixels, h, w)
        }
        image.asAndroidBitmap().setPixels(pixels, 0, w, 0, 0, w, h)
        sky = image
        key = requested
        return image
    }
}

private val skyFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.8f) })

internal fun Modifier.skyBehindGlass() = composed {
    val backdrop = LocalGlassBackdrop.current
    // Dialogs and sheets have their own opaque window, outside the theme canvas.
    if (backdrop == null || LocalView.current.parent is androidx.compose.ui.window.DialogWindowProvider) this
    else {
        var origin by remember { mutableStateOf(Offset.Zero) }
        onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
            val viewport = backdrop.viewport
            if (viewport.width > 0 && viewport.height > 0) {
                drawImage(backdrop.filtered(viewport, this), dstOffset = -origin.round(),
                    dstSize = viewport, colorFilter = skyFilter)
            }
        }
    }
}

// Cache a low-resolution alpha mask per shape/size. The notch also casts a shadow on API 26–28.
internal fun Modifier.glassShadow(shape: Shape, floating: Boolean) = composed {
    // An arbitrary caller-supplied shape may depend on mutable geometry.
    val cache = if (shape === FitRound || shape === FormRound || shape === CircleShape || shape === TabShape)
        LocalGlassBackdrop.current else null
    then(remember(shape, floating, cache) { Modifier.shadowMask(shape, floating, cache = cache) })
}

internal fun Modifier.actionShadow(shape: Shape = CircleShape) =
    shadowMask(shape, true, warm = true)

private fun Modifier.shadowMask(
    shape: Shape, floating: Boolean, warm: Boolean = false, cache: GlassBackdrop? = null
) = drawWithCache {
    val scale = density.coerceAtLeast(1f)
    val pad = 40
    val spread = when {
        warm -> 4f
        shape === TabShape -> 0f
        floating -> 8f
        else -> 16f
    }.coerceAtMost(size.minDimension / (4 * scale))
    val w = size.width / scale
    // The API guide can span many screens. Only stretch the straight sides, never the corners.
    val h = if (shape == FitRound) minOf(size.height / scale, 240f) else size.height / scale
    val maskSize = Size(size.width, h * scale)
    fun createMask(): ImageBitmap {
        val mask = Bitmap.createBitmap(ceil(w).toInt() + 2 * pad, ceil(h).toInt() + 2 * pad, Bitmap.Config.ALPHA_8)
        val path = Path().apply { addOutline(shape.createOutline(maskSize, layoutDirection, this@drawWithCache)) }
        val canvas = android.graphics.Canvas(mask)
        canvas.translate(pad.toFloat(), pad.toFloat())
        canvas.scale(1 / scale, 1 / scale)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val radius = if (warm) 9f else if (floating) 12f else 16f
        paint.maskFilter = BlurMaskFilter(radius * scale / .57735f, BlurMaskFilter.Blur.NORMAL)
        canvas.save()
        canvas.translate(0f, (if (warm) 8f else 12f) * scale)
        if (w > 0 && h > 0) canvas.scale(1 - 2 * spread / w, 1 - 2 * spread / h, maskSize.width / 2, maskSize.height / 2)
        canvas.drawPath(path.asAndroidPath(), paint)
        canvas.restore()
        paint.maskFilter = null
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        canvas.drawPath(path.asAndroidPath(), paint)
        return mask.asImageBitmap()
    }
    val image = if (cache == null || warm) createMask()
    else cache.mask(ShadowKey(shape, maskSize, density, fontScale, layoutDirection, floating, spread), ::createMask)
    val tint = ColorFilter.tint(if (warm) Deep.copy(alpha = .32f) else FrostShadow.copy(alpha = .22f))
    val edge = (pad * scale).roundToInt()
    val extent = IntSize((image.width * scale).roundToInt(), (image.height * scale).roundToInt())
    val extra = (size.height - maskSize.height).roundToInt()
    onDrawBehind {
        if (extra <= 0) {
            drawImage(image, dstOffset = IntOffset(-edge, -edge), dstSize = extent, colorFilter = tint)
        } else {
            val mid = image.height / 2
            val split = (mid * scale).roundToInt()
            fun strip(from: Int, rows: Int, top: Int, height: Int) {
                drawImage(image, srcOffset = IntOffset(0, from), srcSize = IntSize(image.width, rows),
                    dstOffset = IntOffset(-edge, top - edge), dstSize = IntSize(extent.width, height),
                    colorFilter = tint)
            }
            strip(0, mid, 0, split)
            strip(mid, 1, split, extra)
            strip(mid, image.height - mid, split + extra, extent.height - split)
        }
    }
}
