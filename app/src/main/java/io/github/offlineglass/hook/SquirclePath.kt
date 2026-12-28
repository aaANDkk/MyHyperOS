package io.github.offlineglass.hook

import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Choreographer
import android.view.View
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import androidx.graphics.shapes.transformed
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun globalGlassBottomGapPx(view: View): Int {
    val rootHeight = view.rootView.height.takeIf { it > 0 }
    val displayHeight = view.resources.displayMetrics.heightPixels
    val screenHeight = rootHeight ?: displayHeight
    return (screenHeight * 68f / 2656f).roundToInt().coerceAtLeast(1)
}

internal fun scaleBottomBarMarginPx(base: Int, percent: Float): Int =
    if (percent == 100f) base else (base * (percent.coerceIn(50f, 200f) / 100f)).roundToInt()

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

private val extendedCornerPaths = android.util.LruCache<List<Float>, Path>(12)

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

internal fun Path.setBottomBarSquircle(
    rect: RectF,
    radius: Float,
    smoothing: Float = 0.5f,
    reference: SquircleReference? = null,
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
        val continuous = RoundedPolygon(
            vertices = floatArrayOf(
                rect.left, rect.top,
                rect.right, rect.top,
                rect.right, rect.bottom,
                rect.left, rect.bottom,
            ),
            rounding = CornerRounding(cornerRadius, (-strength).coerceAtMost(1f)),
            centerX = rect.centerX(),
            centerY = rect.centerY(),
        )
        if (strength < -1f) {
            val side = min(rect.width(), rect.height())
            val target = reference?.transformed(side, cornerRadius, rect) ?: run {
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
            val morph = androidx.graphics.shapes.Morph(continuous, target)
            morph.toPath(progress = (-strength - 1f).coerceIn(0f, 1f), path = this)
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

internal object BloomTiltTracker {
    @Volatile var gravityX = 0f; private set
    @Volatile var gravityY = 0f; private set
    const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f
    private const val SMOOTHING = 0.15f
    private const val INVALIDATE_DELTA_SQ = 0.0007f
    private val clients = java.util.concurrent.CopyOnWriteArrayList<WeakReference<View>>()
    private val rotationMatrix = FloatArray(9)
    private var sensorManager: SensorManager? = null
    private var listener: SensorEventListener? = null
    private var smoothX = 0f
    private var smoothY = 0f
    private var initialized = false
    var refractionX = 0f; private set
    var refractionY = 0f; private set
    var refractionZ = 0f; private set
    private var lastRefractionZ = 0f
    private var lastDirX = 0f
    private var lastDirY = -1f
    private var lastRefractionX = 0f
    private var lastRefractionY = 0f

    fun register(view: View) {
        clients.removeAll { it.get() === view || it.get() == null }
        clients.add(WeakReference(view))
        ensureListening(view)
    }

    fun unregister(view: View) {
        clients.removeAll { it.get() === view || it.get() == null }
        if (clients.isEmpty()) stopListening()
    }

    private fun ensureListening(view: View) {
        if (listener != null) return
        val manager = runCatching {
            view.context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }.getOrNull() ?: return
        val rotationSensor = manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: return
        val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                val gx = -rotationMatrix[6]
                val gy = -rotationMatrix[7]
                val gz = -rotationMatrix[8]
                if (!initialized) {
                    smoothX = gx; smoothY = gy
                    refractionX = gx; refractionY = gy; refractionZ = gz
                    initialized = true
                } else {
                    smoothX += (gx - smoothX) * SMOOTHING
                    smoothY += (gy - smoothY) * SMOOTHING
                    refractionX += (gx - refractionX) * 0.55f
                    refractionY += (gy - refractionY) * 0.55f
                    refractionZ += (gz - refractionZ) * 0.55f
                }
                gravityX = smoothX
                gravityY = smoothY
                invalidateTiltedClients()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val registered = runCatching {
            manager.registerListener(sensorListener, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
        }.getOrDefault(false)
        if (!registered) return
        sensorManager = manager
        listener = sensorListener
    }

    private fun stopListening() {
        listener?.let { sensorManager?.unregisterListener(it) }
        sensorManager = null; listener = null; initialized = false
    }

    private fun invalidateTiltedClients() {
        val magSq = smoothX * smoothX + smoothY * smoothY
        val dirX: Float
        val dirY: Float
        if (magSq > GRAVITY_DIR_THRESHOLD_SQ) {
            val invMag = 1f / sqrt(magSq)
            dirX = smoothX * invMag; dirY = smoothY * invMag
        } else {
            dirX = 0f; dirY = -1f
        }
        val deltaSq = (dirX - lastDirX) * (dirX - lastDirX) + (dirY - lastDirY) * (dirY - lastDirY)
        val directionChanged = deltaSq >= INVALIDATE_DELTA_SQ
        val refractionChanged = (refractionX - lastRefractionX) * (refractionX - lastRefractionX) +
            (refractionY - lastRefractionY) * (refractionY - lastRefractionY) +
            (refractionZ - lastRefractionZ) * (refractionZ - lastRefractionZ) >= 0.00000625f
        if (!directionChanged && !refractionChanged) return
        io.github.offlineglass.rendering.PostureCompose.update()
        if (refractionChanged) {
            lastRefractionX = refractionX; lastRefractionY = refractionY; lastRefractionZ = refractionZ
        }
        if (directionChanged) { lastDirX = dirX; lastDirY = dirY }
        for (client in clients) {
            val view = client.get() ?: continue
            if (view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE) {
                if (directionChanged || (refractionChanged && io.github.offlineglass.rendering.PostureGlass.isTracking(view)))
                    view.postInvalidateOnAnimation()
            }
        }
    }
}

internal class SpringFloat(
    initialValue: Float,
    private val stiffness: Float,
    dampingRatio: Float,
    private val threshold: Float,
    private val update: (value: Float, velocity: Float) -> Unit,
) : Choreographer.FrameCallback {
    private val damping = 2f * dampingRatio * sqrt(stiffness)
    private var monotonicReturn = false
    private val choreographer = Choreographer.getInstance()
    private var value = initialValue
    private var target = initialValue
    private var lastFrameNanos = 0L
    private var running = false
    internal val isRunning: Boolean get() = running
    var velocity = 0f; private set

    internal fun returnTo(newTarget: Float) {
        monotonicReturn = true
        if (velocity * (newTarget - value) <= 0f) velocity = 0f
        animateTo(newTarget)
    }

    internal fun resumeOscillation() { monotonicReturn = false }

    fun animateTo(newTarget: Float) {
        target = newTarget
        if (!running) {
            running = true; lastFrameNanos = 0L
            choreographer.postFrameCallback(this)
        }
    }

    fun snapTo(newValue: Float) {
        cancel()
        value = newValue; target = newValue; velocity = 0f
        update(value, velocity)
    }

    fun cancel() {
        if (running) choreographer.removeFrameCallback(this)
        running = false; lastFrameNanos = 0L
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (lastFrameNanos == 0L) {
            lastFrameNanos = frameTimeNanos
            update(value, velocity)
            choreographer.postFrameCallback(this)
            return
        }
        val totalDt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 1f / 20f)
        lastFrameNanos = frameTimeNanos
        val steps = ceil(totalDt / (1f / 120f)).toInt().coerceAtLeast(1)
        val dt = totalDt / steps
        repeat(steps) {
            val distance = target - value
            val acceleration = stiffness * distance -
                (if (monotonicReturn) 2f * sqrt(stiffness) else damping) * velocity
            velocity += acceleration * dt
            val delta = velocity * dt
            if (monotonicReturn && (delta * distance < 0f || abs(delta) >= abs(distance))) {
                if (delta * distance >= 0f) value = target
                velocity = 0f
            } else value += delta
        }
        update(value, velocity)
        if (abs(value - target) <= threshold && abs(velocity) <= threshold * 10f) {
            value = target; velocity = 0f; running = false; lastFrameNanos = 0L
            update(value, velocity)
        } else {
            choreographer.postFrameCallback(this)
        }
    }
}
