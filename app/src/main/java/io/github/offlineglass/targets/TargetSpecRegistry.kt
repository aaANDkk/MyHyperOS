package io.github.offlineglass.targets

/** Stable display order for Xiaomi system targets in MyHyperOS. */
internal object TargetSpecRegistry {
    val all: List<TargetSpec> = listOfNotNull(
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI)
            io.github.offlineglass.hook.adapters.systemui.targetSpec else null,
        io.github.offlineglass.hook.adapters.mi_home.targetSpec,
        io.github.offlineglass.hook.adapters.personalassistant.targetSpec,
        io.github.offlineglass.hook.adapters.securitycenter.targetSpec,
    )

    val byKey: Map<String, TargetSpec> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        all.associateBy(TargetSpec::key)
    }
}
