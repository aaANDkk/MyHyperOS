package io.github.offlineglass.targets

/** Stable display order for Xiaomi system targets and LiquidTab third-party adapters in MyHyperOS. */
internal object TargetSpecRegistry {
    val all: List<TargetSpec> = listOfNotNull(
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI)
            io.github.offlineglass.hook.adapters.systemui.targetSpec else null,
        io.github.offlineglass.hook.adapters.mi_home.targetSpec,
        io.github.offlineglass.hook.adapters.securitycenter.targetSpec,
        io.github.offlineglass.hook.adapters.youtube.targetSpec,
        io.github.offlineglass.hook.adapters.xianyu.targetSpec,
        io.github.offlineglass.hook.adapters.meituan_main.targetSpec,
        io.github.offlineglass.hook.adapters.meituan.targetSpec,
        io.github.offlineglass.hook.adapters.wechat.targetSpec,
        io.github.offlineglass.hook.adapters.douyin.targetSpec,
        io.github.offlineglass.hook.adapters.bilibili.targetSpec,
        io.github.offlineglass.hook.adapters.taobao.targetSpec,
        io.github.offlineglass.hook.adapters.jd.targetSpec,
        io.github.offlineglass.hook.adapters.pdd.targetSpec,
        io.github.offlineglass.hook.adapters.cainiao.targetSpec,
        io.github.offlineglass.hook.adapters.amap.targetSpec,
        io.github.offlineglass.hook.adapters.qqmusic.targetSpec,
        io.github.offlineglass.hook.adapters.spotify.targetSpec,
        io.github.offlineglass.hook.adapters.mihome.targetSpec,
        io.github.offlineglass.hook.adapters.mi_health.targetSpec,
        io.github.offlineglass.hook.adapters.mi_community.targetSpec,
        io.github.offlineglass.hook.adapters.mi_market.targetSpec,
    )

    val byKey: Map<String, TargetSpec> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        all.associateBy(TargetSpec::key)
    }
}
