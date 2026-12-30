package io.github.offlineglass.ui

import android.database.ContentObserver
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.ControlCenterArrangement
import io.github.offlineglass.config.ControlCenterBlueprint
import io.github.offlineglass.config.ControlCenterLayout
import io.github.offlineglass.config.ControlCenterMediaCardMetrics
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.hook.adapters.systemui.SystemUiGlassCurve
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt
import io.github.offlineglass.ui.ManagerMiuixText as Text

/**
 * Corner-radius-only visual editor for Control Center cards.
 * Keeps the interactive native card preview so users can tap any card group to adjust its
 * Glasmio continuous corner radius — with zero layout stretching, dragging, or stacking controls.
 */
@Composable
internal fun ControlCenterOutlineEditor(
    config: GlassConfig,
    padding: PaddingValues,
    settings: ManagerSettings,
    save: (GlassConfig) -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resolver = context.contentResolver
    val icons = remember(context, configuration) { ControlCenterIcons(context) }
    var blueprint by remember(context, configuration) { mutableStateOf(ControlCenterBlueprint.read(context)) }
    fun readCardLabels() = listOf("card:wifi", "card:cell").mapNotNull { key ->
        ControlCenterBlueprint.cardLabel(key)?.let { key to it }
    }.toMap()
    var cardLabels by remember { mutableStateOf(readCardLabels()) }
    var artworkRevision by remember { mutableIntStateOf(0) }

    DisposableEffect(resolver, configuration) {
        fun read() { blueprint = ControlCenterBlueprint.read(context) }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = read()
        }
        val labelObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                cardLabels = readCardLabels()
                artworkRevision++
            }
        }
        runCatching {
            resolver.registerContentObserver(ControlCenterBlueprint.orderUri, false, observer)
            resolver.registerContentObserver(Settings.Secure.getUriFor(ControlCenterBlueprint.TILES), false, observer)
            resolver.registerContentObserver(Settings.Secure.getUriFor(ControlCenterBlueprint.WORDLESS), false, observer)
            resolver.registerContentObserver(Settings.Secure.getUriFor(ControlCenterBlueprint.DEVICE_CONTROL), false, observer)
            resolver.registerContentObserver(ControlCenterBlueprint.cardLabelUri, false, labelObserver)
        }
        cardLabels = readCardLabels()
        artworkRevision++
        onDispose {
            resolver.unregisterContentObserver(observer)
            resolver.unregisterContentObserver(labelObserver)
        }
    }

    val nativeLayout = blueprint?.snapshot
    if (nativeLayout == null) {
        Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
            Text("当前系统的控制中心资源不可用。", style = MiuixTheme.textStyles.body1)
        }
        return
    }

    val fusionEnabled = blueprint?.fusionEnabled != false
    val arrangement = remember(nativeLayout, fusionEnabled) {
        ControlCenterArrangement(
            nativeLayout,
            hidden = if (fusionEnabled) emptySet() else setOf("fusion"),
        )
    }
    val display = remember(arrangement) { arrangement.displayLayout(alignTallControls = false) }
    val layout = remember(arrangement.board, display) {
        val height = maxOf(arrangement.board.height, display.controls.maxOfOrNull { it.y + it.height } ?: 0)
        arrangement.board.copy(height = height, controls = display.controls)
    }

    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by remember(selectedKey) { mutableStateOf<Float?>(null) }
    LaunchedEffect(fusionEnabled) {
        if (!fusionEnabled && selectedKey == "fusion") selectedKey = null
    }

    val overrides = remember(config.systemUiControlRadii) {
        ControlCenterLayout.overrides(config.systemUiControlRadii)
    }
    fun percent(control: ControlCenterLayout.Control): Float =
        control.cornerOverride(overrides) ?: 100f
    fun setGroupPercent(group: String, value: Float?) {
        val next = if (value == null) {
            config.systemUiControlRadii
                .split(';')
                .filter { it.isNotBlank() && !it.startsWith("$group=") }
                .joinToString(";")
        } else {
            ControlCenterLayout.withOverride(config.systemUiControlRadii, group, value)
        }
        save(config.copy(systemUiControlRadii = next))
    }

    val selected = layout.controls.firstOrNull { it.key == selectedKey }
    val selectedGroup = selected?.cornerGroup
    val accent = MiuixTheme.colorScheme.primary
    val onSurfaceVariant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var menuHeight by remember { mutableIntStateOf(0) }
    val insetTop = with(density) { padding.calculateTopPadding().roundToPx() }
    val systemBottom = WindowInsets.safeDrawing.getBottom(density)
    val hasOverrides = overrides.isNotEmpty()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val gap = with(density) { 16.dp.toPx() }
        val topOffset = (insetTop - arrangement.top).coerceAtLeast(0)
        val start = (width - layout.width) / 2f
        val resetBarHeight = if (hasOverrides && selected == null) with(density) { 72.dp.roundToPx() } else 0
        val menuClearance = (if (selected != null) menuHeight + gap.roundToInt() else 0) + resetBarHeight

        LaunchedEffect(selected?.key, menuHeight, layout) {
            val target = selected ?: return@LaunchedEffect
            if (menuHeight == 0) return@LaunchedEffect
            val bottom = (height - systemBottom - menuHeight - gap).coerceAtLeast(gap)
            val selectedTop = target.y + topOffset - scroll.value
            if (selectedTop + target.height + gap > bottom) {
                val to = target.y + target.height + topOffset - (bottom - gap).roundToInt()
                scroll.animateScrollTo(to.coerceIn(0, scroll.maxValue))
            }
        }

        Box(
            Modifier.fillMaxSize()
                .verticalScroll(scroll)
                .pointerInput(Unit) { detectTapGestures { selectedKey = null } },
        ) {
            Box(
                Modifier.fillMaxWidth().height(
                    with(density) {
                        (layout.height + topOffset + systemBottom + menuClearance).coerceAtLeast(1).toDp()
                    },
                ),
            ) {
                layout.controls.forEach { control ->
                    key(control.key) {
                        val isSelected = selectedGroup == control.cornerGroup
                        val value = if (isSelected) preview ?: percent(control) else percent(control)
                        val isNetworkCard = ControlCenterLayout.isNetworkCard(control.key)
                        val cardLabel = cardLabels[control.key]
                        val activeCard = cardLabel?.active ?: true
                        val tileArt = remember(control.key, artworkRevision) { ControlCenterBlueprint.tileIcon(control.key) }
                        val icon = remember(icons, control.key, activeCard, tileArt) {
                            if (control.key == "fusion") null
                            else if (isNetworkCard) icons.cardIcon(control.key, activeCard)
                            else tileArt?.let(icons::nativeTile) ?: icons.forControl(control.key)
                        }
                        val nativeTitle = remember(icons, control.key) { if (isNetworkCard) icons.cardTitle(control.key) else null }
                        val name = cardLabel?.title ?: nativeTitle ?: icon?.label ?: controlName(control.key)
                        val glyphColor = if (isSelected) accent else onSurfaceVariant
                        val radiusPx = control.radiusAt(value.coerceIn(0f, control.maxPercent))
                        val isCustom = control.cornerOverride(overrides) != null
                        val composePath = remember(control.width, control.height, radiusPx, control.slider, config.systemUiGlasmioCurve) {
                            val w = control.width.toFloat()
                            val h = control.height.toFloat()
                            val path = if (config.systemUiGlasmioCurve && radiusPx > 0f) {
                                SystemUiGlassCurve.contour(
                                    w,
                                    h,
                                    radiusPx,
                                    slider = control.slider,
                                    glasmio = true,
                                )
                            } else {
                                Path().apply {
                                    addRoundRect(0f, 0f, w, h, radiusPx, radiusPx, Path.Direction.CW)
                                }
                            }
                            path.asComposePath()
                        }

                        Box(
                            Modifier
                                .offset { IntOffset((start + control.x).roundToInt(), control.y + topOffset) }
                                .size(with(density) { control.width.toDp() }, with(density) { control.height.toDp() })
                                .semantics { contentDescription = "$name 圆角" }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Button,
                                ) { selectedKey = if (selectedKey == control.key) null else control.key },
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val fillAlpha = when {
                                    isSelected -> 0.16f
                                    isCustom -> 0.10f
                                    else -> 0.05f
                                }
                                val fillTint = if (isSelected || isCustom) accent else onSurfaceVariant
                                val strokeColor = if (isSelected) accent else onSurfaceVariant.copy(alpha = if (isCustom) 0.55f else 0.30f)
                                val strokeWidth = (if (isSelected) 2.2f else 1.2f).dp.toPx()
                                drawPath(composePath, fillTint.copy(alpha = fillAlpha))
                                drawPath(composePath, strokeColor, style = Stroke(strokeWidth))

                                if (control.key == "media") {
                                    icons.mediaCardMetrics?.let { metrics ->
                                        drawMediaPreview(
                                            metrics = metrics,
                                            radius = radiusPx,
                                            color = glyphColor.copy(alpha = 0.8f),
                                            cover = icons.mediaCoverExample,
                                            device = icons.mediaDeviceExample,
                                            glasmio = config.systemUiGlasmioCurve,
                                        )
                                    }
                                } else if (icon?.drawable != null && control.key != "fusion") {
                                    drawControlGlyph(icon.drawable, glyphColor.copy(alpha = if (isSelected) 1f else 0.78f))
                                } else if (control.key == "fusion") {
                                    drawFusionDots(glyphColor.copy(alpha = if (isSelected) 0.85f else 0.45f))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selected != null) {
            val group = selected.cornerGroup
            val title = radiusGroupTitle(group, controlName(selected.key))
            val current = preview ?: percent(selected)
            val maxPercent = selected.maxPercent.coerceAtLeast(100f)
            val hasCustom = overrides.containsKey(group)
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = with(density) { systemBottom.toDp() } + 16.dp)
                    .onSizeChanged { menuHeight = it.height },
            ) {
                ControlCenterRadiusPopup(
                    label = title,
                    hasRadius = selected.nativeRadius > 0f,
                    current = current,
                    maxPercent = maxPercent,
                    hasCustom = hasCustom,
                    onValueChange = { preview = it },
                    onValueChangeFinished = {
                        preview?.let { setGroupPercent(group, it.roundToInt().toFloat()) }
                        preview = null
                    },
                    onReset = {
                        preview = null
                        setGroupPercent(group, null)
                    },
                )
            }
        } else if (hasOverrides) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = with(density) { systemBottom.toDp() } + 16.dp),
            ) {
                TextButton(
                    text = "重置全部圆角",
                    onClick = { save(config.copy(systemUiControlRadii = "")) },
                )
            }
        }
    }
}

@Composable
private fun ControlCenterRadiusPopup(
    label: String,
    hasRadius: Boolean,
    current: Float,
    maxPercent: Float,
    hasCustom: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    onReset: () -> Unit,
) {
    val shape = remember { RoundedCornerShape(24.dp) }
    val surface = MiuixTheme.colorScheme.surfaceContainer
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .shadow(14.dp, shape, clip = false)
            .clip(shape)
            .background(surface),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
                if (hasCustom) {
                    Text(
                        "恢复默认",
                        Modifier.clickable(onClick = onReset).padding(horizontal = 6.dp, vertical = 4.dp),
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.body2,
                    )
                } else {
                    ManagerCardDescription(if (hasRadius) "原生 100%" else "原生圆角 0 px")
                }
            }
            if (hasRadius && maxPercent > 0f) {
                var showNumberInput by remember { mutableStateOf(false) }
                if (showNumberInput) {
                    SliderNumberInputDialog(
                        title = "$label · 圆角大小",
                        currentValue = current.coerceIn(0f, maxPercent),
                        range = 0f..maxPercent,
                        suffix = "%",
                        allowDecimal = false,
                        onDismiss = { showNumberInput = false },
                        onConfirm = { entered ->
                            onValueChange(entered)
                            onValueChangeFinished()
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ManagerCardDescription("圆角大小")
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                            .clickable { showNumberInput = true }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text("${current.roundToInt()}%", color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                    }
                }
                ManagerStyleSlider(
                    value = current.coerceIn(0f, maxPercent),
                    onValueChange = onValueChange,
                    onValueChangeFinished = onValueChangeFinished,
                    valueRange = 0f..maxPercent,
                )
            }
        }
    }
}

private fun DrawScope.drawControlGlyph(drawable: Drawable, color: Color) {
    val side = (minOf(size.width, size.height) * 0.42f).roundToInt().coerceAtLeast(1)
    val left = ((size.width - side) / 2f).roundToInt()
    val top = ((size.height - side) / 2f).roundToInt()
    drawIntoCanvas { canvas ->
        drawable.setBounds(left, top, left + side, top + side)
        drawable.setTint(color.toArgb())
        drawable.draw(canvas.nativeCanvas)
    }
}

private fun DrawScope.drawFusionDots(color: Color) {
    val r = (minOf(size.width, size.height) * 0.16f).coerceAtLeast(4.dp.toPx())
    val cy = size.height / 2f
    listOf(0.22f, 0.50f, 0.78f).forEach { fraction ->
        drawCircle(color.copy(alpha = color.alpha * 0.35f), r, Offset(size.width * fraction, cy))
        drawCircle(color, r, Offset(size.width * fraction, cy), style = Stroke(1.2.dp.toPx()))
    }
}

private fun DrawScope.drawMediaPreview(
    metrics: ControlCenterMediaCardMetrics,
    radius: Float,
    color: Color,
    cover: Drawable?,
    device: Drawable?,
    glasmio: Boolean,
) {
    val rtl = layoutDirection == LayoutDirection.Rtl
    val inset = metrics.coverInset.toFloat()
    val coverSize = metrics.coverSize.toFloat().coerceAtMost(minOf(size.width, size.height) - 2 * inset)
    if (coverSize <= 0f) return
    val coverStart = if (rtl) size.width - inset - coverSize else inset
    val coverRadius = metrics.coverRadius(radius, coverSize.roundToInt())
    val clip = if (glasmio && coverRadius > 0f) {
        SystemUiGlassCurve.contour(coverSize, coverSize, coverRadius, slider = true, glasmio = true)
    } else {
        Path().apply { addRoundRect(0f, 0f, coverSize, coverSize, coverRadius, coverRadius, Path.Direction.CW) }
    }
    translate(coverStart, inset) {
        val composePath = clip.asComposePath()
        drawPath(composePath, color.copy(alpha = 0.09f))
        drawPath(composePath, color.copy(alpha = 0.55f), style = Stroke(1.dp.toPx()))
    }
    clip.offset(coverStart, inset)
    val centerInset = metrics.deviceCenterInset(radius)
    val center = Offset(if (rtl) centerInset else size.width - centerInset, centerInset)
    val deviceRadius = metrics.deviceSize * 0.5f
    drawCircle(color.copy(alpha = 0.09f), deviceRadius, center)
    drawCircle(color.copy(alpha = 0.55f), (deviceRadius - 0.5.dp.toPx()).coerceAtLeast(1f), center, style = Stroke(1.dp.toPx()))
    drawIntoCanvas { canvas ->
        cover?.let {
            val left = coverStart.roundToInt()
            val side = coverSize.roundToInt()
            it.setBounds(left, metrics.coverInset, left + side, metrics.coverInset + side)
            it.setTint(color.toArgb())
            val native = canvas.nativeCanvas
            val save = native.save()
            try {
                native.clipPath(clip)
                it.draw(native)
            } finally {
                native.restoreToCount(save)
            }
        }
        device?.let {
            val left = (center.x - deviceRadius).roundToInt()
            val top = (center.y - deviceRadius).roundToInt()
            it.setBounds(left, top, left + metrics.deviceSize, top + metrics.deviceSize)
            it.setTint(color.toArgb())
            it.draw(canvas.nativeCanvas)
        }
    }
}

private fun radiusGroupTitle(group: String, fallback: String): String = when (group) {
    "radius:1x1" -> "快捷开关图标"
    "radius:1x2" -> "亮度与音量滑块"
    "radius:2x1" -> "网络卡片（无线网络 / 移动数据）"
    "radius:2x2" -> "媒体播放卡片"
    "radius:4x1" -> "融合设备中心"
    else -> fallback
}

private fun controlName(key: String): String = when (key) {
    "brightness" -> "亮度"
    "volume" -> "音量"
    "media" -> "媒体"
    "fusion" -> "融合设备中心"
    "card:wifi", "tile:wifi" -> "无线网络"
    "card:cell", "tile:cell" -> "移动数据"
    "edit" -> "编辑"
    "tile:bt" -> "蓝牙"
    "tile:flashlight" -> "手电筒"
    "tile:location", "tile:gps" -> "位置"
    "tile:hotspot" -> "热点"
    "tile:autobrightness" -> "自动亮度"
    "tile:mute" -> "静音"
    "tile:paper", "tile:papermode" -> "护眼"
    "tile:night" -> "深色模式"
    "tile:vibrate" -> "振动"
    "tile:batterysaver" -> "省电模式"
    "tile:rotation" -> "自动旋转"
    else -> key.substringAfterLast('/').removePrefix("tile:").removePrefix("card:").replace('_', ' ')
}
