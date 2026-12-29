package btm.m.liquidglass.hook

import android.app.Activity
import android.view.View
import androidx.compose.ui.graphics.ImageBitmap

/** Stubbed in MyHyperOS: Xiaohongshu is owned by LiquidTab/HyperModifier, never HyperChanger. */
internal class XiaohongshuNavIcons(private val activity: Activity) {
    fun icon(tab: View, kind: XiaohongshuTabFeatures.Kind, selected: Boolean): ImageBitmap? = null
    fun publishActionIcon(): ImageBitmap? = null
    fun retain(tabs: List<View>) = Unit
    fun clear() = Unit
}
