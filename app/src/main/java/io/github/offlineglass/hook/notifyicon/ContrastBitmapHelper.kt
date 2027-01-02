package io.github.offlineglass.hook.notifyicon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Monochrome icon detection and aspect-preserving status-bar icon rasterization.
 * Ported cleanly from MIUINativeNotifyIcon's ContrastBitmapTool without external wrappers.
 */
internal object ContrastBitmapHelper {
    private val cachedGrayscale = WeakHashMap<Bitmap, Pair<Int, Boolean>>()
    private var pixelBuffer = IntArray(64 * 64)
    private var compactBitmap: Bitmap? = null
    private var compactCanvas: Canvas? = null
    private val compactPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { isFilterBitmap = true }
    private val compactMatrix = Matrix()

    @Volatile private var systemContrastChecked = false
    @Volatile private var systemContrastGetInstance: Method? = null
    @Volatile private var systemContrastIsGrayscale: Method? = null

    @Volatile private var cachedStatusIconSizeIds: IntArray? = null

    fun isGrayscaleIcon(context: Context, drawable: Drawable, useSystemScheme: Boolean): Boolean =
        if (useSystemScheme) isGrayscaleBySystem(context, drawable) else isGrayscale(drawable)

    private fun isGrayscaleBySystem(context: Context, drawable: Drawable): Boolean {
        if (!systemContrastChecked) {
            systemContrastChecked = true
            runCatching {
                val cls = Class.forName("com.android.internal.util.ContrastColorUtil")
                systemContrastGetInstance = cls.getMethod("getInstance", Context::class.java)
                systemContrastIsGrayscale = cls.getMethod("isGrayscaleIcon", Drawable::class.java)
            }
        }
        val getInstance = systemContrastGetInstance ?: return isGrayscale(drawable)
        val check = systemContrastIsGrayscale ?: return isGrayscale(drawable)
        return runCatching {
            val util = getInstance.invoke(null, context) ?: return@runCatching false
            check.invoke(util, drawable) == true
        }.getOrDefault(false)
    }

    @Synchronized
    fun isGrayscale(drawable: Drawable): Boolean = runCatching {
        when (drawable) {
            is BitmapDrawable -> {
                val bmp = drawable.bitmap ?: return@runCatching false
                isGrayscaleBitmap(bmp)
            }
            is AnimationDrawable -> drawable.numberOfFrames > 0 && isGrayscale(drawable.getFrame(0))
            else -> {
                val width = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                val height = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                scanGrayscale(rasterize(drawable, width, height))
            }
        }
    }.getOrDefault(false)

    private fun isGrayscaleBitmap(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled) return false
        val gen = bitmap.generationId
        cachedGrayscale[bitmap]?.takeIf { it.first == gen }?.let { return it.second }
        val result = scanGrayscale(bitmap)
        cachedGrayscale[bitmap] = gen to result
        return result
    }

    private fun scanGrayscale(bitmap: Bitmap): Boolean {
        var width = bitmap.width
        var height = bitmap.height
        if (width <= 0 || height <= 0) return false
        var sampled = bitmap
        if (width > 64 || height > 64 || bitmap.config == Bitmap.Config.HARDWARE) {
            val targetW = width.coerceAtMost(64)
            val targetH = height.coerceAtMost(64)
            val bmp = compactBitmap ?: Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also {
                compactBitmap = it
                compactCanvas = Canvas(it)
            }
            compactMatrix.reset()
            compactMatrix.setScale(targetW.toFloat() / width, targetH.toFloat() / height)
            val canvas = compactCanvas ?: return false
            canvas.drawColor(0, PorterDuff.Mode.SRC)
            canvas.drawBitmap(bitmap, compactMatrix, compactPaint)
            sampled = bmp
            width = targetW
            height = targetH
        }
        val size = width * height
        if (pixelBuffer.size < size) pixelBuffer = IntArray(size)
        sampled.getPixels(pixelBuffer, 0, width, 0, 0, width, height)
        var hasTransparent = false
        var maxAlpha = 0
        var minChannel = 255
        var maxChannel = 0
        for (i in 0 until size) {
            val color = pixelBuffer[i]
            val alpha = color ushr 24
            if (alpha < 50) {
                hasTransparent = true
                continue
            }
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            val minimum = minOf(r, g, b)
            val maximum = maxOf(r, g, b)
            val tol = if (alpha == 255) 0 else (510 + alpha - 1) / alpha
            if (maximum - minimum >= 20 + tol) return false
            if (alpha > maxAlpha) {
                maxAlpha = alpha
                minChannel = minimum
                maxChannel = maximum
            } else if (alpha == maxAlpha) {
                minChannel = minOf(minChannel, minimum)
                maxChannel = maxOf(maxChannel, maximum)
            }
        }
        if (maxAlpha == 0 || !hasTransparent) return false
        val tol = if (maxAlpha == 255) 0 else (510 + maxAlpha - 1) / maxAlpha
        return maxChannel - minChannel < 20 + tol
    }

    fun rasterize(drawable: Drawable, width: Int, height: Int): Bitmap {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val srcW = drawable.intrinsicWidth.takeIf { it > 0 } ?: w
        val srcH = drawable.intrinsicHeight.takeIf { it > 0 } ?: h
        val left = drawable.bounds.left
        val top = drawable.bounds.top
        val right = drawable.bounds.right
        val bottom = drawable.bounds.bottom
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(w.toFloat() / srcW, h.toFloat() / srcH)
        try {
            drawable.setBounds(0, 0, srcW, srcH)
            drawable.draw(canvas)
        } finally {
            drawable.setBounds(left, top, right, bottom)
        }
        return bitmap
    }

    fun toStatusBarBitmap(context: Context, drawable: Drawable, hostContext: Context? = null): Bitmap {
        val res = (hostContext ?: context).resources
        val ids = cachedStatusIconSizeIds ?: intArrayOf(
            res.getIdentifier("status_bar_icon_drawing_size", "dimen", "com.android.systemui"),
            res.getIdentifier("status_bar_icon_size", "dimen", "com.android.systemui"),
            res.getIdentifier("status_bar_notification_icon_size", "dimen", "com.android.systemui"),
        ).filter { it != 0 }.toIntArray().also { cachedStatusIconSizeIds = it }
        val targetSize = ids.maxOfOrNull { runCatching { res.getDimensionPixelSize(it) }.getOrDefault(0) }
            ?.takeIf { it > 0 }
            ?: (24f * res.displayMetrics.density).toInt().coerceAtLeast(24)
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w <= 0 || h <= 0) return rasterize(drawable, targetSize, targetSize)
        val scale = minOf(1.0, targetSize.toDouble() / maxOf(w, h))
        return rasterize(drawable, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
    }
}
