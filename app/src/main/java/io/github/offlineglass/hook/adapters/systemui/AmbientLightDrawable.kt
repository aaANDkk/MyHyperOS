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

/**
 * AGSL flowing ambient-light drawable ported from HowieHChen/XiaomiHelper.
 * Rendering stays strictly inside the host ImageView's Glasmio G2 continuous-curvature outline.
 */
internal class AmbientLightDrawable(
    private val useAnim: Boolean = true,
) : Drawable() {
    private var runtimeShader: RuntimeShader? = null
    private val paint = Paint()
    private val gradientPositions = floatArrayOf(0.9f, -0.21f, 0.1f, -0.26f, 0.5f, -0.28f)
    private val colorVec4 = floatArrayOf(0f, 0f, 0f, 1f)
    private val gradientColors = FloatArray(COLOR_COUNT * 3)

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

    private enum class AnimState { STARTING, RUNNING, DONE }

    init {
        runCatching {
            runtimeShader = RuntimeShader(AGSL_SRC)
            paint.shader = runtimeShader
        }
    }

    fun animateNextResize() {
        nextResizeAnim = true
    }

    fun setLightMode(light: Boolean) {
        val next = if (light) 1 else 0
        if (isLightMode == next) return
        isLightMode = next
        invalidateSelf()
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
            colorState = AnimState.DONE
        } else {
            currentGradientColors.copyInto(sourceGradientColors)
            nextColors.copyInto(targetGradientColors)
            targetColor = color
            colorState = AnimState.STARTING
        }
        invalidateSelf()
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
        if (value) pauseTime = now else pauseDuration += (now - pauseTime)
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
        invalidateSelf()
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
        if (w > 0f && h > 0f) {
            val elapsed = if (paused) pauseTime - startTime - pauseDuration else now - startTime - pauseDuration
            shader.setFloatUniform("uTime", elapsed / 1000f)
            shader.setFloatUniform("uResolution", w, h)
            shader.setFloatUniform("uGradientColorPositions", gradientPositions)
            shader.setFloatUniform("uSdfRadius", 0f)
            shader.setIntUniform("uIsLightMode", isLightMode)

            for (i in 0 until COLOR_COUNT) {
                val offset = i * 3
                val c = currentGradientColors[i]
                gradientColors[offset] = Color.red(c) / 255f
                gradientColors[offset + 1] = Color.green(c) / 255f
                gradientColors[offset + 2] = Color.blue(c) / 255f
            }
            colorVec4[3] = (elapsed / LIGHT_ANIM_DURATION).coerceIn(0f, 1f)
            shader.setFloatUniform("uGradientColor", colorVec4)
            shader.setFloatUniform("uGradientColors", gradientColors)
            canvas.drawRect(0f, 0f, w, h, paint)
        }

        val hostView = callback as? View
        val hostVisible = hostView == null || (hostView.isShown && hostView.windowVisibility == View.VISIBLE)
        if (isVisible && hostVisible && (!paused || colorState != AnimState.DONE || resizeState != AnimState.DONE)) {
            invalidateSelf()
        }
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
        if (visible) invalidateSelf()
        return changed
    }

    companion object {
        private const val COLOR_COUNT = 3
        private const val LIGHT_ANIM_DURATION = 600f
        private const val COLOR_ANIM_DURATION = 600f
        private const val RESIZE_ANIM_DURATION = 234f

        private val HUE_OFFSETS = floatArrayOf(-10f, 2f, 14f)
        private val SATURATION_SCALES = floatArrayOf(1.04f, 1f, 0.88f)
        private val LIGHTNESS_OFFSETS = floatArrayOf(-0.06f, 0f, 0.07f)

        private fun createRelatedColors(color: Int): IntArray {
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(color, it) }
            val baseSat = if (hsl[1] < 0.12f) 0.46f else hsl[1].coerceIn(0.38f, 0.82f)
            val baseLight = hsl[2].coerceIn(0.22f, 0.78f)
            return IntArray(COLOR_COUNT) { i ->
                ColorUtils.HSLToColor(
                    floatArrayOf(
                        (hsl[0] + HUE_OFFSETS[i] + 360f) % 360f,
                        (baseSat * SATURATION_SCALES[i]).coerceIn(0.38f, 0.82f),
                        (baseLight + LIGHTNESS_OFFSETS[i]).coerceIn(0.22f, 0.78f),
                    ),
                )
            }
        }

        private fun lerpArgb(fraction: Float, start: Int, end: Int): Int {
            val a = ((start ushr 24) and 0xff) + (fraction * (((end ushr 24) and 0xff) - ((start ushr 24) and 0xff))).toInt()
            val r = ((start ushr 16) and 0xff) + (fraction * (((end ushr 16) and 0xff) - ((start ushr 16) and 0xff))).toInt()
            val g = ((start ushr 8) and 0xff) + (fraction * (((end ushr 8) and 0xff) - ((start ushr 8) and 0xff))).toInt()
            val b = (start and 0xff) + (fraction * ((end and 0xff) - (start and 0xff))).toInt()
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        private const val AGSL_SRC = """
            uniform vec2 uResolution;
            uniform float uTime;
            uniform shader uTex;
            uniform float uSdfRadius;
            uniform vec4 uGradientColor;
            uniform vec2 uGradientColorPositions[3];
            uniform vec3 uGradientColors[3];
            uniform int uIsLightMode;

            float random(vec2 st) {
                return fract(sin(dot(st.xy, vec2(12.9898, 78.233))) * 43758.5453123);
            }

            float noise(vec2 st) {
                vec2 i = floor(st);
                vec2 f = fract(st);
                float a = random(i);
                float b = random(i + vec2(1.0, 0.0));
                float c = random(i + vec2(0.0, 1.0));
                float d = random(i + vec2(1.0, 1.0));
                vec2 u = f * f * (3.0 - 2.0 * f);
                return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y;
            }

            vec3 rgb2hsv(vec3 c) {
                vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
                vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
                vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
                float d = q.x - min(q.w, q.y);
                float e = 1e-10;
                return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
            }

            vec3 hsv2rgb(vec3 c) {
                vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
                vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
                return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
            }

            vec4 main(vec2 fragCoord) {
                vec2 vUv = fragCoord / uResolution;
                vUv.y = 1.0 - vUv.y;
                vec2 uv = vUv - 0.5;
                uv.y *= uResolution.y / uResolution.x;
                uv += 0.5;

                vec4 color = vec4(0.0);
                vec2 pos = uv;
                float fx = 0.3;
                float fy = 2.0;
                float fa = 1.0;

                float ns[9];
                ns[0] = noise(vec2(1.0, uTime * fx));
                ns[1] = noise(vec2(2.0, uTime * fy));
                ns[2] = noise(vec2(1.5, uTime * fa));
                ns[3] = noise(vec2(3.0, uTime * fx));
                ns[4] = noise(vec2(4.0, uTime * fy));
                ns[5] = noise(vec2(3.5, uTime * fa));
                ns[6] = noise(vec2(5.0, uTime * fx));
                ns[7] = noise(vec2(6.0, uTime * fy));
                ns[8] = noise(vec2(5.5, uTime * fa));

                for (int i = 0; i < 3; i++) {
                    float ox = mix(-0.50, 0.50, ns[i * 3 + 0]);
                    float oy = mix(0.00, 0.03, ns[i * 3 + 1]);
                    float oa = mix(0.80, 1.00, ns[i * 3 + 2]);
                    vec2 delta = uGradientColorPositions[i] + vec2(ox, oy) - pos;
                    float dist = length(delta * 1.2);
                    float factor = smoothstep(2.0, 0.0, dist);
                    factor = pow(factor, 2.5);
                    factor = smoothstep(0.1, 1.0, factor);
                    factor += smoothstep(0.8, 0.0, vUv.y) * 0.2;
                    float s = factor * oa;

                    vec3 ballColor = rgb2hsv(uGradientColors[i]);
                    ballColor.y = clamp(ballColor.y * 1.04, 0.38, 0.82);
                    ballColor.z += pow(factor, 2.0) * 0.2;
                    if (uIsLightMode == 0) {
                        ballColor.z += pow(factor, 2.0) * 0.2;
                    } else {
                        ballColor.z = 1.0;
                    }
                    ballColor = hsv2rgb(ballColor);

                    float mixBase = (uIsLightMode == 0) ? 0.0 : 1.0;
                    float mixStrength = (uIsLightMode == 0) ? 0.8 : 0.9;
                    ballColor = mix(vec3(mixBase), ballColor, mixStrength);
                    if (uIsLightMode == 0) {
                        ballColor += pow(factor, 2.0) * 0.2;
                        ballColor += smoothstep(0.3, 0.0, vUv.y) * 0.1 * oa;
                        ballColor = pow(ballColor, vec3(1.5));
                    } else {
                        ballColor = pow(ballColor, vec3(1.1));
                    }

                    float finalS = s * ((uIsLightMode == 1) ? 0.5 : 1.0);
                    color += vec4(ballColor * finalS, finalS) * uGradientColor.a;
                }
                return min(vec4(1.0), color);
            }
        """
    }
}
