package io.github.offlineglass.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.hook.notifyicon.AnipIconEntry
import io.github.offlineglass.hook.notifyicon.AnipRuleRepository
import io.github.offlineglass.hook.notifyicon.NotifyIconConfig
import io.github.offlineglass.hook.notifyicon.NotifyIconPrefs
import io.github.offlineglass.hook.notifyicon.NotifyIconSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as MSwitchPreference

@Composable
internal fun rememberNotifyIconPrefs(): Pair<NotifyIconPrefs, (NotifyIconPrefs) -> Unit> {
    val context = LocalContext.current
    var prefs by remember { mutableStateOf(NotifyIconSettingsStore.load(context)) }
    val save: (NotifyIconPrefs) -> Unit = { next ->
        prefs = next
        NotifyIconSettingsStore.save(context, next)
    }
    return prefs to save
}

@Composable
internal fun StatusBarNotifyIconPage(
    padding: PaddingValues,
    onOpenRules: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (prefs, save) = rememberNotifyIconPrefs()
    val scopeStatus = rememberResumedScopeStatus { ModernSettingsBridge.systemUiScopeStatus() }
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            AnipRuleRepository.loadFromLocal(context)
        }
    }

    fun triggerSync(force: Boolean) {
        if (syncing) return
        syncing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                AnipRuleRepository.syncFromCloud(context, prefs.syncSource, force = force)
            }
            syncing = false
            save(NotifyIconSettingsStore.load(context))
            Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
        }
    }

    val syncTimeText = remember(prefs.lastSyncTime) {
        if (prefs.lastSyncTime <= 0L) "尚未同步"
        else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(prefs.lastSyncTime))
    }

    ManagerSettingsList(padding) {
        item(key = "notify_icon_scope") {
            LspScopeNoticeCard(
                scopeStatus = scopeStatus,
                grantedText = "系统界面作用域：已勾选",
                absentText = "系统界面作用域：未勾选（请前往 LSPosed 勾选「系统界面」）",
                unknownText = "使用提示：需在 LSPosed 中勾选「系统界面（com.android.systemui）」",
                description = "纯净移植自 MIUINativeNotifyIcon（AGPL-3.0）：仅修改状态栏通知图标与媒体角标，不注入任何通知中心卡片布局，彻底避免通知中心显示错乱。",
            )
        }

        item(key = "notify_icon_master") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    MSwitchPreference(
                        title = "通知图标状态栏优化",
                        summary = "还原原生单色状态栏小图标；关闭时直接放行系统原生逻辑",
                        checked = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(enabled = it)) },
                    )
                    MSwitchPreference(
                        title = "图标反色使用系统方案",
                        summary = "使用系统 ContrastColorUtil 判断灰度图标，关闭则使用模块内置像素算法",
                        checked = prefs.useSystemInversion,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(useSystemInversion = it)) },
                    )
                    MSwitchPreference(
                        title = "系统摘要图标",
                        summary = "同应用通知组内存在不同子图标时，状态栏显示 Android 原生摘要图标",
                        checked = prefs.groupSummaryIcon,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(groupSummaryIcon = it)) },
                    )
                    MSwitchPreference(
                        title = "媒体通知图标",
                        summary = "仅美化媒体卡片、超级岛媒体卡与控制中心展开媒体面板的应用小角标，不影响普通通知中心",
                        checked = prefs.mediaNotifyIcon,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(mediaNotifyIcon = it)) },
                    )
                }
            }
        }

        item(key = "notify_icon_count_header") { HmSectionTitle("状态栏图标个数限制") }
        item(key = "notify_icon_count") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                MSwitchPreference(
                    title = "解锁状态栏图标个数限制",
                    summary = "突破 HyperOS 状态栏默认最多 3 个通知图标的限制",
                    checked = prefs.unlockIconCount,
                    enabled = prefs.enabled,
                    onCheckedChange = { save(prefs.copy(unlockIconCount = it)) },
                )
            }
        }
        if (prefs.enabled && prefs.unlockIconCount) {
            item(key = "notify_icon_count_slider") {
                ManagerSliderGroup {
                    MiuixEffectSlider(
                        "最大显示图标数",
                        prefs.maxIconCount.toFloat(),
                        0f..20f,
                        detents = listOf(SliderDetent(3f, "3"), SliderDetent(5f, "5"), SliderDetent(10f, "10")),
                        valueSuffix = " 个",
                    ) {
                        save(prefs.copy(maxIconCount = it.toInt().coerceIn(0, 20)))
                    }
                }
            }
        }

        item(key = "notify_icon_alpha_header") { HmSectionTitle("通知图标透明度") }
        item(key = "notify_icon_alpha_sliders") {
            ManagerSliderGroup {
                MiuixEffectSlider(
                    "深色图标透明度（浅色状态栏）",
                    prefs.darkIconAlpha.toFloat(),
                    0f..100f,
                    detents = listOf(SliderDetent(95f, "95%"), SliderDetent(100f, "100%")),
                    valueSuffix = "%",
                ) {
                    save(prefs.copy(darkIconAlpha = it.toInt().coerceIn(0, 100)))
                }
                MiuixEffectSlider(
                    "浅色图标透明度（深色状态栏）",
                    prefs.lightIconAlpha.toFloat(),
                    0f..100f,
                    detents = listOf(SliderDetent(95f, "95%"), SliderDetent(100f, "100%")),
                    valueSuffix = "%",
                ) {
                    save(prefs.copy(lightIconAlpha = it.toInt().coerceIn(0, 100)))
                }
            }
        }

        item(key = "notify_icon_rules_header") { HmSectionTitle("图标优化名单（ANIP）与自动更新") }
        item(key = "notify_icon_rules_card") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    MSwitchPreference(
                        title = "启用图标优化名单",
                        summary = "使用 ANIP 社区维护的规范单色图标替换彩色/不规范状态栏小图标",
                        checked = prefs.iconRuleFix,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(iconRuleFix = it)) },
                    )
                    MSwitchPreference(
                        title = "未收录图标使用占位符",
                        summary = "当应用未在 ANIP 优化名单中且提供彩色图标时，使用单色消息占位图标替代",
                        checked = prefs.usePlaceholder,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(usePlaceholder = it)) },
                    )
                    MSwitchPreference(
                        title = "自动更新优化名单",
                        summary = "每 24 小时打开管理器时自动从云端检查并同步最新 ANIP 规则包",
                        checked = prefs.autoUpdateRules,
                        enabled = prefs.enabled && prefs.iconRuleFix,
                        onCheckedChange = { save(prefs.copy(autoUpdateRules = it)) },
                    )
                    SyncSourceSelector(
                        selected = prefs.syncSource,
                        onSelect = { source ->
                            if (source != prefs.syncSource) save(prefs.copy(syncSource = source))
                        },
                    )
                    ArrowPreference(
                        title = if (syncing) "正在同步 ANIP 名单…" else "立即更新优化名单",
                        summary = if (prefs.lastRuleCount > 0) {
                            "已收录 ${prefs.lastRuleCount} 项（${prefs.lastRuleTag.ifEmpty { "本地" }}）· 上次同步：$syncTimeText"
                        } else {
                            "尚未下载规则包 · 点击从所选线路拉取最新 ANIP 规则"
                        },
                        onClick = { triggerSync(force = false) },
                    )
                    ArrowPreference(
                        title = "管理图标优化名单",
                        summary = "按应用单独开关规则或切换「强制覆盖原生单色图标」",
                        onClick = onOpenRules,
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncSourceSelector(
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val options = listOf(
        NotifyIconConfig.SYNC_PROXY_1 to "代理线路一",
        NotifyIconConfig.SYNC_PROXY_2 to "代理线路二",
        NotifyIconConfig.SYNC_DIRECT to "GitHub 直连",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "名单同步线路",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (id, label) ->
                val active = selected == id
                val bg = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surfaceContainer
                val fg = if (active) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bg)
                        .clickable { onSelect(id) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = fg,
                    )
                }
            }
        }
    }
}

@Composable
internal fun StatusBarNotifyIconRulesPage(padding: PaddingValues) {
    val context = LocalContext.current
    val (prefs, save) = rememberNotifyIconPrefs()
    var query by remember { mutableStateOf("") }
    var onlyInstalled by remember { mutableStateOf(true) }
    var entries by remember { mutableStateOf<List<AnipIconEntry>>(emptyList()) }
    var installedSet by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            if (AnipRuleRepository.allEntries().isEmpty()) {
                AnipRuleRepository.loadFromLocal(context)
            }
            val pm = context.packageManager
            val installed = runCatching {
                buildSet {
                    pm.getInstalledApplications(0).forEach { appInfo ->
                        add(appInfo.packageName)
                        AnipRuleRepository.stripBuildVariantSuffix(appInfo.packageName)?.let(::add)
                    }
                }
            }.getOrDefault(emptySet())
            val all = AnipRuleRepository.allEntries().sortedWith(
                compareByDescending<AnipIconEntry> { it.packageName in installed }
                    .thenBy { it.label.lowercase() },
            )
            entries = all
            installedSet = installed
            loading = false
        }
    }

    val filtered = remember(entries, query, onlyInstalled, installedSet) {
        val q = query.trim()
        entries.filter { e ->
            (!onlyInstalled || e.packageName in installedSet) &&
                (q.isEmpty() || e.label.contains(q, true) || e.packageName.contains(q, true))
        }
    }

    ManagerSettingsList(padding) {
        item(key = "rules_search") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = "搜索",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (query.isEmpty()) {
                                    Text(
                                        "搜索应用名或包名（共 ${entries.size} 项规则）",
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        fontSize = 14.sp,
                                    )
                                }
                                inner()
                            },
                        )
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "清除")
                            }
                        }
                    }
                    MSwitchPreference(
                        title = "仅显示已安装应用",
                        summary = "开启后只列出当前设备已安装且被 ANIP 收录的应用",
                        checked = onlyInstalled,
                        onCheckedChange = { onlyInstalled = it },
                    )
                }
            }
        }

        if (loading) {
            item(key = "rules_loading") {
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    Text(
                        "正在读取本地 ANIP 规则名单…",
                        modifier = Modifier.padding(16.dp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = 13.sp,
                    )
                }
            }
        } else if (entries.isEmpty()) {
            item(key = "rules_empty") {
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    Text(
                        "本地尚未下载 ANIP 规则包，请返回上一页点击「立即更新优化名单」。",
                        modifier = Modifier.padding(16.dp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = 13.sp,
                    )
                }
            }
        } else if (filtered.isEmpty()) {
            item(key = "rules_no_match") {
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    Text(
                        "没有匹配的应用规则",
                        modifier = Modifier.padding(16.dp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            items(filtered, key = { it.packageName }) { entry ->
                val enabled = prefs.isPackageRuleEnabled(entry.packageName)
                val overlay = prefs.isPackageOverlay(entry.packageName, entry.defaultOverlay)
                MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                    Column {
                        MSwitchPreference(
                            title = entry.label,
                            summary = entry.packageName,
                            checked = enabled,
                            onCheckedChange = { on ->
                                val nextDisabled = prefs.disabledPackages.toMutableSet()
                                if (on) nextDisabled.remove(entry.packageName)
                                else nextDisabled.add(entry.packageName)
                                save(prefs.copy(disabledPackages = nextDisabled))
                            },
                        )
                        if (enabled) {
                            MSwitchPreference(
                                title = "强制覆盖原生单色图标",
                                summary = if (entry.defaultOverlay) "默认开启：即使应用提供单色图标也替换为 ANIP 图标"
                                else "默认关闭：仅当应用图标为彩色时替换",
                                checked = overlay,
                                onCheckedChange = { desired ->
                                    val nextOverlay = prefs.overlayPackages.toMutableSet()
                                    if (desired != entry.defaultOverlay) nextOverlay.add(entry.packageName)
                                    else nextOverlay.remove(entry.packageName)
                                    save(prefs.copy(overlayPackages = nextOverlay))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
