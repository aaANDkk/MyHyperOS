package io.github.offlineglass.hook.adapters.douyin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.AppVideoBackdrop
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.navigation.FeedCollapsePage

/** All per-host Douyin navigation and page state lives with the Douyin adapter. */
internal class DouyinNavigationState(context: Context) : AppNavigationState {
    override val reserveContactHairline = true
    private val haloPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = android.graphics.Color.argb(28, 255, 255, 255)
    }
    private var haloDensity = 0f
    override fun drawPanelEdgeGlow(canvas: Canvas, path: Path, density: Float) {
        if (density != haloDensity) {
            haloDensity = density
            haloPaint.strokeWidth = 0.8f * density
            haloPaint.setShadowLayer(18f * density, 0f, 0f, android.graphics.Color.argb(45, 255, 255, 255))
        }
        // The supplied path includes both surfaces when the action is detached.
        canvas.drawPath(path, haloPaint)
    }

    private val renderer = DouyinNavigationRenderer(context)
    override fun glasmioArtworkNormal(index: Int, dark: Boolean) = renderer.normalTint(index, dark)
    override fun glasmioArtworkAccent(index: Int, dark: Boolean) = renderer.selectedTint(index, dark)
    private val pageController = DouyinPageController(context)
    private val videoSampler = DouyinVideoSampler(context, pageController::logDiagnostic)
    private var outerRecordedVideoEpoch = Int.MIN_VALUE
    private var outerRecordedBackdrop: Bitmap? = null
    private var outerRecordedWidth = 0
    private var outerRecordedHeight = 0
    private var outerRecordedSamplingBlocked = false
    private var combinedRecordedVideoEpoch = Int.MIN_VALUE
    private var combinedRecordedBackdrop: Bitmap? = null
    private var combinedRecordedNav: Bitmap? = null
    private var combinedRecordedSig = Long.MIN_VALUE
    private var combinedRecordedWidth = 0
    private var combinedRecordedHeight = 0
    private var combinedRecordedDark = false
    private var combinedRecordedBlocked = false
    private var lastForcedCompositorAt = 0L
    private var chromeRoot = java.lang.ref.WeakReference<View>(null)
    override val blocksBackdropSampling: Boolean get() = pageController.shopPageActive
    // Only pump video backdrop frames on Home (0) and Friends (1) feed tabs; Messages (3) / Me (4) / Shop stay 0Hz idle!
    override fun needsContinuousHomeFrames(selectedIndex: Int): Boolean =
        (selectedIndex == 0 || selectedIndex == 1) && !blocksBackdropSampling && !pageController.grouponPageActive
    // Pace live video backdrop re-recording to ~24Hz even during 120Hz long-press dragging, and 0Hz on static tabs.
    override fun forceLiveBackdropFrame(selectedIndex: Int): Boolean {
        if (!needsContinuousHomeFrames(selectedIndex)) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastForcedCompositorAt < 42L) return false
        lastForcedCompositorAt = now
        return true
    }
    override fun reuseCombinedIndicatorScene(surfaceActive: Boolean): Boolean = true
    override val retainsIndicatorReturnLayers: Boolean = true
    override fun combinedIndicatorSceneNeedsRecord(
        backdrop: Bitmap?, navigation: Bitmap?, signature: Long,
        width: Int, height: Int, dark: Boolean, hasDisplayList: Boolean,
    ): Boolean = !hasDisplayList ||
        combinedRecordedVideoEpoch != (videoSampler.snapshot()?.epoch ?: -1) ||
        combinedRecordedBackdrop !== backdrop ||
        combinedRecordedNav !== navigation ||
        combinedRecordedSig != signature ||
        combinedRecordedWidth != width ||
        combinedRecordedHeight != height ||
        combinedRecordedDark != dark ||
        combinedRecordedBlocked != blocksBackdropSampling
    override fun onCombinedIndicatorSceneRecorded(
        backdrop: Bitmap?, navigation: Bitmap?, signature: Long,
        width: Int, height: Int, dark: Boolean,
    ) {
        combinedRecordedVideoEpoch = videoSampler.snapshot()?.epoch ?: -1
        combinedRecordedBackdrop = backdrop
        combinedRecordedNav = navigation
        combinedRecordedSig = signature
        combinedRecordedWidth = width
        combinedRecordedHeight = height
        combinedRecordedDark = dark
        combinedRecordedBlocked = blocksBackdropSampling
    }
    override fun pauseBackdropWork(host: View): Boolean =
        (!host.isShown || host.alpha <= 0.001f) &&
            (commentSheetVisible(host.rootView) || pageController.profilePageActive() ||
                pageController.messageComposerVisible(host.rootView) || DouyinSidebarPages.isVisible(host.rootView))

    // The shared host retains its outer RenderNode while the live view scene is
    // active. Douyin's PixelCopy bitmap is painted into that node by value, so
    // a new video frame must invalidate the node even though the view tree and
    // the host's ordinary backdrop bitmap have not changed. The indicator
    // records every frame independently; without this policy only it moves.
    override fun outerBackdropNeedsRecord(
        backdrop: Bitmap?, width: Int, height: Int, hasDisplayList: Boolean,
    ): Boolean = !hasDisplayList ||
        outerRecordedVideoEpoch != (videoSampler.snapshot()?.epoch ?: -1) ||
        outerRecordedBackdrop !== backdrop ||
        outerRecordedWidth != width || outerRecordedHeight != height ||
        outerRecordedSamplingBlocked != blocksBackdropSampling

    override fun onOuterBackdropRecorded(backdrop: Bitmap?, width: Int, height: Int) {
        outerRecordedVideoEpoch = videoSampler.snapshot()?.epoch ?: -1
        outerRecordedBackdrop = backdrop
        outerRecordedWidth = width
        outerRecordedHeight = height
        outerRecordedSamplingBlocked = blocksBackdropSampling
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) = renderer.draw(canvas, frame)
    override fun logDiagnostic(message: String) = pageController.logDiagnostic(message)
    override fun requestVideoBackdrop(host: View, pageAllowed: Boolean) {
        val motionActive = (host as? GlassHostLayout)?.let { it.isPressed || it.isSelectionMotionRunning() } == true
        videoSampler.request(host, pageAllowed && !motionActive, blocksBackdropSampling || pageController.grouponPageActive)
    }
    override fun videoBackdrop(): AppVideoBackdrop? = videoSampler.snapshot()
    override fun pageAllowsNavigation(root: View?): Boolean =
        !pageController.messageComposerVisible(root) && !pageController.profilePageActive() &&
            !DouyinSidebarPages.isVisible(root) && !commentSheetVisible(root)

    private fun commentSheetVisible(root: View?): Boolean =
        root?.let(DouyinCommentLayoutHooks::visibleSheet) != null

    private var nativeFeedRowHidden = false

    override fun skipNavigationExitAnimation(root: View?): Boolean =
        pageController.messageComposerVisible(root) || commentSheetVisible(root) ||
            (nativeFeedRowHidden && pageAllowsNavigation(root))

    override fun consumeImmediateNavigationEntrance(root: View?): Boolean =
        root?.let(DouyinChatInsets::consumeImmediateEntrance) == true

    override fun drawForeground(
        canvas: Canvas,
        frame: AdapterNavigationFrame,
        selectionPath: Path,
        drawSource: () -> Unit,
    ): Boolean {
        renderer.drawForeground(canvas, frame, selectionPath, drawSource)
        return true
    }

    override fun forceNavigationBarImmersed(host: io.github.offlineglass.hook.GlassHostLayout) =
        !pageController.requiresNativeNavigationFit(host.rootView)

    override fun feedCollapsePage(host: GlassHostLayout): FeedCollapsePage? = null

    override fun feedCollapseGestureScene(): View? = null

    override fun onHostFrame(host: View) {
        val panel = host as? GlassHostLayout ?: return
        if (panel.config.enabled && !commentSheetVisible(host.rootView)) {
            pageController.updateMessageViewport(panel)
        }
    }

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        if (index != DouyinTopBar.SEARCH_INDEX || host !is GlassHostLayout ||
            !host.config.enabled || !host.config.douyinDetachedSearch) return false
        return when (host.adapterSelectedIndex) {
            0, 1 -> DouyinTopBar.openSearch(host.rootView)
            3 -> DouyinPageSearch.open(host.rootView, messages = true)
            4 -> DouyinPageSearch.open(host.rootView, messages = false) || DouyinTopBar.openSearch(host.rootView)
            else -> false
        }
    }

    override fun onHostPreDraw(
        host: View,
        source: ViewGroup?,
        selected: () -> Int,
        enabled: Boolean,
        
        density: Float,
        barHeightPx: Int,
        surfaceColor: () -> Int,
    ) {
        // Freeze homepage reservations while the native drawer owns the
        // viewport. Visibility still uses the shared animated exit/entry path.
        val root = host.rootView
        val selectedTab = selected()
        // Use the existing native row visibility signal on the feed.
        nativeFeedRowHidden = source != null && source.isAttachedToWindow &&
            source.rootView === root && !source.isShown && selectedTab == 0
        if (chromeRoot.get() !== root) {
            chromeRoot = java.lang.ref.WeakReference(root)
            (host as? GlassHostLayout)?.let(pageController::bindMessageHandoff)
            DouyinCommentLayoutHooks.markHome(root)
        }
        if (commentSheetVisible(root)) return
        if (enabled) DouyinTopBar.recoverAttachedRow(root)
        val glassHost = host as? io.github.offlineglass.hook.GlassHostLayout
        glassHost?.let(DouyinTopBar::observeBottomHost)
        // Skip heavy window-tree layout scans while the liquid glass bar is actively sliding/pressed.
        if (glassHost?.isSelectionMotionRunning() == true) return
        if (!DouyinSidebarPages.isVisible(root)) pageController.update(host, barHeightPx, selectedTab)
    }

    override fun onHostDetached() {
        nativeFeedRowHidden = false
        DouyinBottomDecorations.restore(chromeRoot.get())
        pageController.dispose()
        videoSampler.dispose()
    }
}


