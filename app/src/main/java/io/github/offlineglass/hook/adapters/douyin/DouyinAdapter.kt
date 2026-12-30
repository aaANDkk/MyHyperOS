package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec

/** Douyin 40.3.0: only root_view is an authoritative five-cell navigation row. */
internal object DouyinAdapter : TargetAdapter {
    override fun installBootstrapHooks(param: io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage.LoadPackageParam) {
        DouyinStartupCompatibility.install(param)
        if (param.processName == param.packageName) {
            DouyinTopBar.install(param.classLoader)
            DouyinCommentLayoutHooks.install(param.classLoader)
        }
    }
    private var layoutCache: io.github.offlineglass.hook.adapters.AdapterBarLayout? = null
    private var layoutWidth = 0
    private var layoutHeight = 0
    private var layoutDensity = 0f
    private var layoutAction = -1
    private var layoutMask = -1
    override fun barLayout(config: io.github.offlineglass.config.GlassConfig, width: Int, height: Int, density: Float, slots: Int): io.github.offlineglass.hook.adapters.AdapterBarLayout? {
        val search = config.douyinTopBar && config.douyinDetachedSearch
        if (slots != 5 || height <= 0 || width <= height + 12f * density) return null
        if (!search && (!config.detachedPublish || config.hiddenMask and 4 != 0)) return null
        val action = if (search) DouyinTopBar.SEARCH_INDEX else 2
        val indices = (0 until slots).filter { it != action && config.hiddenMask and (1 shl it) == 0 }
        if (indices.isEmpty()) return null
        if (layoutWidth != width || layoutHeight != height || layoutDensity != density || layoutAction != action || layoutMask != config.hiddenMask || layoutCache == null) {
            val gap = 12f * density
            val actionLeft = width - height.toFloat()
            layoutCache = io.github.offlineglass.hook.adapters.AdapterBarLayout(
                mainWidth = actionLeft - gap,
                actionLeft = actionLeft, actionSize = height.toFloat(), actionIndex = action,
                navigationIndices = indices,
                localActionOptics = true, localMainOptics = true,
            )
            layoutWidth = width; layoutHeight = height; layoutDensity = density
            layoutAction = action; layoutMask = config.hiddenMask
        }
        return layoutCache
    }
    override fun installHooks(lpparam: io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage.LoadPackageParam, spec: TargetSpec) {
        if (lpparam.processName == lpparam.packageName) {
            DouyinProfilePages.install(lpparam.classLoader)
            runCatching { DouyinListPages.install(lpparam.classLoader) }
                .onFailure { io.github.offlineglass.hook.compat.XposedBridge.log("[LiquidTab] list page lifecycle unavailable: $it") }
            DouyinSidebarPages.install(lpparam.classLoader)
            DouyinTopBar.install(lpparam.classLoader)
            DouyinDetailCommentGlass.install(lpparam.classLoader)
            DouyinLiveMaskHooks.install()
            DouyinLiveWindowInsets.install(lpparam.classLoader)
            DouyinLongPressInsets.install(lpparam.classLoader)
            DouyinSeekMaskHooks.installViewStubOnly()
            DouyinCommentLayoutHooks.install(lpparam.classLoader)
            DouyinChatInsets.installInputDiscovery(lpparam.classLoader)
        }
        DouyinPlayerTextureHooks.install(lpparam)
    }
    override val key = "douyin"
    // Dispatch first cold tap to Messages/Me immediately without waiting 500-900ms for pill settle.
    override fun isFirstVisitPage(source: ViewGroup, index: Int, slots: Int): Boolean = false
    // The two artwork passes draw only bundled icons and paths. Badges and
    // video are independent of the tab display lists.
    override val staticGlasmioArtwork = true
    override val glasmioTabLabels get() = targetSpec.entryLabels
    override fun pageFeedCollapseEnabled(config: io.github.offlineglass.config.GlassConfig): Boolean? = null
    override val acceptsVersionedStartupPreferences = true
    override fun onConfigurationReady(context: android.content.Context,
        param: io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage.LoadPackageParam) {
        DouyinPlayerTextureHooks.prepare(context)
        if (param.processName == param.packageName) {
            DouyinSplashHooks.prepare(context)
            DouyinChatInsets.install(context)
            (context as? android.app.Activity)?.window?.decorView?.let { root ->
                root.post { DouyinTopBar.recoverAttachedRow(root) }
            }
        }
    }
    override val releaseOutlineClipping = true
    override val usesShortVideoTint = true
    override fun surfaceOpacityScale(config: io.github.offlineglass.config.GlassConfig) = config.shortVideoBarOpacity
    override fun glassSurfaceFillColor(dark: Boolean, selectedIndex: Int, defaultColor: Int): Int =
        when {
            dark -> defaultColor
            selectedIndex == 0 || selectedIndex == 1 -> android.graphics.Color.argb(36, 33, 31, 38)
            else -> android.graphics.Color.TRANSPARENT
        }
    override val allowRenderNodeRefresh = true
    override val ownsNavigationFinding = true
    override val ownsNavigationDrawing = true
    override val foregroundNavigationOverSelection = true
    override val usesNavigationOpticalMix = true
    override val drawsNavigationInOptics = true
    override val persistentNavigationOpticalMix = false
    override val foregroundMaskInsetDp = 0f
    override val panelHighlightFollowsAllThemes = true
    override val requestedFrameRateMax = 60f
    // Gated per-tab in DouyinNavigationState.needsContinuousHomeFrames (0Hz on static tabs, ~24Hz on feed).
    override val continuousFramePump = false
    override val continuousFramePumpIntervalMs = 42L
    override val opticalIconBandScale = 1.5f
    override val secondaryBlurScale = 0.72f
    override val skipBackdropStableDelay = true
    // Delegated to DouyinNavigationState.forceLiveBackdropFrame (0Hz on static tabs, 24Hz paced on video)
    // so 120Hz long-press dragging never re-records the full backdrop scene every drag frame.
    override val forceCompositorFrames = false
    override val restingOpticalMix = 0.86f
    override val hasPerFrameScene = true
    override val updatesSceneDuringTapTransition = true
    override val sceneVisibilityAnimation = true
    override fun createNavigationState(context: android.content.Context): AppNavigationState =
        DouyinNavigationState(context)
    override fun createNativeChromeController() = object : io.github.offlineglass.hook.adapters.AppNativeChromeController {
        override fun update(host: View, source: ViewGroup?) {
            source ?: return
            suppressNativeBottomChrome(source)
        }
    }

    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? {
        val row = AdapterNavigationSearch.findFirst(root) { view ->
            AdapterNavigationSearch.resourceEntryName(view) == "root_view" &&
                view.isAttachedToWindow && view.visibility == View.VISIBLE &&
                view.width >= root.width * 0.9f && view.height > 0 &&
                view.childCount == 5 &&
                (0 until view.childCount).all { view.getChildAt(it).isClickable }
        }
        return row?.let { NavigationCandidate(it, 5, 1_000) }
    }

    /** Retain the native click controller but remove its full-width chrome. */
    override fun suppressNativeBottomChrome(navigation: ViewGroup) {
        DouyinBottomDecorations.suppress(navigation)
        navigation.background = null
        val rowShell = navigation.parent as? ViewGroup ?: return
        rowShell.background = null
        for (index in 0 until rowShell.childCount) {
            val child = rowShell.getChildAt(index)
            if (child !== navigation && child.width >= navigation.width * 0.8f) child.alpha = 0f
        }
        val chrome = rowShell.parent as? ViewGroup ?: return
        chrome.background = null
        for (index in 0 until chrome.childCount) {
            val child = chrome.getChildAt(index)
            if (child !== rowShell && child.width >= navigation.width * 0.8f &&
                child.height >= navigation.height * 0.8f
            ) child.alpha = 0f
        }
        (chrome.parent as? ViewGroup)?.background = null

    }
}




