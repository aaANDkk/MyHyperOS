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
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * Optimized port of XiaomiHelper's AmbientLightDrawable.
 * Preserves the exact upstream animation timing, pause/resume state machine,
 * related-color palette, and pixel-exact shader math while hoisting all
 * frame-constant noise/RGB-HSV work to CPU and pacing steady glow at 30 FPS.
 */
internal class AmbientLightDrawable(
    private val useAnim: Boolean = true,
) : Drawable() {
    private var runtimeShader: RuntimeShader? = null
    private val paint = Paint()
    private val basePositions = floatArrayOf(0.9f, -0.21f, 0.1f, -0.26f, 0.5f, -0.28f)
    private val uniformColors = FloatArray(COLOR_COUNT * 4)

    private var pause = false
    private var startTime = SystemClock.elapsedRealtime()
    private var pauseTime = 0L
    private var pauseDuration = 0L

    private var colorState: AnimationState = AnimationState.DONE
    private var colorStartTimeMillis = 0L
    private var targetColor = Color.TRANSPARENT
    private var sourceGradientColors = createRelatedColors(Color.TRANSPARENT)
    private var currentGradientColors = createRelatedColors(Color.TRANSPARENT)
    private var targetGradientColors = createRelatedColors(Color.TRANSPARENT)

    private var resizeState: AnimationState = AnimationState.DONE
    private var resizeStartTimeMillis = 0L
    private var sourceHeight = 0
    private var currentHeight = 0
    private var targetHeight = 0

    private var isLightMode = 0
    private var nextResizeAnim = false
    private var colorsDirty = true
    private var lastW = Float.NaN
    private var lastH = Float.NaN
    private var lastLightMode = -1
    private val steadyTick = Runnable { invalidateSelf() }

    private enum class AnimationState {
        STARTING,
        RUNNING,
        DONE,
    }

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

    fun setLightMode(light: Boolean) {
        val next = if (light) 1 else 0
        if (isLightMode != next) {
            isLightMode = next
            colorsDirty = true
        }
    }

    fun setGradientColor(color: Int, skipAnim: Boolean = false) {
        if (targetColor == color) return

        val hostView = callback as? View
        val shouldSnap = !useAnim || skipAnim || hostView == null || !hostView.isShown || !hostView.isAttachedToWindow
        val nextColors = createRelatedColors(color)

        if (shouldSnap) {
            nextColors.copyInto(sourceGradientColors)
            nextColors.copyInto(currentGradientColors)
            nextColors.copyInto(targetGradientColors)
            targetColor = color
            colorState = AnimationState.DONE
        } else {
            currentGradientColors.copyInto(sourceGradientColors)
            nextColors.copyInto(targetGradientColors)
            targetColor = color
            colorState = AnimationState.STARTING
        }
        colorsDirty = true
        unscheduleSelf(steadyTick)
        invalidateSelf()
    }

    fun start(skipIntro: Boolean = false) {
        // A restored, paused player must not freeze at the transparent start of the fade.
        val intro = if (skipIntro) LIGHT_ANIM_DURATION.toLong() else 0L
        startTime = SystemClock.elapsedRealtime() - intro
        resume()
    }

    fun stop() {
        unscheduleSelf(steadyTick)
        pause()
        pauseDuration = 0L
    }

    fun pause() {
        setPause(true)
    }

    fun resume() {
        setPause(false)
    }

    private fun setPause(pause: Boolean) {
        if (pause == this.pause) return
        this.pause = pause

        val now = SystemClock.elapsedRealtime()
        if (pause) {
            pauseTime = now
            unscheduleSelf(steadyTick)
        } else {
            pauseDuration += (now - pauseTime)
            unscheduleSelf(steadyTick)
        }
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val newHeight = bounds.height()
        if (currentHeight == 0) {
            currentHeight = newHeight
        }
        if (useAnim && nextResizeAnim) {
            sourceHeight = currentHeight
            targetHeight = newHeight
            resizeState = AnimationState.STARTING
            nextResizeAnim = false
        } else {
            sourceHeight = newHeight
            currentHeight = newHeight
            resizeState = AnimationState.DONE
        }
        unscheduleSelf(steadyTick)
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val shader = runtimeShader ?: return
        if (bounds.isEmpty) return

        val now = SystemClock.elapsedRealtime()

        when (colorState) {
            AnimationState.STARTING -> {
                colorStartTimeMillis = now
                colorState = AnimationState.RUNNING
            }
            AnimationState.RUNNING -> {
                if (colorStartTimeMillis >= 0) {
                    val normalized = ((now - colorStartTimeMillis) / COLOR_ANIM_DURATION).coerceIn(0.0f, 1.0f)
                    for (index in 0 until COLOR_COUNT) {
                        currentGradientColors[index] = argbEvaluator(
                            normalized,
                            sourceGradientColors[index],
                            targetGradientColors[index],
                        )
                    }
                    if (normalized >= 1.0f) {
                        colorState = AnimationState.DONE
                        targetGradientColors.copyInto(currentGradientColors)
                    }
                    colorsDirty = true
                }
            }
            AnimationState.DONE -> Unit
        }
        when (resizeState) {
            AnimationState.STARTING -> {
                resizeStartTimeMillis = now
                resizeState = AnimationState.RUNNING
            }
            AnimationState.RUNNING -> {
                if (resizeStartTimeMillis >= 0) {
                    val normalized = ((now - resizeStartTimeMillis) / RESIZE_ANIM_DURATION).coerceIn(0.0f, 1.0f)
                    currentHeight = (sourceHeight + (targetHeight - sourceHeight) * normalized).toInt()
                    if (normalized >= 1.0f) {
                        resizeState = AnimationState.DONE
                        currentHeight = targetHeight
                    }
                }
            }
            AnimationState.DONE -> Unit
        }

        val w = bounds.width().toFloat()
        val h = currentHeight.toFloat()
        val duration = if (pause) {
            pauseTime - startTime - pauseDuration
        } else {
            now - startTime - pauseDuration
        }

        if (w > 0f && h > 0f) {
            val time = duration / 1000.0
            if (w != lastW || h != lastH) {
                shader.setFloatUniform("uResolution", w, h)
                lastW = w
                lastH = h
            }
            if (isLightMode != lastLightMode) {
                shader.setFloatUniform("uIsLightMode", isLightMode.toFloat())
                lastLightMode = isLightMode
                colorsDirty = true
            }
            shader.setFloatUniform("uAlpha", (duration / LIGHT_ANIM_DURATION).coerceIn(0.0f, 1.0f))

            val tFx = time * 0.3
            val tFy = time * 2.0
            val tFa = time
            shader.setFloatUniform(
                "uCenter0",
                basePositions[0] + (-0.50f + noise2d(1.0, tFx)),
                basePositions[1] + 0.03f * noise2d(2.0, tFy),
                0.80f + 0.20f * noise2d(1.5, tFa),
            )
            shader.setFloatUniform(
                "uCenter1",
                basePositions[2] + (-0.50f + noise2d(3.0, tFx)),
                basePositions[3] + 0.03f * noise2d(4.0, tFy),
                0.80f + 0.20f * noise2d(3.5, tFa),
            )
            shader.setFloatUniform(
                "uCenter2",
                basePositions[4] + (-0.50f + noise2d(5.0, tFx)),
                basePositions[5] + 0.03f * noise2d(6.0, tFy),
                0.80f + 0.20f * noise2d(5.5, tFa),
            )

            if (colorsDirty) {
                updateColorUniforms(shader)
                colorsDirty = false
            }
            canvas.drawRect(0.0f, 0.0f, w, h, paint)
        }

        val hostView = callback as? View
        val hostVisible = hostView == null ||
            (hostView.isAttachedToWindow && hostView.isShown && hostView.windowVisibility == View.VISIBLE)
        val animating = !pause || colorState != AnimationState.DONE || resizeState != AnimationState.DONE
        if (isVisible && hostVisible && animating) {
            val inTransition = colorState != AnimationState.DONE ||
                resizeState != AnimationState.DONE ||
                duration < LIGHT_ANIM_DURATION
            if (inTransition) {
                unscheduleSelf(steadyTick)
                invalidateSelf()
            } else {
                scheduleSelf(steadyTick, SystemClock.uptimeMillis() + STEADY_FRAME_INTERVAL_MS)
            }
        } else {
            unscheduleSelf(steadyTick)
        }
    }

    @Deprecated(
        "Deprecated in Java",
        ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat"),
    )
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
        unscheduleSelf(steadyTick)
        if (visible) invalidateSelf()
        return changed
    }

    private fun updateColorUniforms(shader: RuntimeShader) {
        val light = isLightMode == 1
        for (i in 0 until COLOR_COUNT) {
            val color = currentGradientColors[i]
            val r = Color.red(color) / 255.0
            val g = Color.green(color) / 255.0
            val b = Color.blue(color) / 255.0

            // Exact GLSL rgb2hsv:
            //   vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
            //   vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
            //   vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
            val px: Double; val py: Double; val pz: Double; val pw: Double
            if (g >= b) {
                px = g; py = b; pz = 0.0; pw = -1.0 / 3.0
            } else {
                px = b; py = g; pz = -1.0; pw = 2.0 / 3.0
            }
            val qx: Double; val qy: Double; val qz: Double; val qw: Double
            if (r >= px) {
                qx = r; qy = py; qz = pz; qw = px
            } else {
                qx = px; qy = py; qz = pw; qw = r
            }
            val d = qx - minOf(qw, qy)
            val hue = abs(qz + (qw - qy) / (6.0 * d + 1e-10))
            val sat = ((d / (qx + 1e-10)) * 1.04).coerceIn(0.38, 0.82)
            val v = qx

            // Unit-V hsv2rgb(hue, sat, 1.0)
            var rr = unitHsvChannel(hue, sat, 1.0)
            var gg = unitHsvChannel(hue, sat, 2.0 / 3.0)
            var bb = unitHsvChannel(hue, sat, 1.0 / 3.0)
            if (light) {
                rr = (0.1 + 0.9 * rr).pow(1.1)
                gg = (0.1 + 0.9 * gg).pow(1.1)
                bb = (0.1 + 0.9 * bb).pow(1.1)
            }
            val off = i * 4
            uniformColors[off] = rr.toFloat()
            uniformColors[off + 1] = gg.toFloat()
            uniformColors[off + 2] = bb.toFloat()
            uniformColors[off + 3] = v.toFloat()
        }
        shader.setFloatUniform("uColor0", uniformColors[0], uniformColors[1], uniformColors[2], uniformColors[3])
        shader.setFloatUniform("uColor1", uniformColors[4], uniformColors[5], uniformColors[6], uniformColors[7])
        shader.setFloatUniform("uColor2", uniformColors[8], uniformColors[9], uniformColors[10], uniformColors[11])
    }

    companion object {
        private const val COLOR_COUNT = 3
        private const val LIGHT_ANIM_DURATION = 600.0f
        private const val COLOR_ANIM_DURATION = 600.0f
        private const val RESIZE_ANIM_DURATION = 234.0f
        private const val STEADY_FRAME_INTERVAL_MS = 33L

        private val HUE_OFFSETS = floatArrayOf(-10f, 2f, 14f)
        private val SATURATION_SCALES = floatArrayOf(1.04f, 1f, 0.88f)
        private val LIGHTNESS_OFFSETS = floatArrayOf(-0.06f, 0f, 0.07f)

        private fun random2d(x: Double, y: Double): Double {
            val raw = sin(x * 12.9898 + y * 78.233) * 43758.5453123
            return raw - floor(raw)
        }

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

        private fun unitHsvChannel(h: Double, s: Double, k: Double): Double {
            val t = h + k
            val p = abs((t - floor(t)) * 6.0 - 3.0)
            return 1.0 + ((p - 1.0).coerceIn(0.0, 1.0) - 1.0) * s
        }

        internal fun createRelatedColors(color: Int): IntArray {
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(color, it) }
            val baseSaturation = if (hsl[1] < 0.12f) 0.46f else hsl[1].coerceIn(0.38f, 0.82f)
            val baseLightness = hsl[2].coerceIn(0.22f, 0.78f)
            return IntArray(COLOR_COUNT) { index ->
                val relatedHsl = floatArrayOf(
                    (hsl[0] + HUE_OFFSETS[index] + 360f) % 360f,
                    (baseSaturation * SATURATION_SCALES[index]).coerceIn(0.38f, 0.82f),
                    (baseLightness + LIGHTNESS_OFFSETS[index]).coerceIn(0.22f, 0.78f),
                )
                ColorUtils.HSLToColor(relatedHsl)
            }
        }

        private fun argbEvaluator(fraction: Float, startValue: Int, endValue: Int): Int {
            val startA = (startValue shr 24) and 0xff
            val startR = (startValue shr 16) and 0xff
            val startG = (startValue shr 8) and 0xff
            val startB = startValue and 0xff
            val endA = (endValue shr 24) and 0xff
            val endR = (endValue shr 16) and 0xff
            val endG = (endValue shr 8) and 0xff
            val endB = endValue and 0xff
            return ((startA + (fraction * (endA - startA)).toInt()) shl 24) or
                ((startR + (fraction * (endR - startR)).toInt()) shl 16) or
                ((startG + (fraction * (endG - startG)).toInt()) shl 8) or
                (startB + (fraction * (endB - startB)).toInt())
        }

        private const val AGSL_SRC = """
            uniform vec2 uResolution;
            uniform float uAlpha;
            uniform float uIsLightMode;

            uniform vec3 uCenter0;
            uniform vec3 uCenter1;
            uniform vec3 uCenter2;

            uniform vec4 uColor0;
            uniform vec4 uColor1;
            uniform vec4 uColor2;

            vec4 evalBlob(vec2 pos, float baseY, float bottomGlow, vec3 center, vec4 col) {
                float dist = length((center.xy - pos) * 1.2);
                float factor = smoothstep(2.0, 0.0, dist);
                factor = pow(factor, 2.5);
                factor = smoothstep(0.1, 1.0, factor) + baseY;
                float s = factor * center.z;
                if (uIsLightMode < 0.5) {
                    float f2 = factor * factor;
                    vec3 rgb = col.rgb * ((col.a + f2 * 0.4) * 0.8) + (f2 * 0.2 + bottomGlow * center.z);
                    rgb = pow(rgb, vec3(1.5));
                    return vec4(rgb * s, s);
                } else {
                    float fs = s * 0.5;
                    return vec4(col.rgb * fs, fs);
                }
            }

            vec4 main(vec2 fragCoord) {
                vec2 vUv = fragCoord / uResolution;
                vUv.y = 1.0 - vUv.y;
                vec2 pos = vec2(vUv.x, (vUv.y - 0.5) * (uResolution.y / uResolution.x) + 0.5);
                float baseY = smoothstep(0.8, 0.0, vUv.y) * 0.2;
                float bottomGlow = smoothstep(0.3, 0.0, vUv.y) * 0.1;

                vec4 color = evalBlob(pos, baseY, bottomGlow, uCenter0, uColor0)
                           + evalBlob(pos, baseY, bottomGlow, uCenter1, uColor1)
                           + evalBlob(pos, baseY, bottomGlow, uCenter2, uColor2);
                return min(vec4(1.0), color * uAlpha);
            }
        """
    }
}
