/*
 * Ported from HowieHChen/XiaomiHelper (GPL-3.0-or-later)
 * https://github.com/HowieHChen/XiaomiHelper
 * Copyright (C) 2026 HowieHChen, howie.dev@outlook.com
 */
package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * High-efficiency AGSL flowing ambient-light drawable ported from HowieHChen/XiaomiHelper.
 *
 * Performance & compatibility design (bit-for-bit equivalent output):
 *  - Per-frame CPU hoisting: all 9 noise() evaluations, rgb2hsv/hsv2rgb conversions, and
 *    light-mode/dark-mode color coefficients are computed once per frame on CPU instead of
 *    every GPU fragment (~540k pixels/frame), eliminating 36 sin() + 18 pow() per pixel.
 *  - Pure AGSL 1.0 unrolled scalar uniforms (zero uniform arrays, zero loops, zero int uniforms)
 *    for maximum Adreno/Mali SkSL compatibility.
 *  - Adaptive frame pacing: 30 FPS (33 ms) during steady slow glow, stepping up to 60 FPS (16 ms)
 *    only during 600 ms color/intro or 234 ms resize transitions, so LTPO can step down.
 *  - Uniform dirty tracking + strict lifecycle cancellation on hide/detach/pause.
 */
internal class AmbientLightDrawable(
    private val useAnim: Boolean = true,
) : Drawable() {
    private var runtimeShader: RuntimeShader? = null
    private val paint = Paint()

    // Reusable buffers (zero per-frame heap allocations)
    private val centersScaled = FloatArray(COLOR_COUNT * 2)
    private val colorA = FloatArray(COLOR_COUNT * 3)
    private val colorB = FloatArray(COLOR_COUNT * 3)
    private val scratchHsv = FloatArray(3)
    private val scratchUnitRgb = FloatArray(3)

    private var paused = false
    private var startTime = SystemClock.elapsedRealtime()
    private var pauseTime = 0L
    private var pauseDuration = 0L

    private var colorState = AnimState.DONE
    private var colorStartTimeMillis = 0L
    private var targetColor = Color.TRANSPARENT
    private var sourceGradientColors = createRelatedColors(Color.TRANSPARENT)
    private var currentGradientColors = createRelatedColors(Color.TRANSPARENT)
    private var targetGradientColors = createRelatedColors(Color.TRANSPARENT)

    private var resizeState = AnimState.DONE
    private var resizeStartTimeMillis = 0L
    private var sourceHeight = 0
    private var currentHeight = 0
    private var targetHeight = 0

    private var isLightMode = 0
    private var nextResizeAnim = false

    // Uniform dirty tracking
    private var colorsDirty = true
    private var lastUploadedLightMode = -1
    private var lastAnimTimeSec = Float.NaN
    private var lastW = Float.NaN
    private var lastH = Float.NaN
    private var lastFade = Float.NaN

    // Adaptive frame-pacing callback (zero per-frame Runnable allocations)
    private var frameScheduled = false
    private var scheduledHost: WeakReference<View>? = null
    private val frameTick = Runnable {
        frameScheduled = false
        invalidateSelf()
    }

    private enum class AnimState { STARTING, RUNNING, DONE }

    init {
        runCatching {
            runtimeShader = RuntimeShader(AGSL_SRC)
            paint.shader = runtimeShader
        }.onFailure {
            XposedBridge.log("MyHyperOS AmbientLightDrawable shader init failed: $it")
        }
    }

    fun animateNextResize() {
        nextResizeAnim = true
    }

    fun cancelScheduledFrame() {
        if (!frameScheduled) return
        scheduledHost?.get()?.removeCallbacks(frameTick)
        scheduledHost = null
        frameScheduled = false
    }

    private fun requestImmediateRedraw() {
        cancelScheduledFrame()
        invalidateSelf()
    }

    fun setLightMode(light: Boolean) {
        val next = if (light) 1 else 0
        if (isLightMode == next) return
        isLightMode = next
        colorsDirty = true
        requestImmediateRedraw()
    }

    fun setGradientColor(color: Int, skipAnim: Boolean = false) {
        if (targetColor == color && targetGradientColors.contentEquals(createRelatedColors(color))) return
        setGradientColors(color, createRelatedColors(color), skipAnim)
    }

    fun setGradientColors(seedColor: Int, palette: IntArray, skipAnim: Boolean = false) {
        if (palette.size < COLOR_COUNT) return
        if (targetColor == seedColor &&
            targetGradientColors[0] == palette[0] &&
            targetGradientColors[1] == palette[1] &&
            targetGradientColors[2] == palette[2]
        ) return
        val hostView = callback as? View
        val shouldSnap = !useAnim || skipAnim || hostView == null || !hostView.isShown || !hostView.isAttachedToWindow
        if (shouldSnap) {
            palette.copyInto(sourceGradientColors, 0, 0, COLOR_COUNT)
            palette.copyInto(currentGradientColors, 0, 0, COLOR_COUNT)
            palette.copyInto(targetGradientColors, 0, 0, COLOR_COUNT)
            targetColor = seedColor
            colorState = AnimState.DONE
        } else {
            currentGradientColors.copyInto(sourceGradientColors)
            palette.copyInto(targetGradientColors, 0, 0, COLOR_COUNT)
            targetColor = seedColor
            colorState = AnimState.STARTING
        }
        colorsDirty = true
        requestImmediateRedraw()
    }

    fun start(skipIntro: Boolean = false) {
        val intro = if (skipIntro) LIGHT_ANIM_DURATION.toLong() else 0L
        startTime = SystemClock.elapsedRealtime() - intro
        resume()
    }

    fun stop() {
        pause()
        pauseDuration = 0L
    }

    fun pause() = setPaused(true)
    fun resume() = setPaused(false)

    private fun setPaused(value: Boolean) {
        if (value == paused) return
        paused = value
        val now = SystemClock.elapsedRealtime()
        if (value) {
            pauseTime = now
            cancelScheduledFrame()
        } else {
            pauseDuration += (now - pauseTime)
        }
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val newHeight = bounds.height()
        if (currentHeight == 0) currentHeight = newHeight
        if (useAnim && nextResizeAnim) {
            sourceHeight = currentHeight
            targetHeight = newHeight
            resizeState = AnimState.STARTING
            nextResizeAnim = false
        } else {
            sourceHeight = newHeight
            currentHeight = newHeight
            resizeState = AnimState.DONE
        }
        requestImmediateRedraw()
    }

    override fun draw(canvas: Canvas) {
        val shader = runtimeShader ?: return
        if (bounds.isEmpty) return

        val now = SystemClock.elapsedRealtime()
        when (colorState) {
            AnimState.STARTING -> {
                colorStartTimeMillis = now
                colorState = AnimState.RUNNING
            }
            AnimState.RUNNING -> {
                val fraction = ((now - colorStartTimeMillis) / COLOR_ANIM_DURATION).coerceIn(0f, 1f)
                for (i in 0 until COLOR_COUNT) {
                    currentGradientColors[i] = lerpArgb(fraction, sourceGradientColors[i], targetGradientColors[i])
                }
                colorsDirty = true
                if (fraction >= 1f) {
                    colorState = AnimState.DONE
                    targetGradientColors.copyInto(currentGradientColors)
                }
            }
            AnimState.DONE -> Unit
        }
        when (resizeState) {
            AnimState.STARTING -> {
                resizeStartTimeMillis = now
                resizeState = AnimState.RUNNING
            }
            AnimState.RUNNING -> {
                val fraction = ((now - resizeStartTimeMillis) / RESIZE_ANIM_DURATION).coerceIn(0f, 1f)
                currentHeight = (sourceHeight + (targetHeight - sourceHeight) * fraction).toInt()
                if (fraction >= 1f) {
                    resizeState = AnimState.DONE
                    currentHeight = targetHeight
                }
            }
            AnimState.DONE -> Unit
        }

        val w = bounds.width().toFloat()
        val h = currentHeight.toFloat()
        var elapsed = 0L
        if (w > 0f && h > 0f) {
            elapsed = if (paused) pauseTime - startTime - pauseDuration else now - startTime - pauseDuration
            val timeSec = elapsed / 1000f
            // Never freeze a paused card at 0% opacity if pause() arrived right after attach().
            val fade = if (paused) 1f else (elapsed / LIGHT_ANIM_DURATION).coerceIn(0f, 1f)

            if (w != lastW || h != lastH || fade != lastFade) {
                shader.setFloatUniform("uGeom", 1f / w, 1f / h, h / w, fade)
                lastW = w
                lastH = h
                lastFade = fade
            }

            if (timeSec != lastAnimTimeSec) {
                uploadMotionUniforms(shader, timeSec.toDouble())
                lastAnimTimeSec = timeSec
            }

            if (lastUploadedLightMode != isLightMode) {
                shader.setFloatUniform("uIsLightMode", isLightMode.toFloat())
                lastUploadedLightMode = isLightMode
                colorsDirty = true
            }

            if (colorsDirty) {
                uploadColorUniforms(shader)
                colorsDirty = false
            }

            canvas.drawRect(0f, 0f, w, h, paint)
        }

        val hostView = callback as? View
        val hostActive = hostView != null && hostView.isAttachedToWindow &&
            hostView.isShown && hostView.windowVisibility == View.VISIBLE
        val needsAnimation = isVisible && hostActive &&
            (!paused || colorState != AnimState.DONE || resizeState != AnimState.DONE)
        if (needsAnimation) {
            if (!frameScheduled) {
                val transitioning = colorState != AnimState.DONE ||
                    resizeState != AnimState.DONE ||
                    (!paused && elapsed < LIGHT_ANIM_DURATION)
                val delayMs = if (transitioning) TRANSITION_FRAME_MS else STEADY_FRAME_MS
                frameScheduled = true
                scheduledHost = WeakReference(hostView)
                hostView.postOnAnimationDelayed(frameTick, delayMs)
            }
        } else {
            cancelScheduledFrame()
        }
    }

    private fun uploadMotionUniforms(shader: RuntimeShader, timeSec: Double) {
        val tFx = timeSec * FX
        val tFy = timeSec * FY
        val tFa = timeSec * FA
        var oa0 = 1f
        var oa1 = 1f
        var oa2 = 1f
        for (i in 0 until COLOR_COUNT) {
            val baseSeed = (i * 2 + 1).toDouble()
            val nX = noise2d(baseSeed, tFx)
            val nY = noise2d(baseSeed + 1.0, tFy)
            val nA = noise2d(baseSeed + 0.5, tFa)
            val ox = -0.50f + nX
            val oy = 0.03f * nY
            val oa = 0.80f + 0.20f * nA
            val idx = i * 2
            centersScaled[idx] = (BASE_POSITIONS[idx] + ox) * 1.2f
            centersScaled[idx + 1] = (BASE_POSITIONS[idx + 1] + oy) * 1.2f
            when (i) {
                0 -> oa0 = oa
                1 -> oa1 = oa
                else -> oa2 = oa
            }
        }
        shader.setFloatUniform("uC0", centersScaled[0], centersScaled[1])
        shader.setFloatUniform("uC1", centersScaled[2], centersScaled[3])
        shader.setFloatUniform("uC2", centersScaled[4], centersScaled[5])
        shader.setFloatUniform("uAlphas", oa0, oa1, oa2)
    }

    private fun uploadColorUniforms(shader: RuntimeShader) {
        val light = isLightMode != 0
        for (i in 0 until COLOR_COUNT) {
            val c = currentGradientColors[i]
            Color.RGBToHSV(Color.red(c), Color.green(c), Color.blue(c), scratchHsv)
            val sat = (scratchHsv[1] * 1.04f).coerceIn(0.38f, 0.82f)
            val v0 = scratchHsv[2]
            hsvToUnitRgb(scratchHsv[0], sat, scratchUnitRgb)
            val off = i * 3
            if (light) {
                colorA[off] = (0.1f + 0.9f * scratchUnitRgb[0]).toDouble().pow(1.1).toFloat()
                colorA[off + 1] = (0.1f + 0.9f * scratchUnitRgb[1]).toDouble().pow(1.1).toFloat()
                colorA[off + 2] = (0.1f + 0.9f * scratchUnitRgb[2]).toDouble().pow(1.1).toFloat()
                colorB[off] = 0f
                colorB[off + 1] = 0f
                colorB[off + 2] = 0f
            } else {
                val baseScale = 0.8f * v0
                colorA[off] = baseScale * scratchUnitRgb[0]
                colorA[off + 1] = baseScale * scratchUnitRgb[1]
                colorA[off + 2] = baseScale * scratchUnitRgb[2]
                colorB[off] = 0.32f * scratchUnitRgb[0] + 0.2f
                colorB[off + 1] = 0.32f * scratchUnitRgb[1] + 0.2f
                colorB[off + 2] = 0.32f * scratchUnitRgb[2] + 0.2f
            }
        }
        shader.setFloatUniform("uA0", colorA[0], colorA[1], colorA[2])
        shader.setFloatUniform("uA1", colorA[3], colorA[4], colorA[5])
        shader.setFloatUniform("uA2", colorA[6], colorA[7], colorA[8])
        shader.setFloatUniform("uB0", colorB[0], colorB[1], colorB[2])
        shader.setFloatUniform("uB1", colorB[3], colorB[4], colorB[5])
        shader.setFloatUniform("uB2", colorB[6], colorB[7], colorB[8])
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) {
            requestImmediateRedraw()
        } else {
            cancelScheduledFrame()
        }
        return changed
    }

    companion object {
        private const val COLOR_COUNT = 3
        private const val LIGHT_ANIM_DURATION = 600f
        private const val COLOR_ANIM_DURATION = 600f
        private const val RESIZE_ANIM_DURATION = 234f

        // 30 FPS steady-state glow (allows LTPO drop); 60 FPS during active transitions.
        private const val STEADY_FRAME_MS = 33L
        private const val TRANSITION_FRAME_MS = 16L

        private const val FX = 0.3
        private const val FY = 2.0
        private const val FA = 1.0

        private val BASE_POSITIONS = floatArrayOf(0.9f, -0.21f, 0.1f, -0.26f, 0.5f, -0.28f)
        private val HUE_OFFSETS = floatArrayOf(-10f, 2f, 14f)
        private val SATURATION_SCALES = floatArrayOf(1.04f, 1f, 0.88f)
        private val LIGHTNESS_OFFSETS = floatArrayOf(-0.06f, 0f, 0.07f)

        private fun fract(v: Double): Double = v - floor(v)

        private fun random2d(x: Double, y: Double): Double =
            fract(sin(x * 12.9898 + y * 78.233) * 43758.5453123)

        private fun noise2d(x: Double, y: Double): Float {
            val ix = floor(x)
            val iy = floor(y)
            val fx = x - ix
            val fy = y - iy
            val a = random2d(ix, iy)
            val b = random2d(ix + 1.0, iy)
            val c = random2d(ix, iy + 1.0)
            val d = random2d(ix + 1.0, iy + 1.0)
            val ux = fx * fx * (3.0 - 2.0 * fx)
            val uy = fy * fy * (3.0 - 2.0 * fy)
            return (a + (b - a) * ux + (c - a) * uy * (1.0 - ux) + (d - b) * ux * uy).toFloat()
        }

        private fun hsvToUnitRgb(hDeg: Float, s: Float, out: FloatArray) {
            val h6 = ((hDeg % 360f + 360f) % 360f) / 60f
            val x = s * (1f - abs(h6 % 2f - 1f))
            val m = 1f - s
            var r = 0f
            var g = 0f
            var b = 0f
            when {
                h6 < 1f -> { r = s; g = x }
                h6 < 2f -> { r = x; g = s }
                h6 < 3f -> { g = s; b = x }
                h6 < 4f -> { g = x; b = s }
                h6 < 5f -> { r = x; b = s }
                else -> { r = s; b = x }
            }
            out[0] = r + m
            out[1] = g + m
            out[2] = b + m
        }

        internal fun createRelatedColors(color: Int): IntArray {
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(color, it) }
            val baseHue = hsl[0]
            val baseSat = if (hsl[1] < 0.12f) 0.46f else hsl[1].coerceIn(0.38f, 0.82f)
            val baseLight = hsl[2].coerceIn(0.22f, 0.78f)
            val out = IntArray(COLOR_COUNT)
            for (i in 0 until COLOR_COUNT) {
                hsl[0] = (baseHue + HUE_OFFSETS[i] + 360f) % 360f
                hsl[1] = (baseSat * SATURATION_SCALES[i]).coerceIn(0.38f, 0.82f)
                hsl[2] = (baseLight + LIGHTNESS_OFFSETS[i]).coerceIn(0.22f, 0.78f)
                out[i] = ColorUtils.HSLToColor(hsl)
            }
            return out
        }

        private fun lerpArgb(fraction: Float, start: Int, end: Int): Int {
            val a = ((start ushr 24) and 0xff) + (fraction * (((end ushr 24) and 0xff) - ((start ushr 24) and 0xff))).toInt()
            val r = ((start ushr 16) and 0xff) + (fraction * (((end ushr 16) and 0xff) - ((start ushr 16) and 0xff))).toInt()
            val g = ((start ushr 8) and 0xff) + (fraction * (((end ushr 8) and 0xff) - ((start ushr 8) and 0xff))).toInt()
            val b = (start and 0xff) + (fraction * ((end and 0xff) - (start and 0xff))).toInt()
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        // Pure AGSL 1.0 unrolled shader: zero arrays, zero loops, zero sin(), zero pow(), zero int uniforms.
        private const val AGSL_SRC = """
            uniform vec4 uGeom;
            uniform vec2 uC0;
            uniform vec2 uC1;
            uniform vec2 uC2;
            uniform vec3 uAlphas;
            uniform vec3 uA0;
            uniform vec3 uA1;
            uniform vec3 uA2;
            uniform vec3 uB0;
            uniform vec3 uB1;
            uniform vec3 uB2;
            uniform float uIsLightMode;

            vec4 evalBall(vec2 pos12, vec2 center, float oa, vec3 cA, vec3 cB, float bottomGlow, float darkBottom) {
                float dist = length(center - pos12);
                float factor = smoothstep(2.0, 0.0, dist);
                factor = factor * factor * sqrt(factor);
                factor = smoothstep(0.1, 1.0, factor) + bottomGlow;
                if (uIsLightMode < 0.5) {
                    float f2 = factor * factor;
                    vec3 ballColor = max(cA + cB * f2 + vec3(darkBottom * oa), vec3(0.0));
                    ballColor *= sqrt(ballColor);
                    float finalS = factor * oa;
                    return vec4(ballColor * finalS, finalS);
                } else {
                    float finalS = factor * oa * 0.5;
                    return vec4(cA * finalS, finalS);
                }
            }

            vec4 main(vec2 fragCoord) {
                vec2 vUv = fragCoord * uGeom.xy;
                vUv.y = 1.0 - vUv.y;
                vec2 pos12 = vec2(vUv.x, (vUv.y - 0.5) * uGeom.z + 0.5) * 1.2;

                float bottomGlow = smoothstep(0.8, 0.0, vUv.y) * 0.2;
                float darkBottom = (uIsLightMode < 0.5) ? (smoothstep(0.3, 0.0, vUv.y) * 0.1) : 0.0;

                vec4 color = evalBall(pos12, uC0, uAlphas.x, uA0, uB0, bottomGlow, darkBottom);
                color += evalBall(pos12, uC1, uAlphas.y, uA1, uB1, bottomGlow, darkBottom);
                color += evalBall(pos12, uC2, uAlphas.z, uA2, uB2, bottomGlow, darkBottom);
                return min(vec4(1.0), color * uGeom.w);
            }
        """
    }
}
