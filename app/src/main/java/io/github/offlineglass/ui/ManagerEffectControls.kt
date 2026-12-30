package io.github.offlineglass.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleSlider as Slider
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MiuixEffectSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    hapticTriggerValue: Float? = null,
    snapToTrigger: Boolean = true,
    valueSuffix: String = "",
    detents: List<SliderDetent> = emptyList(),
    onPreview: (Float) -> Unit = {},
    valueFormatter: ((Float) -> String)? = null,
    inCard: Boolean = false,
    onChange: (Float) -> Unit,
) {
    var localValue by remember(value) { mutableFloatStateOf(value) }
    var pendingCommit by remember { mutableStateOf<Float?>(null) }
    var lastCommittedValue by remember(value) { mutableFloatStateOf(value) }
    var showNumberInput by remember { mutableStateOf(false) }
    val lastPrev = remember { mutableFloatStateOf(value) }
    val detentController = remember(detents, range, value) { SliderDetentController(detents, range, value) }

    // Keep drag frames local and cheap. Commit once on release; the inactivity
    // fallback covers MIUIX versions that occasionally omit the finish callback.
    LaunchedEffect(pendingCommit) {
        val candidate = pendingCommit ?: return@LaunchedEffect
        delay(250)
        if (pendingCommit == candidate && candidate != lastCommittedValue) {
            lastCommittedValue = candidate
            pendingCommit = null
            onChange(candidate)
        }
    }
    val view = LocalView.current
    val localizedTitle = managerText(title)
    val allowDecimal = valueSuffix.isEmpty() || valueSuffix.contains("dp", ignoreCase = true) ||
        (range.endInclusive - range.start) <= 10f
    if (showNumberInput) {
        SliderNumberInputDialog(
            title = localizedTitle.substringBefore('\n'),
            currentValue = localValue,
            range = range,
            suffix = valueSuffix,
            allowDecimal = allowDecimal,
            onDismiss = { showNumberInput = false },
            onConfirm = { entered ->
                pendingCommit = null
                localValue = entered
                lastCommittedValue = entered
                lastPrev.floatValue = entered
                onPreview(entered)
                onChange(entered)
            },
        )
    }
    ManagerSliderFrame(inCard) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    ManagerCardTitle(localizedTitle.substringBefore('\n'))
                    if ('\n' in localizedTitle) ManagerCardDescription(localizedTitle.substringAfter('\n'))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .clickable { showNumberInput = true }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        valueFormatter?.invoke(localValue)
                            ?: if (valueSuffix.isEmpty()) "%.1f".format(localValue)
                            else "${localValue.roundToInt()}$valueSuffix",
                        color = MiuixTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Slider(
                value = localValue,
                onValueChange = { newValue ->
                    if (detents.isNotEmpty()) {
                        val adjusted = detentController.move(newValue)
                        localValue = adjusted.value
                        if (adjusted.haptic) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    } else if (hapticTriggerValue != null) {
                        val crossed = (lastPrev.floatValue < hapticTriggerValue && newValue >= hapticTriggerValue) ||
                            (lastPrev.floatValue > hapticTriggerValue && newValue <= hapticTriggerValue)
                        if (crossed) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                        localValue = if (snapToTrigger && abs(newValue - hapticTriggerValue) <= 0.35f &&
                            newValue != hapticTriggerValue
                        ) hapticTriggerValue else newValue
                    } else {
                        localValue = newValue
                    }
                    pendingCommit = localValue
                    onPreview(localValue)
                    lastPrev.floatValue = newValue
                },
                onValueChangeFinished = {
                    pendingCommit = null
                    if (localValue != lastCommittedValue) {
                        lastCommittedValue = localValue
                        onChange(localValue)
                    }
                },
                valueRange = range,
                showKeyPoints = false,
                detents = detents,
            )
            SliderDetentLabels(
                detents,
                range,
                if (LocalDemoScene.current != null) DemoSliderInset else if (LocalIosStyle.current) 20f else 10f,
            )
        }
    }
}

@Composable
internal fun SliderNumberInputDialog(
    title: String,
    currentValue: Float,
    range: ClosedFloatingPointRange<Float>,
    suffix: String = "",
    allowDecimal: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit,
) {
    val initialText = remember(currentValue, allowDecimal) {
        if (allowDecimal) "%.1f".format(currentValue).removeSuffix(".0")
        else "${currentValue.roundToInt()}"
    }
    var fieldValue by remember(initialText) {
        mutableStateOf(TextFieldValue(initialText, TextRange(0, initialText.length)))
    }
    var invalid by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val minLabel = if (allowDecimal) "%.1f".format(range.start).removeSuffix(".0") else "${range.start.roundToInt()}"
    val maxLabel = if (allowDecimal) "%.1f".format(range.endInclusive).removeSuffix(".0") else "${range.endInclusive.roundToInt()}"
    val submit = {
        val parsed = fieldValue.text.trim().toFloatOrNull()
        if (parsed == null || !parsed.isFinite()) {
            invalid = true
        } else {
            val clamped = parsed.coerceIn(range.start, range.endInclusive)
            onConfirm(if (allowDecimal) clamped else clamped.roundToInt().toFloat())
            onDismiss()
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .padding(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    title,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "输入数值（范围：$minLabel ~ $maxLabel${suffix.trim()}）",
                    style = MiuixTheme.textStyles.body2,
                    color = if (invalid) ManagerColors.ErrorRed else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surface)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = fieldValue,
                            onValueChange = { next ->
                                val filtered = next.text.filter { ch ->
                                    ch.isDigit() || (allowDecimal && ch == '.') || (range.start < 0f && ch == '-')
                                }
                                fieldValue = if (filtered == next.text) next else next.copy(text = filtered)
                                invalid = false
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (allowDecimal) KeyboardType.Decimal else KeyboardType.Number,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.weight(1f).focusRequester(focusRequester),
                        )
                        if (suffix.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                suffix.trim(),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "确定",
                        onClick = submit,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
