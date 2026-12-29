package io.github.offlineglass.ui

import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.targets.XiaomiSystemTargets

/** Exposes Xiaomi system targets and LiquidTab third-party adapters cleanly in MyHyperOS. */
internal object HyperOsApps {
    const val route = "hyperos"
    private const val launcher = XiaomiSystemTargets.LAUNCHER_PACKAGE
    val systemPackages = listOf(
        "com.android.systemui",
        "com.miui.securitycenter",
    )
    val liquidTabThirdPartyPackages = listOf(
        "com.google.android.youtube",
        "com.taobao.idlefish",
        "com.sankuai.meituan",
        "com.sankuai.meituan.takeoutnew",
        "com.tencent.mm",
        "com.ss.android.ugc.aweme",
        "tv.danmaku.bili",
        "com.taobao.taobao",
        "com.jingdong.app.mall",
        "com.xunmeng.pinduoduo",
        "com.cainiao.wireless",
        "com.autonavi.minimap",
        "com.tencent.qqmusic",
        "com.spotify.music",
        "com.xiaomi.smarthome",
        "com.mi.health",
        "com.xiaomi.vipaccount",
        "com.xiaomi.market",
    )
    private val entry = TargetSpec(route, route, "HyperOS", AdapterSource.DEDICATED)

    val systemMembers by lazy {
        systemPackages.mapNotNull { pkg -> AppCatalog.uiTargets.firstOrNull { it.packageName == pkg } }
    }
    val liquidTabMembers by lazy {
        liquidTabThirdPartyPackages.mapNotNull { pkg -> AppCatalog.uiTargets.firstOrNull { it.packageName == pkg } }
    }
    val members by lazy { systemMembers + liquidTabMembers }

    fun isVisible(installedPackages: Set<String>): Boolean = launcher in installedPackages

    fun targetForRoute(detailRoute: String): TargetSpec? {
        if (detailRoute == route) return entry
        if (detailRoute == SYSTEM_FRAMEWORK_ROUTE) return TargetSpec(SYSTEM_FRAMEWORK_ROUTE, "android", "系统框架", AdapterSource.DEDICATED)
        if (detailRoute == SYSTEM_SETTINGS_ROUTE) return TargetSpec(SYSTEM_SETTINGS_ROUTE, "com.android.settings", "系统设置", AdapterSource.DEDICATED)
        if (detailRoute == APPLOCKR_ROUTE) return TargetSpec(APPLOCKR_ROUTE, "android", "后台保活 (APPLock-R)", AdapterSource.DEDICATED)
        if (detailRoute == HM_COMMON_ROUTE) return TargetSpec(HM_COMMON_ROUTE, HM_COMMON_ROUTE, "底栏通用设置", AdapterSource.DEDICATED)
        if (detailRoute.startsWith(HM_ROUTE_PREFIX)) {
            val hmPkg = detailRoute.removePrefix(HM_ROUTE_PREFIX)
            val hm = hmEntryFor(hmPkg) ?: return null
            return TargetSpec(detailRoute, hm.packageName, hm.displayName, AdapterSource.DEDICATED)
        }
        if (detailRoute.startsWith(HC_ROUTE_PREFIX)) {
            val hcPkg = detailRoute.removePrefix(HC_ROUTE_PREFIX)
            val hc = hcEntryFor(hcPkg) ?: return null
            return TargetSpec(detailRoute, hc.packageName, hc.displayName, AdapterSource.DEDICATED)
        }
        return AppCatalog.uiTargets.firstOrNull { it.key == detailRoute.substringBefore('/') }
    }

    fun listTargets(settings: ManagerSettings, query: String, insideHyperOs: Boolean): List<TargetSpec> {
        val source = if (insideHyperOs) systemMembers else members
        return source.filter {
            query.isBlank() || it.displayName.contains(query, true) ||
                ManagerTranslations.translate(it.displayName, settings.language).contains(query, true) ||
                it.packageName.contains(query, true)
        }
    }

    fun isEnabled(target: TargetSpec, settings: ManagerSettings): Boolean =
        if (target == entry) members.any { settings.appEnabled[it.packageName] != false }
        else settings.appEnabled[target.packageName] != false

    fun setEnabled(target: TargetSpec, enabled: Boolean, settings: ManagerSettings, actions: UiActions) {
        if (target != entry) {
            actions.setAppEnabled(target.packageName, enabled)
            return
        }
        members.forEach { member ->
            if (isEnabled(member, settings) != enabled) actions.setAppEnabled(member.packageName, enabled)
        }
    }
}
