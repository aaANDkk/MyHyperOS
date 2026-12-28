package io.github.offlineglass.ui

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.hook.applockr.AppLockRConfig
import io.github.offlineglass.hook.applockr.AppLockRPrefs
import io.github.offlineglass.hook.applockr.AppLockRSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as MSwitchPreference

internal const val SYSTEM_FRAMEWORK_ROUTE = "system/framework"
internal const val APPLOCKR_ROUTE = "system/framework/applockr"
internal const val APPLOCKR_GITHUB_URL = "https://github.com/1812z/APPLock-R"

private data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

@Composable
internal fun rememberAppLockRPrefs(): Pair<AppLockRPrefs, (AppLockRPrefs) -> Unit> {
    val context = LocalContext.current
    var prefs by remember { mutableStateOf(AppLockRSettingsStore.load(context)) }
    val save: (AppLockRPrefs) -> Unit = { next ->
        prefs = next
        AppLockRSettingsStore.save(context, next)
    }
    return prefs to save
}

@Composable
internal fun SystemFrameworkSettingsPage(
    padding: PaddingValues,
    onOpenAppLockR: () -> Unit,
) {
    val (prefs, save) = rememberAppLockRPrefs()
    val scopeStatus = remember { ModernSettingsBridge.systemFrameworkScopeStatus() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "sysfw_scope_notice") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val statusText = when (scopeStatus) {
                        "granted" -> "系统框架作用域：已勾选"
                        "absent" -> "系统框架作用域：未勾选（请前往 LSPosed 勾选「系统框架」）"
                        else -> "使用提示：需在 LSPosed 中勾选「系统框架」"
                    }
                    Text(
                        statusText,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = if (scopeStatus == "absent") Color(0xFFD93025) else MiuixTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "首次勾选「系统框架」后需重启设备生效；以下功能均采用轻量钩子，关闭时直接放行原生逻辑。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        item(key = "sysfw_applockr_entry") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                ManagerArrowPreference(
                    title = "后台保活 (APPLock-R)",
                    summary = if (prefs.enabled) "已开启 · 已选 ${prefs.protectedPackages.size} 个应用" else "未开启 · 防止最近任务划卡与一键清理",
                    endActions = {
                        ManagerStyleSwitch(
                            checked = prefs.enabled,
                            onCheckedChange = { save(prefs.copy(enabled = it)) },
                        )
                    },
                    onClick = onOpenAppLockR,
                )
            }
        }
        item(key = "sysfw_theme_crack") {
            SystemFrameworkThemeCrackCard()
        }
    }
}

@Composable
internal fun AppLockRSettingsPage(padding: PaddingValues) {
    val context = LocalContext.current
    val (prefs, save) = rememberAppLockRPrefs()
    var query by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val scopeStatus = remember { ModernSettingsBridge.systemFrameworkScopeStatus() }

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            runCatching {
                pm.getInstalledApplications(0)
                    .asSequence()
                    .filter { it.packageName != context.packageName }
                    .map { info ->
                        val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: info.packageName
                        InstalledAppItem(info.packageName, label, isSys)
                    }
                    .sortedBy { it.label.lowercase() }
                    .toList()
            }.getOrDefault(emptyList())
        }
        installedApps = list
        loading = false
    }

    val filteredApps = remember(installedApps, query, showSystemApps, prefs.protectedPackages) {
        val q = query.trim()
        installedApps
            .filter { item ->
                (showSystemApps || !item.isSystem || item.packageName in prefs.protectedPackages) &&
                    (q.isEmpty() || item.label.contains(q, ignoreCase = true) ||
                        item.packageName.contains(q, ignoreCase = true))
            }
            .sortedWith(
                compareByDescending<InstalledAppItem> { it.packageName in prefs.protectedPackages }
                    .thenBy { it.label.lowercase() },
            )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 4.dp,
            bottom = padding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "applockr_scope_notice") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val statusText = when (scopeStatus) {
                        "granted" -> "系统框架作用域：已勾选"
                        "absent" -> "系统框架作用域：未勾选（请前往 LSPosed 勾选「系统框架」）"
                        else -> "使用提示：需在 LSPosed 中勾选「系统框架」"
                    }
                    Text(
                        statusText,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = if (scopeStatus == "absent") Color(0xFFD93025) else MiuixTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "仅在系统框架中轻量拦截 ProcessCleanerBase#killOnce，关闭或非清理场景零开销。首次勾选「系统框架」后需重启设备生效；修改下方应用名单实时生效，无需重启。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        item(key = "applockr_switches") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    MSwitchPreference(
                        title = "启用后台保活 (APPLock-R)",
                        summary = "阻止系统在最近任务清理时杀死受保护的应用进程",
                        checked = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(enabled = it)) },
                    )
                    MSwitchPreference(
                        title = "拦截上划卡片清理",
                        summary = "在最近任务上划卡片（SwipeUpClean）时保留受保护应用",
                        checked = prefs.blockSwipeClean,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(blockSwipeClean = it)) },
                    )
                    MSwitchPreference(
                        title = "拦截一键清理",
                        summary = "点击最近任务底部一键清理按钮时保留受保护应用",
                        checked = prefs.blockOneKeyClean,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(blockOneKeyClean = it)) },
                    )
                    MSwitchPreference(
                        title = "黑名单模式（反转名单）",
                        summary = if (prefs.cleanMode == AppLockRConfig.CLEAN_MODE_BLACKLIST) {
                            "当前：黑名单模式 — 仅允许清理勾选的应用，其余全部保活"
                        } else {
                            "当前：白名单模式（推荐）— 仅保活下方勾选的应用"
                        },
                        checked = prefs.cleanMode == AppLockRConfig.CLEAN_MODE_BLACKLIST,
                        enabled = prefs.enabled,
                        onCheckedChange = { isBlacklist ->
                            save(
                                prefs.copy(
                                    cleanMode = if (isBlacklist) AppLockRConfig.CLEAN_MODE_BLACKLIST
                                    else AppLockRConfig.CLEAN_MODE_WHITELIST,
                                ),
                            )
                        },
                    )
                }
            }
        }

        item(key = "applockr_list_header") {
            val modeLabel = if (prefs.cleanMode == AppLockRConfig.CLEAN_MODE_BLACKLIST) "黑名单" else "白名单"
            HmSectionTitle(title = "${modeLabel}应用列表（已选 ${prefs.protectedPackages.size} 个）")
        }

        item(key = "applockr_search_and_filter") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.width(10.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 15.sp,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (query.isEmpty()) {
                                    Text(
                                        "搜索应用名称或包名",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                inner()
                            },
                        )
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                    MSwitchPreference(
                        title = "显示系统应用",
                        summary = "默认仅显示用户安装的应用与已选应用",
                        checked = showSystemApps,
                        onCheckedChange = { showSystemApps = it },
                    )
                }
            }
        }

        if (loading) {
            item(key = "applockr_loading") {
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    Text(
                        "正在读取已安装应用列表…",
                        modifier = Modifier.padding(16.dp),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        } else {
            items(filteredApps, key = { "alr_" + it.packageName }) { app ->
                val checked = app.packageName in prefs.protectedPackages
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    MSwitchPreference(
                        title = app.label,
                        summary = app.packageName,
                        startAction = {
                            AppIcon(app.packageName, app.label, Modifier.padding(end = 8.dp))
                        },
                        checked = checked,
                        onCheckedChange = { add ->
                            val next = prefs.protectedPackages.toMutableSet()
                            if (add) next.add(app.packageName) else next.remove(app.packageName)
                            save(prefs.copy(protectedPackages = next))
                        },
                    )
                }
            }
        }
    }
}
