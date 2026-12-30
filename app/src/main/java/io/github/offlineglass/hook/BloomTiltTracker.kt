package io.github.offlineglass.hook

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import io.github.offlineglass.rendering.PostureCompose
import io.github.offlineglass.rendering.PostureGlass
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.sqrt

/**

 * Shared device-tilt tracker driving the bloom-stroke primary light, ported

 * from miuix-blur's rememberDeviceTilt (game rotation vector at GAME rate,

 * 0.15 low-pass) plus KernelSU's gravity-rotated highlight fallback: a

 * near-flat screen keeps the upright (0, -1) reference direction. One listener

 * serves every host in this process; hosts register only while attached,

 * window-visible, and configured to draw the bloom stroke, so backgrounded

 * apps stop the sensor entirely and rest state triggers zero repaints.

 */

internal object BloomTiltTracker {

    /** Screen-plane gravity projection in device space (+X right, +Y top); (0, 0) before the first sample. */

    @Volatile

    var gravityX = 0f

        private set

    @Volatile

    var gravityY = 0f

        private set

    const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f // |g_xy| > 0.1, �?° tilt

    private const val SMOOTHING = 0.15f

    private const val INVALIDATE_DELTA_SQ = 0.0007f // �?.5° direction change before a repaint

    private val clients = CopyOnWriteArrayList<WeakReference<View>>()

    private val rotationMatrix = FloatArray(9)

    private var sensorManager: SensorManager? = null

    private var listener: SensorEventListener? = null

    private var smoothX = 0f

    private var smoothY = 0f

    private var initialized = false
    // Refraction needs a faster response than the decorative bloom highlight.
    var refractionX = 0f
        private set
    var refractionY = 0f
        private set
    var refractionZ = 0f
        private set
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

                // Gravity in device space = R^T * (0, 0, -1)_world = -(R third row).

                val gx = -rotationMatrix[6]

                val gy = -rotationMatrix[7]
                val gz = -rotationMatrix[8]

                if (!initialized) {

                    smoothX = gx

                    smoothY = gy
                    refractionX = gx
                    refractionY = gy
                    refractionZ = gz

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

        sensorManager = null

        listener = null

        initialized = false

    }

    private fun invalidateTiltedClients() {

        val magSq = smoothX * smoothX + smoothY * smoothY

        val dirX: Float

        val dirY: Float

        if (magSq > GRAVITY_DIR_THRESHOLD_SQ) {

            val invMag = 1f / sqrt(magSq)

            dirX = smoothX * invMag

            dirY = smoothY * invMag

        } else {

            dirX = 0f

            dirY = -1f

        }

        val deltaSq = (dirX - lastDirX) * (dirX - lastDirX) + (dirY - lastDirY) * (dirY - lastDirY)

        val directionChanged = deltaSq >= INVALIDATE_DELTA_SQ
        // Reuse the one already-running GAME-rate sensor, but invalidate at a
        // finer angular step so slow hand tilts do not look quantized.
        val refractionChanged = (refractionX - lastRefractionX) * (refractionX - lastRefractionX) +
            (refractionY - lastRefractionY) * (refractionY - lastRefractionY) +
            (refractionZ - lastRefractionZ) * (refractionZ - lastRefractionZ) >= 0.00000625f
        if (!directionChanged && !refractionChanged) return
        io.github.offlineglass.rendering.PostureCompose.update()
        if (refractionChanged) {
            lastRefractionX = refractionX; lastRefractionY = refractionY; lastRefractionZ = refractionZ
        }

        if (directionChanged) lastDirX = dirX

        if (directionChanged) lastDirY = dirY

        for (client in clients) {

            val view = client.get() ?: continue

            if (view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE) {

                if (directionChanged || (refractionChanged &&
                    ((view is GlassHostLayout && view.tiltRefractionEnabled) ||
                        io.github.offlineglass.rendering.PostureGlass.isTracking(view))))
                    view.postInvalidateOnAnimation()

            }

        }

    }

}
