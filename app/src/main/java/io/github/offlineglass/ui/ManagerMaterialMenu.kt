package io.github.offlineglass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.rendering.GlassEdgeHighlight
import io.github.offlineglass.rendering.NativeBackdropBlur
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.window.WindowListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.drawBackdrop
import kotlin.math.roundToInt

internal data class ManagerPopupMenu(
    val anchor: Rect,
    val items: List<String>,
    val onSelect: (Int) -> Unit,
    val selectedIndex: Int? = null,
)

internal val LocalOpenManagerPopupMenu = staticCompositionLocalOf<(ManagerPopupMenu) -> Unit> { {} }

@Composable
internal fun ManagerGlassPopupMenu(
    settings: ManagerSettings,
    backdrop: Backdrop,
    menu: ManagerPopupMenu,
    dark: Boolean,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val opacity = remember { Animatable(0f) }
    LaunchedEffect(Unit) { opacity.animateTo(1f, tween(180)) }
    val edge = remember { ManagerGlassEdge() }
    val smoothing = LocalIosSmoothing.current
    val shape = remember(smoothing) { BottomBarSquircleShape(CornerSize(22.dp), smoothing) }
    val config = settings.glass
    val tint = MiuixTheme.colorScheme.surfaceContainer
    val insets = WindowInsets.safeDrawing
    val provider = ListPopupDefaults.DropdownPositionProvider

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()
            .graphicsLayer { alpha = opacity.value }
            .background(MiuixTheme.colorScheme.windowDimming)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ))
        Layout(content = {
            Box(
                Modifier.graphicsLayer { alpha = opacity.value }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            val blurPx = config.blurRadius.dp.toPx()
                            renderEffect = NativeBackdropBlur.effect(blurPx).asComposeRenderEffect()
                            downscaleFactor = 1
                            padding = NativeBackdropBlur.padding(blurPx, padding)
                            managerLens(20.dp.toPx(), 32.dp.toPx(), depthEffect = true)
                        },
                        highlight = { iosIndicatorSpecular.copy(alpha = 0f) },
                        onDrawSurface = {
                            drawRect(tint.copy(alpha = (if (dark) config.darkAlpha else config.lightAlpha).coerceIn(0f, 1f)))
                            if (config.outlineEnabled) edge.draw(
                                this, shape, dark, GlassEdgeHighlight.panelLightAlpha(dark, config.darkBarHighlightStrength),
                            )
                        },
                    ).clip(shape),
            ) {
                ManagerPopupMenuItems(menu.items, menu.selectedIndex) { index ->
                    onDismiss()
                    menu.onSelect(index)
                }
            }
        }) { measurables, constraints ->
            val safeArea = IntRect(
                insets.getLeft(this, layoutDirection), insets.getTop(this),
                constraints.maxWidth - insets.getRight(this, layoutDirection),
                constraints.maxHeight - insets.getBottom(this),
            )
            val margin = 8.dp.roundToPx()
            val popup = measurables.single().measure(constraints.copy(
                minWidth = 0, minHeight = 0,
                maxWidth = safeArea.width.coerceAtLeast(0),
                maxHeight = (safeArea.height - 2 * margin).coerceAtLeast(0),
            ))
            val position = provider.calculatePosition(
                IntRect(
                    menu.anchor.left.roundToInt(), menu.anchor.top.roundToInt(),
                    menu.anchor.right.roundToInt(), menu.anchor.bottom.roundToInt(),
                ),
                safeArea, layoutDirection, IntSize(popup.width, popup.height),
                IntRect(0, margin, 0, margin), PopupPositionProvider.Align.End,
            )
            layout(constraints.maxWidth, constraints.maxHeight) { popup.place(position.x, position.y) }
        }
    }
}


@Composable
internal fun ManagerPopupMenuItems(items: List<String>, selectedIndex: Int? = null, onSelect: (Int) -> Unit) {
    ListPopupColumn {
        items.forEachIndexed { index, label ->
            DropdownImpl(
                text = managerText(label),
                optionSize = items.size,
                isSelected = index == selectedIndex,
                index = index,
                onSelectedIndexChange = onSelect,
            )
        }
    }
}

@Composable
internal fun ManagerAnchoredPopup(
    settings: ManagerSettings,
    items: List<String>,
    onSelect: (Int) -> Unit,
    selectedIndex: Int? = null,
    choiceTitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable (openMenu: () -> Unit) -> Unit,
) {
    if (LocalDemoScene.current != null) {
        if (choiceTitle != null && selectedIndex != null && selectedIndex in items.indices) {
            DemoChoice(choiceTitle, items, selectedIndex, onSelect, leading)
        } else DemoMenu(items, selectedIndex, onSelect, content)
        return
    }
    val liquid = settings.liquidGlassEnabled && !settings.solidBarEnabled
    val open = LocalOpenManagerPopupMenu.current
    val anchor = remember { arrayOf(Rect.Zero) }
    var expanded by remember(liquid) { mutableStateOf(false) }

    Box(Modifier.onGloballyPositioned { anchor[0] = it.boundsInRoot() }) {
        content {
            if (!liquid) expanded = true
            else if (!anchor[0].isEmpty) open(ManagerPopupMenu(anchor[0], items, onSelect, selectedIndex))
        }
        if (!liquid) {
            WindowListPopup(
                show = expanded,
                popupPositionProvider = ListPopupDefaults.DropdownPositionProvider,
                alignment = PopupPositionProvider.Align.End,
                onDismissRequest = { expanded = false },
            ) {
                ManagerPopupMenuItems(items, selectedIndex) { index ->
                    expanded = false
                    onSelect(index)
                }
            }
        }
    }
}
