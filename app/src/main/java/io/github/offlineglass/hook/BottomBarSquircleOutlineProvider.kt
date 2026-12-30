package io.github.offlineglass.hook

import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.adapters.setGlasmioContour
import io.github.offlineglass.hook.setBottomBarSquircle as buildCanonicalSquircle

internal class BottomBarSquircleOutlineProvider(

    private val radius: () -> Float,

    private val smoothing: () -> Float = { 0.5f },
    private val animatedPath: () -> Path? = { null },
    private val shadowOpacity: () -> Float = { 1f },
    private val glasmio: Boolean = false,

) : android.view.ViewOutlineProvider() {

    private val rect = RectF()

    private val path = Path()

    override fun getOutline(view: View, outline: android.graphics.Outline) {

        val currentPath = animatedPath()
        if (currentPath != null && !currentPath.isEmpty) {
            outline.setPath(currentPath)
            outline.alpha *= shadowOpacity()
            return
        }

        rect.set(0f, 0f, view.width.toFloat(), view.height.toFloat())

        if (glasmio) path.setGlasmioContour(rect, radius())
        else path.buildCanonicalSquircle(rect, radius(), smoothing())

        if (!path.isEmpty) {
            outline.setPath(path)
            outline.alpha *= shadowOpacity()
        }

    }

}
