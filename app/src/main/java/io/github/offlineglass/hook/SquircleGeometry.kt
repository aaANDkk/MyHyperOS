package io.github.offlineglass.hook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Trace
import android.util.LruCache
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import androidx.graphics.shapes.transformed
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.rendering.BottomBarIndicatorStyle
import kotlin.math.max
import kotlin.math.min

/**

 * Rebuilds an Android canvas path with MIUIX's continuous squircle curve.

 *

 * The injected renderer is View/Canvas based, while miuix-squircle exposes a

 * Compose Path extension. This is the allocation-free Android Path equivalent

 * of miuix-squircle 0.9.3's addSquircleRect (extension 1.1, control 0.357), so

 * the moving indicator does not allocate a Compose wrapper on every frame.

 */

private val extendedCornerPaths = android.util.LruCache<List<Float>, Path>(12)

private inline fun <T> traceOutlineStage(enabled: Boolean, name: String, block: () -> T): T {
    if (!enabled) return block()
    android.os.Trace.beginSection(name)
    return try { block() } finally { android.os.Trace.endSection() }
}

internal class SquircleReference {
    private var side = Float.NaN
    private var radius = Float.NaN
    private var polygon: RoundedPolygon? = null
    private val bounds = RectF()
    private val matrix = android.graphics.Matrix()

    fun transformed(size: Float, cornerRadius: Float, rect: RectF): RoundedPolygon {
        val existing = polygon
        val inner = if (existing != null && side == size && radius == cornerRadius) existing else {
            val next = RoundedPolygon(
                vertices = floatArrayOf(0f, 0f, size, 0f, size, size, 0f, size),
                rounding = CornerRounding(cornerRadius, 1f),
                centerX = size / 2f, centerY = size / 2f,
            )
            next.toPath().computeBounds(bounds, true)
            side = size
            radius = cornerRadius
            polygon = next
            next
        }
        matrix.setRectToRect(bounds, rect, android.graphics.Matrix.ScaleToFit.FILL)
        return inner.transformed(matrix)
    }
}

/** Diagnostic only: can fixed corner order replace measured cubic matching? */
internal fun checkFixedOutlinePairing(rect: RectF, radius: Float): String {
    val side = min(rect.width(), rect.height())
    val r = radius.coerceIn(0f, side / 2f)
    val source = RoundedPolygon(
        vertices = floatArrayOf(rect.left, rect.top, rect.right, rect.top,
            rect.right, rect.bottom, rect.left, rect.bottom),
        rounding = CornerRounding(r, 1f), centerX = rect.centerX(), centerY = rect.centerY(),
    )
    val target = SquircleReference().transformed(side, r, rect)
    val progress = (-io.github.offlineglass.rendering.BottomBarIndicatorStyle.CURVE - 1f).coerceIn(0f, 1f)
    val expected = androidx.graphics.shapes.Morph(source, target).asCubics(progress)
    if (source.cubics.size != target.cubics.size || source.cubics.size != expected.size)
        return "segments:${source.cubics.size}/${target.cubics.size}->${expected.size}"
    fun coordinates(c: androidx.graphics.shapes.Cubic) = floatArrayOf(
        c.anchor0X, c.anchor0Y, c.control0X, c.control0Y,
        c.control1X, c.control1Y, c.anchor1X, c.anchor1Y,
    )
    for (shift in target.cubics.indices) {
        if (expected.indices.all { i ->
            val a = coordinates(source.cubics[i])
            val b = coordinates(target.cubics[(i + shift) % expected.size])
            val e = coordinates(expected[i])
            a.indices.all { j -> (a[j] + (b[j] - a[j]) * progress).toBits() == e[j].toBits() }
        }) return "equal"
    }
    return "controlPoints"
}

internal fun Path.setBottomBarSquircle(
    rect: RectF, radius: Float, smoothing: Float = 0.5f, reference: SquircleReference? = null,
    useSharedCache: Boolean = true,
    traceStages: Boolean = false,
) {

    reset()

    if (rect.isEmpty) return

    val strength = smoothing.coerceIn(-2f, 1f)

    val cornerRadius = max(0f, radius).coerceAtMost(min(rect.width(), rect.height()) * 0.5f)

    if (cornerRadius <= 0f) {

        addRect(rect, Path.Direction.CW)

        return

    }

    if (strength < 0f) {
        val extendedKey = if (strength < -1f && useSharedCache)
            listOf(rect.left, rect.top, rect.right, rect.bottom, cornerRadius, strength) else null
        extendedKey?.let { key ->
            extendedCornerPaths.get(key)?.let { cached -> set(cached); return }
        }

        // AndroidX graphics-shapes keeps the rectangle bounds fixed and builds

        // the smoothing transition inside them.  This is the canonical inward

        // continuous-corner construction; do not emulate it by mirroring a

        // single cubic control point (that creates pinched, non-G2 corners).

        val measure = traceStages && io.github.offlineglass.BuildConfig.DEBUG && android.os.Trace.isEnabled()
        val continuous = traceOutlineStage(measure, "LiquidTab.Outline.Source") { RoundedPolygon(

            vertices = floatArrayOf(

                rect.left, rect.top,

                rect.right, rect.top,

                rect.right, rect.bottom,

                rect.left, rect.bottom,

            ),

            rounding = CornerRounding(cornerRadius, (-strength).coerceAtMost(1f)),

            centerX = rect.centerX(),

            centerY = rect.centerY(),

        ) }
        if (strength < -1f) {
            // Continue toward a smooth elliptical contour with the SAME four
            // rounded corners. A bevel target collapses to six pointed vertices
            // at a half-height radius and must never be used for this lens.
            val side = min(rect.width(), rect.height())
            val target = traceOutlineStage(measure, "LiquidTab.Outline.Target") {
            reference?.transformed(side, cornerRadius, rect) ?: run {
            val inner = RoundedPolygon(
                vertices = floatArrayOf(0f, 0f, side, 0f, side, side, 0f, side),
                rounding = CornerRounding(cornerRadius, 1f),
                centerX = side / 2f, centerY = side / 2f,
            )
            val innerBounds = RectF()
            inner.toPath().computeBounds(innerBounds, true)
            val boundsMatrix = android.graphics.Matrix().apply {
                setRectToRect(innerBounds, rect, android.graphics.Matrix.ScaleToFit.FILL)
            }
            inner.transformed(boundsMatrix)
            }
            }
            val morph = traceOutlineStage(measure, "LiquidTab.Outline.Match") {
                androidx.graphics.shapes.Morph(continuous, target)
            }
            traceOutlineStage(measure, "LiquidTab.Outline.Write") {
                morph.toPath(progress = (-strength - 1f).coerceIn(0f, 1f), path = this)
            }
            extendedKey?.let { extendedCornerPaths.put(it, Path(this)) }
        } else {
            continuous.toPath(this)
        }

        return

    }

    val extent = max(0f, radius * (1f + 0.2f * strength))

        .coerceAtMost(min(rect.width(), rect.height()) * 0.5f)

    if (extent <= 0f) {

        addRect(rect, Path.Direction.CW)

        return

    }

    // 0 = conventional circular corner. Positive values retain the approved

    // MIUIX-style outward/full curve.

    val controlRatio = 0.448f - 0.182f * strength

    val control = extent * controlRatio

    moveTo(rect.left + extent, rect.top)

    lineTo(rect.right - extent, rect.top)

    cubicTo(rect.right - control, rect.top, rect.right, rect.top + control, rect.right, rect.top + extent)

    lineTo(rect.right, rect.bottom - extent)

    cubicTo(rect.right, rect.bottom - control, rect.right - control, rect.bottom, rect.right - extent, rect.bottom)

    lineTo(rect.left + extent, rect.bottom)

    cubicTo(rect.left + control, rect.bottom, rect.left, rect.bottom - control, rect.left, rect.bottom - extent)

    lineTo(rect.left, rect.top + extent)

    cubicTo(rect.left, rect.top + control, rect.left + control, rect.top, rect.left + extent, rect.top)

    close()

}

internal fun android.graphics.drawable.Drawable.toBitmapSafely(w: Int, h: Int): Bitmap? {

    if (w <= 0 || h <= 0) return null

    return runCatching {

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val canvas = Canvas(bmp)

        val oldBounds = bounds

        setBounds(0, 0, w, h)

        try {

            draw(canvas)

        } finally {

            bounds = oldBounds

        }

        bmp

    }.getOrNull()

}
