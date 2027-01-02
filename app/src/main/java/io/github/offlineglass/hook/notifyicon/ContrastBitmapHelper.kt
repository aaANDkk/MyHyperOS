package io.github.offlineglass.hook.notifyicon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.Icon
import android.graphics.drawable.VectorDrawable
import android.util.LruCache
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Monochrome icon detection, resource-level grayscale caching, status-bar rasterization,
 * and monochrome message-bubble placeholder generation.
 */
internal object ContrastBitmapHelper {
    private val cachedGrayscale = WeakHashMap<Bitmap, Pair<Int, Boolean>>()
    private val resourceGrayscaleCache = LruCache<String, Boolean>(160)
    private var pixelBuffer = IntArray(64 * 64)
    private var compactBitmap: Bitmap? = null
    private var compactCanvas: Canvas? = null
    private val compactPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { isFilterBitmap = true }
    private val compactMatrix = Matrix()

    @Volatile private var systemContrastChecked = false
    @Volatile private var systemContrastGetInstance: Method? = null
    @Volatile private var systemContrastIsGrayscale: Method? = null

    @Volatile private var cachedStatusIconSizeIds: IntArray? = null
    @Volatile private var cachedPlaceholderSize = 0
    @Volatile private var cachedPlaceholderIcon: Icon? = null

    fun clearResourceCache() {
        resourceGrayscaleCache.evictAll()
    }

    /**
     * Fast-path check for resource-backed smallIcons: avoids loadDrawable + Bitmap rasterization +
     * pixel scanning on repeated notifications (e.g. download progress updates).
     * Returns null on cache miss.
     */
    fun getCachedResourceGrayscale(icon: Icon, useSystemScheme: Boolean): Boolean? {
        if (icon.type != Icon.TYPE_RESOURCE) return null
        val key = resourceCacheKey(icon, useSystemScheme) ?: return null
        return resourceGrayscaleCache.get(key)
    }

    fun putCachedResourceGrayscale(icon: Icon, useSystemScheme: Boolean, isGrayscale: Boolean) {
        if (icon.type != Icon.TYPE_RESOURCE) return
        val key = resourceCacheKey(icon, useSystemScheme) ?: return
        resourceGrayscaleCache.put(key, isGrayscale)
    }

    private fun resourceCacheKey(icon: Icon, useSystemScheme: Boolean): String? {
        val pkg = runCatching { icon.resPackage }.getOrNull().orEmpty()
        val resId = runCatching { icon.resId }.getOrDefault(0)
        if (pkg.isEmpty() || resId == 0) return null
        return "${if (useSystemScheme) 'S' else 'M'}:$pkg:$resId"
    }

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
        var target: Drawable = drawable
        while (target is DrawableWrapper) {
            target = target.drawable ?: break
        }
        when (target) {
            is BitmapDrawable -> {
                val bmp = target.bitmap ?: return@runCatching false
                isGrayscaleBitmap(bmp)
            }
            is AnimationDrawable -> target.numberOfFrames > 0 && isGrayscale(target.getFrame(0))
            is VectorDrawable -> {
                // Compliant Android notification VectorDrawables (even with colored/gradient fill like
                // FlClash's ic_service.xml) are alpha-mask silhouettes and should be force-tinted
                // black/white like AOSP ContrastColorUtil, as long as they have a transparent canvas
                // rather than a full-bleed opaque square.
                val width = target.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                val height = target.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                val bmp = rasterizeIntoCompact(target, width, height) ?: return@runCatching false
                hasTransparentSilhouette(bmp, width, height)
            }
            else -> {
                val width = target.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                val height = target.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(64) ?: 64
                val bmp = rasterizeIntoCompact(target, width, height) ?: return@runCatching false
                scanGrayscaleRect(bmp, width, height)
            }
        }
    }.getOrDefault(false)

    private fun rasterizeIntoCompact(drawable: Drawable, width: Int, height: Int): Bitmap? {
        val bmp = compactBitmap ?: Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also {
            compactBitmap = it
            compactCanvas = Canvas(it)
        }
        val canvas = compactCanvas ?: return null
        canvas.drawColor(0, PorterDuff.Mode.SRC)
        val srcW = drawable.intrinsicWidth.takeIf { it > 0 } ?: width
        val srcH = drawable.intrinsicHeight.takeIf { it > 0 } ?: height
        val left = drawable.bounds.left
        val top = drawable.bounds.top
        val right = drawable.bounds.right
        val bottom = drawable.bounds.bottom
        val saveCount = canvas.save()
        try {
            canvas.scale(width.toFloat() / srcW, height.toFloat() / srcH)
            drawable.setBounds(0, 0, srcW, srcH)
            drawable.draw(canvas)
        } finally {
            canvas.restoreToCount(saveCount)
            drawable.setBounds(left, top, right, bottom)
        }
        return bmp
    }

    /**
     * Returns true when a VectorDrawable has a genuine transparent background silhouette
     * (>= 20% transparent pixels and non-empty foreground), rejecting full-bleed opaque squares.
     */
    private fun hasTransparentSilhouette(bitmap: Bitmap, width: Int, height: Int): Boolean {
        val size = width * height
        if (size <= 0) return false
        if (pixelBuffer.size < size) pixelBuffer = IntArray(size)
        bitmap.getPixels(pixelBuffer, 0, width, 0, 0, width, height)
        var transparentCount = 0
        var opaqueCount = 0
        for (i in 0 until size) {
            val alpha = pixelBuffer[i] ushr 24
            if (alpha < 50) {
                transparentCount++
            } else {
                opaqueCount++
            }
        }
        return opaqueCount > 0 && transparentCount * 5 >= size
    }

    private fun isGrayscaleBitmap(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled) return false
        val gen = bitmap.generationId
        cachedGrayscale[bitmap]?.takeIf { it.first == gen }?.let { return it.second }
        val result = scanGrayscale(bitmap)
        cachedGrayscale[bitmap] = gen to result
        return result
    }

    private fun scanGrayscale(bitmap: Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        if (width <= 64 && height <= 64 && bitmap.config != Bitmap.Config.HARDWARE) {
            return scanGrayscaleRect(bitmap, width, height)
        }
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
        return scanGrayscaleRect(bmp, targetW, targetH)
    }

    private fun scanGrayscaleRect(bitmap: Bitmap, width: Int, height: Int): Boolean {
        val size = width * height
        if (pixelBuffer.size < size) pixelBuffer = IntArray(size)
        bitmap.getPixels(pixelBuffer, 0, width, 0, 0, width, height)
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

    fun statusBarTargetSize(context: Context, hostContext: Context? = null): Int {
        val res = (hostContext ?: context).resources
        val ids = cachedStatusIconSizeIds ?: intArrayOf(
            res.getIdentifier("status_bar_icon_size", "dimen", "com.android.systemui"),
            res.getIdentifier("status_bar_icon_size_sp", "dimen", "com.android.systemui"),
            res.getIdentifier("status_bar_icon_drawing_size", "dimen", "com.android.systemui"),
            res.getIdentifier("status_bar_notification_icon_size", "dimen", "com.android.systemui"),
        ).filter { it != 0 }.toIntArray().also { cachedStatusIconSizeIds = it }
        return ids.maxOfOrNull { runCatching { res.getDimensionPixelSize(it) }.getOrDefault(0) }
            ?.takeIf { it > 0 }
            ?: (24f * res.displayMetrics.density).toInt().coerceAtLeast(24)
    }

    fun scaleBitmapToStatusBar(bitmap: Bitmap, targetSize: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return bitmap
        if (maxOf(w, h) <= targetSize) return bitmap
        val scale = targetSize.toDouble() / maxOf(w, h)
        val dstW = (w * scale).toInt().coerceAtLeast(1)
        val dstH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, dstW, dstH, true)
    }

    fun toStatusBarBitmap(context: Context, drawable: Drawable, hostContext: Context? = null): Bitmap {
        val targetSize = statusBarTargetSize(context, hostContext)
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w <= 0 || h <= 0) return rasterize(drawable, targetSize, targetSize)
        val scale = minOf(1.0, targetSize.toDouble() / maxOf(w, h))
        return rasterize(drawable, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
    }

    /**
     * Generates and caches a crisp monochrome chat/notification bubble placeholder Icon
     * (pure white glyph on transparent canvas so SRC_IN tinting renders black/white cleanly).
     */
    fun getPlaceholderIcon(context: Context, hostContext: Context? = null): Icon {
        val size = statusBarTargetSize(context, hostContext).coerceAtLeast(24)
        cachedPlaceholderIcon?.takeIf { cachedPlaceholderSize == size }?.let { return it }
        synchronized(this) {
            cachedPlaceholderIcon?.takeIf { cachedPlaceholderSize == size }?.let { return it }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val s = size.toFloat()
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                style = Paint.Style.FILL
            }
            // Rounded chat bubble with bottom-left tail
            val body = RectF(s * 0.12f, s * 0.15f, s * 0.88f, s * 0.75f)
            val radius = s * 0.16f
            canvas.drawRoundRect(body, radius, radius, fillPaint)
            val tail = Path().apply {
                moveTo(s * 0.24f, s * 0.71f)
                lineTo(s * 0.15f, s * 0.88f)
                lineTo(s * 0.42f, s * 0.73f)
                close()
            }
            canvas.drawPath(tail, fillPaint)
            // Two clean horizontal message line cutouts inside the bubble
            val lineH = (s * 0.085f).coerceAtLeast(2f)
            val lineR = lineH * 0.5f
            canvas.drawRoundRect(
                RectF(s * 0.26f, s * 0.32f, s * 0.74f, s * 0.32f + lineH),
                lineR,
                lineR,
                cutPaint,
            )
            canvas.drawRoundRect(
                RectF(s * 0.26f, s * 0.50f, s * 0.60f, s * 0.50f + lineH),
                lineR,
                lineR,
                cutPaint,
            )
            val icon = Icon.createWithBitmap(bmp)
            cachedPlaceholderSize = size
            cachedPlaceholderIcon = icon
            return icon
        }
    }
}
