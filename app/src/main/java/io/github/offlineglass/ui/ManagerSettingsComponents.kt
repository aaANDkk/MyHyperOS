package io.github.offlineglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Shared scrollable settings container with consistent horizontal insets,
 * vertical spacing, and slider-drag scroll gating.
 */
@Composable
internal fun ManagerSettingsList(
    padding: PaddingValues,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        userScrollEnabled = LocalManagerSliderGesture.current?.active != true,
        modifier = Modifier.fillMaxSize(),
        state = state,
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(if (LocalDemoScene.current != null) 20.dp else 12.dp),
        content = content,
    )
}

/** Re-reads a lightweight value whenever the manager returns to the foreground. */
@Composable
internal fun <T> rememberResumedValue(read: () -> T): T {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var value by remember { mutableStateOf(read()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                value = read()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return value
}

/** Re-reads an LSPosed scope indicator whenever the manager returns to the foreground. */
@Composable
internal fun rememberResumedScopeStatus(read: () -> String?): String? {
    return rememberResumedValue(read)
}

/** Reusable LSPosed scope status banner shared across System Settings & System Framework pages. */
@Composable
internal fun LspScopeNoticeCard(
    scopeStatus: String?,
    grantedText: String,
    absentText: String,
    unknownText: String,
    description: String,
) {
    val statusText = when (scopeStatus) {
        "granted" -> grantedText
        "absent" -> absentText
        else -> unknownText
    }
    MCard(Modifier.fillMaxWidth(), allowTilt = false) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                statusText,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                color = if (scopeStatus == "absent") ManagerColors.ErrorRed else MiuixTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                description,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
