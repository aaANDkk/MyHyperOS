package io.github.offlineglass.hook.adapters.douyin

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.topbar.TopBarMaterialPolicy
import io.github.offlineglass.hook.topbar.TopBarRole
import io.github.offlineglass.hook.topbar.TopBarChannelHost
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Layout reference: xzdw01/DouYinLiquidTab v1.7.4 (GPL-3.0).
 * Independent implementation on LiquidTab's existing accessory renderer.
 * Native 40.8.0 classes were verified from classes40.dex, not copied resource IDs.
 * This controller never writes page height, video geometry or bottom-control margins.
 */
internal object DouyinTopBar {
    const val SEARCH_INDEX = 5
    private val bottomHosts = WeakHashMap<View, WeakReference<GlassHostLayout>>()
    fun observeBottomHost(host: GlassHostLayout) {
        val root = host.rootView
        if (bottomHosts[root]?.get() !== host) bottomHosts[root] = WeakReference(host)
    }
    private fun searchSession(root: View): Session? =
        sessions.values.asSequence().mapNotNull { it.get() }
            .singleOrNull { it.row.rootView === root && it.canOpenSearch() }

    fun openSearch(root: View): Boolean = searchSession(root)?.openNativeSearch() == true
    private val main = Handler(Looper.getMainLooper())
    private val observed = WeakHashMap<View, Boolean>()
    private val recoveryAt = WeakHashMap<View, Long>()
    private var installed = false
    private val sessions = WeakHashMap<View, WeakReference<Session>>()
    private val guardedPagers = WeakHashMap<View, WeakReference<Session>>()
    private val hookedPagerClasses = java.util.Collections.synchronizedSet(HashSet<String>())
    private class PagerTouchState {
        var downX = 0f
        var downY = 0f
        var blocked = false
        var allowed = false
        var pendingJumpPos = -1
    }
    private val pagerTouchStates = WeakHashMap<View, PagerTouchState>()

    private fun hookPagerClassHierarchy(pager: View) {
        var type: Class<*>? = pager.javaClass
        while (type != null && type != ViewGroup::class.java && type != View::class.java && type != Any::class.java) {
            val name = type.name
            if (hookedPagerClasses.add(name)) {
                runCatching {
                    val redirectHook = object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val view = param.thisObject as? View ?: return
                            val session = guardedPagers[view]?.get() ?: return
                            if (param.args.isEmpty() || param.args[0] !is Int) return
                            val requested = param.args[0] as Int
                            val redirected = session.redirectPagerTarget(requested)
                            if (redirected != requested) {
                                param.args[0] = redirected
                                // Disable smoothScroll when skipping over hidden pages so intermediate videos never flash.
                                if (param.args.size >= 2 && param.args[1] is Boolean) param.args[1] = false
                            }
                        }
                    }
                    if (type.declaredMethods.any { it.name == "setCurrentItemInternal" }) {
                        XposedBridge.hookAllMethods(type, "setCurrentItemInternal", redirectHook)
                    }
                    if (type.declaredMethods.any { it.name == "setCurrentItem" }) {
                        XposedBridge.hookAllMethods(type, "setCurrentItem", redirectHook)
                    }
                    val touchHook = object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val view = param.thisObject as? View ?: return
                            val session = guardedPagers[view]?.get() ?: return
                            val ev = param.args.firstOrNull() as? MotionEvent ?: return
                            if (session.shouldBlockPagerTouch(view, ev)) {
                                param.result = false
                            }
                        }
                    }
                    if (type.declaredMethods.any { it.name == "onInterceptTouchEvent" }) {
                        XposedBridge.hookAllMethods(type, "onInterceptTouchEvent", touchHook)
                    }
                    if (type.declaredMethods.any { it.name == "onTouchEvent" }) {
                        XposedBridge.hookAllMethods(type, "onTouchEvent", touchHook)
                    }
                }
            }
            type = type.superclass
        }
    }

    fun install(loader: ClassLoader) {
        if (installed) return
        runCatching {
            val type = Class.forName("com.ss.android.ugc.aweme.homepage.tab.top.ui.titlebar.MainTitleBar", false, loader)
            // Constructor chaining may report the same row twice. Observe it once;
            // attach, rather than a timer, owns reconstruction and reattachment.
            XposedBridge.hookAllConstructors(type, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val row = param.thisObject as? ViewGroup ?: return
                    observe(row)
                }
            })
            installed = true
        }.onFailure { android.util.Log.w("OfflineGlassDouyin", "top bar binding unavailable; native retained", it) }
    }

    private fun observe(row: ViewGroup) {
        if (observed.put(row, true) != true) {
            row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { row.post { attach(row) } }
                override fun onViewDetachedFromWindow(v: View) {
                    sessions.remove(row)?.get()?.stop()
                }
            })
        }
        if (row.isAttachedToWindow) row.post { attach(row) }
    }

    fun recoverAttachedRow(root: View) {
        val now = SystemClock.uptimeMillis()
        if (now - (recoveryAt[root] ?: -2_000L) < 2_000L) return
        recoveryAt[root] = now
        if (sessions.keys.any { it.rootView === root && it.isAttachedToWindow }) return
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(root to 0)
        val rows = ArrayList<ViewGroup>(2)
        var remaining = 240
        while (queue.isNotEmpty() && remaining-- > 0) {
            val (view, depth) = queue.removeFirst()
            if (view !is ViewGroup || !view.isShown || view is AdapterOwnedOverlay) continue
            if (view.javaClass.name == "com.ss.android.ugc.aweme.homepage.tab.top.ui.titlebar.MainTitleBar") {
                rows.add(view)
                continue
            }
            if (depth >= 16 || view.width == 0 || view.height == 0) continue
            val location = IntArray(2).also(view::getLocationInWindow)
            if (location[1] > root.height / 3) continue
            for (index in 0 until view.childCount) queue.add(view.getChildAt(index) to (depth + 1))
        }
        if (queue.isEmpty()) rows.singleOrNull()?.let(::observe)
    }

    private fun attach(row: ViewGroup) {
        if (!row.isAttachedToWindow || sessions[row]?.get() != null) return
        var context: Context = row.context
        repeat(12) {
            if (context is Activity) return@repeat
            context = (context as? ContextWrapper)?.baseContext ?: return
        }
        val activity = context as? Activity ?: return
        val content = activity.findViewById<View>(android.R.id.content) as? FrameLayout ?: return
        DouyinCommentLayoutHooks.markHome(row.rootView)
        if (HookConfigReader.startupSnapshot(row.context.packageName)?.enabled != true) return
        Session(row, content).also { sessions[row] = WeakReference(it); it.start() }
    }

    private class Overlay(context: Context) : FrameLayout(context), AdapterOwnedOverlay
    private data class Tab(val cell: View, val text: TextView, val id: String, val nativePosition: Int = -1)
    private data class Input(val clickable: Boolean, val longClickable: Boolean, val focusable: Boolean)

    private class Session(val row: ViewGroup, val content: FrameLayout) : ViewTreeObserver.OnPreDrawListener {
        val overlay = Overlay(row.context).apply { clipChildren = false; clipToPadding = false }
        private val inputs = WeakHashMap<View, Input>()
        private val originalAlpha = row.alpha
        private val originalAccessibility = row.importantForAccessibility
        private val tabs = ArrayList<Tab>()
        private var fixedTabs = emptyList<Tab>()
        private var shown = emptyList<Tab>()
        private var projectedTab: Tab? = null
        private var channelTitles = emptyList<String?>()
        private val motion = DouyinTopTabMotion()
        private var visual = motion.frame(0L)
        private val captions = HashMap<String, String>()
        private var binding: DouyinTopBarBinding? = null
        private var bindingReady = false
        var hideTopSearch = false
            private set
        private var lastError: String? = null
        private var lastBindingReport: String? = null
        private var bindingReports = 0
        private var touchX = Float.NaN
        private val channelMeasure = io.github.offlineglass.hook.topbar.TopBarTabMeasure()
        private var channelSizing: io.github.offlineglass.hook.topbar.TopBarTabLayout? = null
        private var touchAt = 0L
        private var touching = false
        private var selected: Tab? = null
        private var displaySelected: Tab? = null
        private var left: View? = null
        private var right: View? = null
        private val hosts = ArrayList<GlassHostLayout>()
        private var suppressed = false
        private var stopped = false
        private var active = false
        private var lastDiscover = 0L
        private var cachedConfig: GlassConfig? = null
        private var lastConfigReadAt = 0L
        private var lastMeasuredTitles: List<String?>? = null
        private var lastMeasuredDensity = 0f
        private var lastMeasuredScaledDensity = 0f
        private var lastDark: Boolean? = null
        private var lastTabVisualHash = 0
        private var cachedDetailTexAt = 0L
        private var cachedDetailTexRef = WeakReference<android.view.TextureView>(null)
        internal fun sharedDetailTexture(): android.view.TextureView? {
            val now = SystemClock.uptimeMillis()
            if (now - cachedDetailTexAt < 150L) {
                val cached = cachedDetailTexRef.get()
                if (cached == null || (cached.isAttachedToWindow && cached.isShown && cached.isAvailable)) return cached
            }
            val next = hosts.firstOrNull()?.let(DouyinPlayerTextureHooks::detailTexture)
            cachedDetailTexAt = now
            cachedDetailTexRef = WeakReference(next)
            return next
        }
        internal fun sharedVideoBackdrop() =
            bottomHosts[row.rootView]?.get()?.appNavigationState?.videoBackdrop()
        internal fun needsLiveVideoFrames(): Boolean {
            if (!active) return false
            val id = displaySelected?.id ?: selected?.id ?: return false
            return id != "homepage_mall" && id != "homepage_groupon"
        }
        private var homePager = WeakReference<View>(null)
        private var lastPagerScanAt = 0L
        private var lastAllowedPosition = -1
        private var lastRedirectAt = 0L
        private val touchSlop = android.view.ViewConfiguration.get(row.context).scaledTouchSlop.toFloat()
        private val rowRect = Rect()
        private val contentPos = IntArray(2)
        private val rowPos = IntArray(2)
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        }

        fun start() {
            content.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            row.viewTreeObserver.addOnPreDrawListener(this)
            android.util.Log.i("OfflineGlassDouyin", "top bar observed native=${row.javaClass.name}")
        }

        private fun reportBinding(status: String) {
            if (status == lastBindingReport || bindingReports >= 12) return
            lastBindingReport = status; bindingReports++
        }

        override fun onPreDraw(): Boolean {
            if (stopped) return true
            runCatching { update() }.onFailure {
                bindingReady = false
                if (lastError != it.message) {
                    lastError = it.message
                    android.util.Log.e("OfflineGlassDouyin", "top binding pending; module ownership retained", it)
                    reportBinding("error=${it.javaClass.simpleName}:${it.message}")
                }
                // A transient native binding failure does not relinquish our
                // already claimed visuals, stop drawing, or fabricate input.
            }
            return true
        }

        private fun update() {
            if (!row.isShown || row.width <= 0 || row.height <= 0) {
                if (active || overlay.visibility == View.VISIBLE) {
                    active = false; bindingReady = false
                    overlay.visibility = View.INVISIBLE
                }
                return
            }
            val now = SystemClock.uptimeMillis()
            val config = cachedConfig?.takeIf { now - lastConfigReadAt < 250L }
                ?: HookConfigReader.read(row.context, row.context.packageName).also {
                    cachedConfig = it
                    lastConfigReadAt = now
                }
            if (!config.enabled || !config.douyinTopBar) {
                active = false; bindingReady = false
                overlay.visibility = View.INVISIBLE; restore(); return
            }
            if (suppressed) suppress()
            // Alpha of the row itself is ours; all ancestor visibility/alpha remains native.
            var ancestor = row.parent as? View
            var parentAlpha = 1f
            while (ancestor != null) { parentAlpha *= ancestor.alpha; ancestor = ancestor.parent as? View }
            active = row.isShown && parentAlpha > .01f && row.width > 0 && row.height > 0 &&
                row.getGlobalVisibleRect(rowRect) && rowRect.width() >= row.width * .5f
            if (!active) {
                bindingReady = false; overlay.visibility = View.INVISIBLE; return
            }
            if (binding == null) {
                if (now-lastDiscover < 500L) return
                lastDiscover = now
                binding = DouyinTopBarBinding.shared(row.context.classLoader)
            }
            val state = binding?.state() ?: run {
                bindingReady = false; reportBinding("pending=native-current-page-contract"); return
            }
            if ((now-lastDiscover > 500L || tabs.isEmpty() ||
                tabs.any { !it.cell.isAttachedToWindow } || tabs.none { it.nativePosition == state.currentPosition }) &&
                now-lastDiscover >= 100L) {
                lastDiscover = now
                if (!discover(state)) { bindingReady = false; return }
            }
            // The native API itself resolves nested/wrapper channel IDs.
            selected = tabs.singleOrNull { it.nativePosition == state.currentPosition }
            if (selected == null || fixedTabs.isEmpty() || left == null || right == null) {
                bindingReady = false
                reportBinding("pending=current-page id=${state.current} position=${state.currentPosition}")
                return
            }
            bindHomePager(state, now)
            val currentPos = state.currentPosition
            val matchedFixed = fixedTabs.firstOrNull { it.nativePosition == currentPos }
            if (matchedFixed != null) {
                lastAllowedPosition = currentPos
                displaySelected = matchedFixed
            } else {
                // Keep visual selection pinned directly to the resolved allowed target
                // so the top pill never drops to -1 (which clamps to slot 0 / Groupon and flashes).
                val targetPos = if (lastAllowedPosition >= 0) redirectPagerTarget(currentPos)
                    else fixedTabs.minByOrNull { kotlin.math.abs(it.nativePosition - currentPos) }?.nativePosition ?: currentPos
                val targetTab = fixedTabs.firstOrNull { it.nativePosition == targetPos } ?: fixedTabs.last()
                displaySelected = targetTab
                if (lastAllowedPosition >= 0 && now - lastRedirectAt > 200L) {
                    lastRedirectAt = now
                    row.post { jumpDirectlyTo(targetPos) }
                }
            }
            selectTabs(now)
            if (!suppressed) suppress()
            bindingReady = true
            if (hosts.isEmpty()) {
                for (role in 0..2) {
                    val state = PanelState(this, role)
                    val panel = TopBarChannelHost.createPanel(row.context, config, if (role == 1) shown.size else 1,
                        nonSelectableIndices = emptySet(),
                        nativeSelectionReliable = false, navigationSource = row,
                        sliderEnabled = role == 1, adapterOverride = PanelAdapter(state), isChannel = role == 1).apply {
                        elevation = 0f; clipChildren = false; clipToPadding = false
                        contentDescription = when(role) { 0 -> "侧边栏"; 2 -> "搜索"; else -> "频道：${shown.joinToString("、") { it.text.text }}" }
                    }
                    hosts += panel
                    overlay.addView(panel, FrameLayout.LayoutParams(1, 1))
                    if (role == 1) panel.setOnTouchListener { _, event ->
                        touchX = event.x; touchAt = SystemClock.uptimeMillis()
                        touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
                        panel.postInvalidateOnAnimation()
                        false
                    }
                }
                android.util.Log.i("OfflineGlassDouyin", "top bar attached fixed=${shown.map { it.text.text }}")
            }
            hosts[1].updateAdapterSlotCount(shown.size, selectedIndex())
            overlay.visibility = View.VISIBLE
            overlay.alpha = parentAlpha.coerceIn(0f, 1f)
            content.getLocationOnScreen(contentPos); row.getLocationOnScreen(rowPos)
            val dm = row.resources.displayMetrics
            val d = dm.density
            val sd = dm.scaledDensity
            val h = (row.height * .9f).roundToInt().coerceIn((32*d).roundToInt(), (48*d).roundToInt())
            val size = (h * .92f).roundToInt()
            val gap = (12*d).roundToInt()
            if (visual.moving()) visual = motion.frame(now)
            if (channelSizing == null || lastMeasuredTitles !== channelTitles ||
                lastMeasuredDensity != d || lastMeasuredScaledDensity != sd) {
                channelSizing = channelMeasure.update(channelTitles, d, 14f * sd)
                lastMeasuredTitles = channelTitles
                lastMeasuredDensity = d
                lastMeasuredScaledDensity = sd
            }
            val pill = minOf((channelSizing?.desiredWidth ?: visual.slots()*42*d).roundToInt(),
                content.width - 2*size - 4*gap).coerceAtLeast(h)
            val bottom = bottomHosts[row.rootView]?.get()
            val action = bottom?.takeIf { it.isShown && it.alpha > .01f }
                ?.animatedNavigationLayout()?.actionIndex
            hideTopSearch = action == SEARCH_INDEX || action == 2
            hosts[2].visibility = if (hideTopSearch) View.GONE else View.VISIBLE
            val total = if (hideTopSearch) pill + gap + size else pill + 2*gap + 2*size
            val x = ((content.width-total)/2).coerceAtLeast(0)
            val y = rowPos[1]-contentPos[1]+(row.height-h)/2
            place(hosts[0], x, y+(h-size)/2, size, size)
            place(hosts[1], x+size+gap, y, pill, h)
            place(hosts[2], x+size+gap+pill+gap, y+(h-size)/2, size, size)
            val currentDark = dark()
            var visualHash = if (currentDark) 1 else 0
            for (tab in shown) {
                visualHash = visualHash * 31 + tab.text.currentTextColor
                visualHash = visualHash * 31 + (tab.text.alpha * 255f).roundToInt()
            }
            val appearanceChanged = lastDark != currentDark || lastTabVisualHash != visualHash
            if (appearanceChanged) {
                lastDark = currentDark
                lastTabVisualHash = visualHash
            }
            if (visual.moving() || appearanceChanged) hosts.forEach(View::postInvalidateOnAnimation)
            if (overlay.parent === content && content.indexOfChild(overlay) != content.childCount-1) overlay.bringToFront()
        }

        private fun discover(state: DouyinTopBarBinding.State): Boolean {
            val candidateTabs = ArrayList<Tab>()
            val corners = ArrayList<View>()
            var visited = 0
            fun walk(v: View, depth: Int) {
                if (depth > 14 || visited++ >= 512 || v.visibility != View.VISIBLE) return
                val cell = binding?.cell(v)
                if (cell != null) {
                    text(cell.content)?.let { candidateTabs += Tab(v, it, cell.id) }
                    return
                }
                if (v.javaClass.simpleName == "TopCornerEntranceView") { corners += v; return }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth+1)
            }
            walk(row, 0)
            if (visited >= 512 || corners.size != 2 || candidateTabs.map { it.id }.distinct().size != candidateTabs.size) {
                reportBinding("pending=tab-structure visited=$visited corners=${corners.size} cells=${candidateTabs.size}"); return false
            }
            val positions = candidateTabs.associate { tab -> tab.id to (binding?.position(state, tab.id) ?: run {
                reportBinding("pending=native-position id=${tab.id}"); return false
            }) }
            if (positions.values.distinct().size != candidateTabs.size) {
                reportBinding("ambiguous=native-tab-positions"); return false
            }
            candidateTabs.sortBy { positions[it.id] }
            val resolvedTabs = candidateTabs.map { it.copy(nativePosition = requireNotNull(positions[it.id])) }
            // Keep ONLY the 4 fixed channels in exact left-to-right order: 商城, 团购, 关注, 推荐.
            val pinSpecs = listOf(
                "homepage_mall" to "商城",
                "homepage_groupon" to "团购",
                "homepage_follow" to "关注",
                "homepage_hot_container" to "推荐",
            )
            val ordered = ArrayList<Tab>(4)
            val used = HashSet<String>(4)
            for ((pinId, fallbackCaption) in pinSpecs) {
                val match = resolvedTabs.firstOrNull { it.id == pinId && it.id !in used }
                    ?: resolvedTabs.firstOrNull { it.text.text.toString().trim() == fallbackCaption && it.id !in used }
                if (match != null) {
                    ordered += match
                    used += match.id
                }
            }
            // Follow Douyin's exact native ViewPager order so visual left-to-right order matches swiping.
            ordered.sortBy { it.nativePosition }
            if (ordered.size < 2) {
                reportBinding("pending=required-tabs available=${resolvedTabs.map { "${it.id}:${it.text.text}" }}"); return false
            }
            tabs.clear(); tabs += resolvedTabs
            fixedTabs = ordered
            tabs.forEach { captions[it.id] = it.text.text.toString() }
            fun x(v: View): Int { v.getLocationOnScreen(rowPos); return rowPos[0] }
            corners.sortBy(::x)
            left = corners.firstOrNull(); right = corners.lastOrNull()?.takeUnless { it === left }
            return true
        }

        private fun text(v: View, depth: Int = 0): TextView? {
            if (depth > 4) return null
            if (v is TextView && v.text.isNotBlank()) return v
            if (v is ViewGroup) for (i in 0 until minOf(v.childCount,24)) text(v.getChildAt(i),depth+1)?.let { return it }
            return null
        }

        private fun selectTabs(now: Long) {
            // Discovery replaces Tab objects even when IDs survive a rebind.
            val current = displaySelected ?: fixedTabs.firstOrNull() ?: return
            if (projectedTab === current && shown == fixedTabs) return
            val changed = motion.target(fixedTabs.map { it.id }, current.id, now)
            if (changed) visual = motion.frame(now)
            shown = motion.visible().map { id -> fixedTabs.single { it.id == id } }
            channelTitles = shown.map { captions[it.id] ?: it.text.text.toString() }
            projectedTab = current
            if (changed) reportBinding("ready native=${tabs.map { it.id to it.nativePosition }} current=${current.id} shown=${shown.map { it.id }}")
            hosts.getOrNull(1)?.let { host ->
                val description = "频道：${shown.joinToString("、") { it.text.text }}"
                if (host.contentDescription != description) host.contentDescription = description
            }
        }

        private fun suppress() {
            fun walk(v: View) {
                inputs.getOrPut(v) { Input(v.isClickable, v.isLongClickable, v.isFocusable) }
                v.isClickable = false; v.isLongClickable = false; v.isFocusable = false
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            // Structural rescan is throttled; only alpha must survive native animations each frame.
            if (!suppressed || SystemClock.uptimeMillis()-lastInputScan > 500L) {
                walk(row); lastInputScan = SystemClock.uptimeMillis()
            }
            if (row.alpha != 0f) row.alpha = 0f
            if (row.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            suppressed = true
        }
        private var lastInputScan = 0L

        private fun restore() {
            if (!suppressed) return
            row.alpha = originalAlpha; row.importantForAccessibility = originalAccessibility
            inputs.forEach { (v, input) ->
                v.isClickable = input.clickable; v.isLongClickable = input.longClickable; v.isFocusable = input.focusable
            }
            inputs.clear(); suppressed = false
        }

        // Friends shares the home search action while the title row is offscreen.
        fun canOpenSearch(): Boolean {
            val button = right ?: return false
            if (stopped || !suppressed || !row.isAttachedToWindow || !button.isAttachedToWindow ||
                button.rootView !== row.rootView || (active && !bindingReady)) return false
            var node: View? = button
            while (node != null && node !== row) node = node.parent as? View
            return node === row
        }

        fun openNativeSearch(): Boolean = right?.let { canOpenSearch() && click(it) } == true

        fun tap(role: Int, index: Int): Boolean {
            if (!active || !bindingReady) return false
            var resolved = index
            if (role == 1 && touchX.isFinite() && SystemClock.uptimeMillis()-touchAt < 500L) {
                val host = hosts.getOrNull(1) ?: return false
                val pad = 4f*row.resources.displayMetrics.density
                val available = (host.width-2*pad).coerceAtLeast(1f)
                val fraction = ((channelSizing?.toUniform(touchX, host.width, pad) ?: touchX)-pad)/available
                val point = visual.points().filter { it.id() in motion.visible() && it.alpha() > .35f }
                    .minByOrNull { kotlin.math.abs(it.center()-fraction) } ?: return false
                resolved = shown.indexOfFirst { it.id == point.id() }
            }
            val target = when(role) { 0 -> left; 2 -> right; else -> shown.getOrNull(resolved)?.cell } ?: return false
            return click(target)
        }

        private fun click(target: View): Boolean {
            if ((!bindingReady && (target !== right || !canOpenSearch())) || !target.isAttachedToWindow || target.rootView !== row.rootView ||
                (target !== left && target !== right && tabs.none { it.cell === target })) return false
            // Restore the exact saved flags for dispatch, then suppress again. Never arm ancestors.
            inputs.forEach { (v, input) -> v.isClickable = input.clickable; v.isLongClickable = input.longClickable; v.isFocusable = input.focusable }
            val success = try {
                var node: View? = target
                var handled = false
                while (node != null && node !== row && !handled) {
                    if (node.hasOnClickListeners()) handled = node.performClick()
                    node = node.parent as? View
                }
                if (!handled) {
                    val now = SystemClock.uptimeMillis()
                    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, target.width/2f, target.height/2f, 0)
                    val up = MotionEvent.obtain(now, now+40L, MotionEvent.ACTION_UP, target.width/2f, target.height/2f, 0)
                    try { handled = target.dispatchTouchEvent(down); handled = target.dispatchTouchEvent(up) || handled }
                    finally { down.recycle(); up.recycle() }
                }
                handled
            } finally { inputs.keys.forEach { it.isClickable = false; it.isLongClickable = false; it.isFocusable = false } }
            android.util.Log.i("OfflineGlassDouyin", "top tap ${target.javaClass.simpleName} handled=$success")
            return success
        }

        private fun place(v: View, x: Int, y: Int, w: Int, h: Int) {
            val p = v.layoutParams as FrameLayout.LayoutParams
            if (p.width == w && p.height == h && p.leftMargin == x && p.topMargin == y) return
            p.width = w; p.height = h; p.leftMargin = x; p.topMargin = y
            p.gravity = Gravity.TOP or Gravity.LEFT; p.bottomMargin = 0
            v.layoutParams = p
        }

        fun dark(): Boolean = (displaySelected ?: selected ?: shown.firstOrNull() ?: tabs.firstOrNull())?.text?.currentTextColor?.let {
            Color.red(it)*.299f + Color.green(it)*.587f + Color.blue(it)*.114f > 140f
        } ?: true

        fun selectedIndex(): Int =
            shown.indexOfFirst { it.id == (displaySelected?.id ?: selected?.id) }
                .takeIf { it >= 0 } ?: shown.lastIndex.coerceAtLeast(0)

        fun indicatorGeometry(): Pair<Float, Float>? {
            val host = hosts.getOrNull(1) ?: return null
            val fraction = visual.selectionCenter()
            if (fraction < 0f || selectedIndex() < 0) return null
            val pad = 4f*row.resources.displayMetrics.density
            val available = (host.width-2*pad).coerceAtLeast(1f)
            val slot = available/visual.slots()
            val proportion = channelSizing?.fraction(fraction) ?: fraction
            val left = fraction - .5f / visual.slots()
            val right = fraction + .5f / visual.slots()
            val width = channelSizing?.let { available * (it.fraction(right) - it.fraction(left)) }
                ?.takeIf { it > 0f } ?: slot
            val low = pad + width / 2f
            val high = (host.width - pad - width / 2f).coerceAtLeast(low)
            val followTouch = touching && touchX.isFinite()
            val center = (if (followTouch) touchX else pad + available * proportion).coerceIn(low, high)
            return center to width
        }

        private fun resolveTabTextStyle(tab: Tab?, isSelected: Boolean, darkGlass: Boolean): Pair<Int, Int> {
            val fallbackRgb = if (darkGlass) Color.WHITE else Color.rgb(22, 24, 35)
            val nativeColor = tab?.text?.currentTextColor
            val nativeAlpha = if (nativeColor != null) {
                (Color.alpha(nativeColor) * (tab.text.alpha.coerceIn(0f, 1f))).roundToInt()
            } else -1
            val usableRgb = if (nativeColor != null) {
                val lum = Color.red(nativeColor) * .299f + Color.green(nativeColor) * .587f + Color.blue(nativeColor) * .114f
                val matchesPolarity = if (darkGlass) lum > 140f else lum < 140f
                if (matchesPolarity) (nativeColor and 0x00ffffff) or 0xff000000.toInt() else fallbackRgb
            } else fallbackRgb
            // Match stock Douyin top bar contrast: selected tab is crisp full-opacity;
            // unselected tabs adopt native muted alpha (~55-60%) so hierarchy is immediately clear.
            val alpha = if (isSelected) {
                255
            } else if (nativeAlpha in 95..168) {
                nativeAlpha
            } else {
                148
            }
            return usableRgb to alpha
        }

        private fun bindHomePager(state: DouyinTopBarBinding.State, now: Long) {
            val existing = homePager.get()
            if (existing != null && existing.isAttachedToWindow) return
            if (now - lastPagerScanAt < 800L || state.count < 2) return
            lastPagerScanAt = now
            val queue = ArrayDeque<Pair<View, Int>>()
            queue.add(content to 0)
            var visited = 0
            while (queue.isNotEmpty() && visited++ < 320) {
                val (view, depth) = queue.removeFirst()
                if (view !is ViewGroup || view is GlassHostLayout || view is AdapterOwnedOverlay || !view.isShown) continue
                val clsName = view.javaClass.name
                val isCandidatePager = (clsName.contains("ViewPager") || clsName.contains("Pager")) &&
                    !clsName.contains("Vertical") && !clsName.contains("Profile") && !clsName.contains("Horizon") &&
                    view.width >= content.width * 0.9f && view.height >= content.height * 0.6f
                if (isCandidatePager) {
                    val matched = runCatching {
                        val getAdapter = view.javaClass.getMethod("getAdapter")
                        val adapter = getAdapter.invoke(view) ?: return@runCatching false
                        val count = adapter.javaClass.getMethod("getCount").invoke(adapter) as? Int ?: return@runCatching false
                        val current = view.javaClass.getMethod("getCurrentItem").invoke(view) as? Int ?: return@runCatching false
                        count == state.count && current == state.currentPosition
                    }.getOrDefault(false)
                    if (matched) {
                        homePager = WeakReference(view)
                        guardedPagers[view] = WeakReference(this)
                        hookPagerClassHierarchy(view)
                        android.util.Log.i("OfflineGlassDouyin", "top bar guarded home pager=${view.javaClass.name} count=${state.count}")
                        return
                    }
                }
                if (depth < 14) {
                    for (i in 0 until minOf(view.childCount, 24)) queue.add(view.getChildAt(i) to (depth + 1))
                }
            }
        }

        fun redirectPagerTarget(requested: Int): Int {
            if (!active || fixedTabs.size < 2) return requested
            val allowed = fixedTabs.map { it.nativePosition }
            if (requested in allowed) return requested
            val cur = selected?.nativePosition?.takeIf { it in allowed } ?: lastAllowedPosition
            if (cur !in allowed) {
                return allowed.minByOrNull { kotlin.math.abs(it - requested) } ?: requested
            }
            return when {
                requested < cur -> allowed.lastOrNull { it < cur } ?: allowed.first()
                requested > cur -> allowed.firstOrNull { it > cur } ?: allowed.last()
                else -> cur
            }
        }

        private fun jumpDirectlyTo(targetPos: Int) {
            val targetTab = fixedTabs.firstOrNull { it.nativePosition == targetPos } ?: return
            displaySelected = targetTab
            lastAllowedPosition = targetPos
            // Jump instantly without smoothScroll across hidden intermediate pages, then sync native tab state.
            homePager.get()?.let { pager ->
                runCatching {
                    pager.javaClass.getMethod("setCurrentItem", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                        .invoke(pager, targetPos, false)
                }
            }
            click(targetTab.cell)
        }

        fun shouldBlockPagerTouch(pager: View, ev: MotionEvent): Boolean {
            if (!active || fixedTabs.size < 2) return false
            val touch = pagerTouchStates.getOrPut(pager) { PagerTouchState() }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touch.downX = ev.x
                    touch.downY = ev.y
                    touch.blocked = false
                    touch.allowed = false
                    touch.pendingJumpPos = -1
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touch.blocked) return true
                    if (touch.allowed) return false
                    val dx = ev.x - touch.downX
                    val dy = ev.y - touch.downY
                    if (kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        val cur = selected?.nativePosition ?: lastAllowedPosition
                        val allowed = fixedTabs.map { it.nativePosition }
                        val goingLeftTab = dx > 0f
                        val immediateNeighbor = if (goingLeftTab) cur - 1 else cur + 1
                        if (immediateNeighbor !in allowed) {
                            // Never let ViewPager drag across a cut/hidden page (prevents flashing intermediate videos).
                            touch.blocked = true
                            touch.pendingJumpPos = if (goingLeftTab) {
                                allowed.lastOrNull { it < cur } ?: -1
                            } else {
                                allowed.firstOrNull { it > cur } ?: -1
                            }
                            return true
                        } else {
                            touch.allowed = true
                        }
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasBlocked = touch.blocked
                    val jumpPos = touch.pendingJumpPos
                    val dx = kotlin.math.abs(ev.x - touch.downX)
                    touch.blocked = false
                    touch.allowed = false
                    touch.pendingJumpPos = -1
                    if (wasBlocked && ev.actionMasked == MotionEvent.ACTION_UP && jumpPos >= 0 &&
                        dx > 36f * row.resources.displayMetrics.density) {
                        row.post { jumpDirectlyTo(jumpPos) }
                    }
                    return wasBlocked
                }
                else -> return touch.blocked
            }
        }

        fun draw(canvas: Canvas, frame: AdapterNavigationFrame, role: Int) {
            val d = frame.density
            val iconColor = if (frame.darkGlass) Color.WHITE else Color.rgb(22, 24, 35)
            iconPaint.color = iconColor; iconPaint.strokeWidth = 1.7f*d
            iconPaint.clearShadowLayer()
            labelPaint.clearShadowLayer()
            val cy = frame.height/2f
            fun glyph(kind: Int, cx: Float) {
                val r = 7*d
                when(kind) {
                    0 -> for (i in -1..1) canvas.drawLine(cx-r, cy+i*5*d, cx+r, cy+i*5*d, iconPaint)
                    2 -> { canvas.drawCircle(cx-1.5f*d, cy-1.5f*d, r*.85f, iconPaint); canvas.drawLine(cx+3*d, cy+3*d, cx+8*d, cy+8*d, iconPaint) }
                }
            }
            if (role != 1) { glyph(if (role == 0) 0 else 2, frame.width/2f); return }
            val available = (frame.width-8*d).coerceAtLeast(1f)
            fun projected(f: Float) = channelSizing?.fraction(f) ?: f
            val activeId = displaySelected?.id ?: selected?.id
            visual.points().forEach { point ->
                if (point.alpha() <= .001f) return@forEach
                val tab = shown.firstOrNull { it.id == point.id() } ?: tabs.firstOrNull { it.id == point.id() }
                val isSelected = point.id() == activeId
                val (rgb, baseAlpha) = resolveTabTextStyle(tab, isSelected, frame.darkGlass)
                labelPaint.color = rgb
                labelPaint.alpha = (baseAlpha * point.alpha()).roundToInt().coerceIn(0, 255)
                labelPaint.typeface = if (isSelected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                labelPaint.textSize = 14f*frame.scaledDensity
                val value = captions[point.id()] ?: return@forEach
                val half = .5f / visual.slots()
                val max = (available * (projected(point.center() + half) - projected(point.center() - half)) - 6*d)
                    .coerceAtLeast(1f)
                val measured = labelPaint.measureText(value)
                if (measured > max) labelPaint.textSize *= max/measured
                val fm = labelPaint.fontMetrics
                canvas.drawText(value, 4*d+available*projected(point.center()), cy-(fm.ascent+fm.descent)/2, labelPaint)
            }
        }

        fun stop() {
            stopped = true; active = false
            homePager.get()?.let { guardedPagers.remove(it); pagerTouchStates.remove(it) }
            homePager.clear()
            if (row.viewTreeObserver.isAlive) row.viewTreeObserver.removeOnPreDrawListener(this)
            restore()
            // Detach runs inside native child traversal: removal must be deferred.
            main.post { (overlay.parent as? ViewGroup)?.removeView(overlay); hosts.clear() }
        }

        private class PanelState(val session: Session, val role: Int) : AppNavigationState {
            override fun uniformSlotTouchX(x: Float, hostWidth: Int, padding: Float): Float =
                if (role == 1) session.channelSizing?.toUniform(x, hostWidth, padding) ?: x else x
            override fun indicatorHorizontalGeometry(center: Float, width: Float) =
                if (role == 1) session.indicatorGeometry() else null
            override fun beforeHostDraw(host: View, source: ViewGroup?): Boolean = true
            override val allowsSoftwareBackdropCapture = false
            override val backdropSceneViewsAreDescendants = true
            override fun resolveBackdropScene(host: View): View = session.content
            private val sceneViewsScratch = ArrayList<View>(8)
            override fun backdropSceneViews(content: ViewGroup, hostIndex: Int): List<View> {
                sceneViewsScratch.clear()
                for (i in 0 until session.content.childCount) {
                    val v = session.content.getChildAt(i)
                    if (v !is GlassHostLayout && v !is AdapterOwnedOverlay &&
                        v.visibility == View.VISIBLE && v.alpha > .001f && v.width > 0 && v.height > 0) sceneViewsScratch += v
                }
                return sceneViewsScratch
            }
            // Share the bottom bar's single video sampler snapshot (ZERO duplicate PixelCopy readback).
            override fun videoBackdrop() = session.sharedVideoBackdrop()
            override fun forceDarkMode(selectedIndex: Int) = session.dark()
            // Shares the homepage window with the bottom bar. Returning false
            // restores the old inset every pre-draw and fights that bar's
            // immersive policy, visibly lifting the system gesture handle.
            override fun forceNavigationBarImmersed(host: GlassHostLayout) =
                !DouyinChatInsets.active(host.rootView) &&
                    !DouyinCommentLayoutHooks.requiresNativeNavigationFit(host.rootView)
            override fun setNativeBarTouchable(view: View?, touchable: Boolean) = true
            override fun suppressRedrawnSource() = false
            override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int) = if (role == 1) session.selectedIndex() else 0
            override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?) = session.active && (role != 2 || !session.hideTopSearch)
            override fun pauseBackdropWork(host: View) = !session.active || (role == 2 && session.hideTopSearch)
            override fun drawsNavigationContent() = true
            override fun allowsHostTouch() = true
            override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int) = session.tap(role, index)
            override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) = session.draw(canvas, frame, role)
            override fun needsContinuousHomeFrames(selectedIndex: Int): Boolean =
                session.needsLiveVideoFrames() && (role != 2 || !session.hideTopSearch)
            private var lastForcedCompositorAt = 0L
            override fun forceLiveBackdropFrame(selectedIndex: Int): Boolean {
                if (!needsContinuousHomeFrames(selectedIndex)) return false
                val now = SystemClock.uptimeMillis()
                if (now - lastForcedCompositorAt < 42L) return false
                lastForcedCompositorAt = now
                return true
            }
            override fun reuseCombinedIndicatorScene(surfaceActive: Boolean): Boolean = true
            override val retainsIndicatorReturnLayers: Boolean = true
            private var live = false
            private var videoEpoch = Int.MIN_VALUE
            private var texture = WeakReference<android.view.TextureView>(null)
            override fun outerBackdropNeedsRecord(backdrop: Bitmap?, width: Int, height: Int, hasDisplayList: Boolean): Boolean =
                !hasDisplayList || videoEpoch != (videoBackdrop()?.epoch ?: -1) ||
                    live != session.hosts.getOrNull(role)?.liveBackdropActiveForAdapter ||
                    texture.get() !== session.sharedDetailTexture()
            override fun onOuterBackdropRecorded(backdrop: Bitmap?, width: Int, height: Int) {
                live = session.hosts.getOrNull(role)?.liveBackdropActiveForAdapter == true
                videoEpoch = videoBackdrop()?.epoch ?: -1
                texture = WeakReference(session.sharedDetailTexture())
            }
        }

        private class PanelAdapter(val state: PanelState) : TargetAdapter {
            override val usesShortVideoTint = true
            override fun surfaceOpacityScale(config: GlassConfig) = config.shortVideoBarOpacity
            override fun glassSurfaceFillColor(dark: Boolean, selectedIndex: Int, defaultColor: Int) =
                DouyinAdapter.glassSurfaceFillColor(dark, 0, defaultColor)
            override val key = "douyin-top"
            override val ownsNavigationDrawing = true
            override val ownsNavigationTap = true
            // One owner orders this compound group; individual buttons must
            // not repeatedly raise themselves above their siblings.
            override val managesHostSiblingOrder = true
            override val ownsHostLayout = true
            override val skipNavigationSnapshot = true
            override val keepNavigationSourceVisible = true
            override val preserveNativeSourceMetrics = true
            override val managesNativeTabVisibility = true
            override val hasPerFrameScene = true
            override val continuousFramePump = false
            override val continuousFramePumpIntervalMs = 42L
            override val requestedFrameRateMax = 60f
            override val skipBackdropStableDelay = true
            override val forceCompositorFrames = false
            override val allowRenderNodeRefresh = true
            override val panelHighlightFollowsAllThemes = true
            override fun createNavigationState(context: Context): AppNavigationState = state
            private val material = TopBarMaterialPolicy(
                role = if (state.role == 1) TopBarRole.CHANNELS else TopBarRole.ACTION,
                selectedAccent = if (state.role == 1) false else null,
                accentColor = null,
            )
            override val menuCornerPercent get() = material.menuCornerPercent
            override fun normalizeConfig(config: GlassConfig) = material.apply(config)
            override val indicatorInteractionPolicy get() = material.indicatorInteractionPolicy
        }
    }
}
