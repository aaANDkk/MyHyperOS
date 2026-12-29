package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RenderNode
import android.view.View
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** MIUI spring displacement belongs to Canvas.draw, not View's property matrix. */
internal class SystemUiSampling {
    private class Contract(val helper: Field, val horizontal: Method, val vertical: Method)
    private class Ancestor(view: View, val contract: Contract) { val view = WeakReference(view) }
    private val ancestors = ArrayList<Ancestor>()
    private var bound = false
    private val parentMatrix = Matrix()
    private val delta = FloatArray(2)

    fun clear() { ancestors.clear(); bound = false }
    fun follows(view: View) = ancestors.any { it.view.get() === view }

    fun apply(view: View, matrix: Matrix) {
        if (!bound) {
            var parent: View? = view
            var depth = 0
            while (parent != null && depth++ < 32) {
                val current = parent
                contract(current.javaClass)?.let { ancestors.add(Ancestor(current, it)) }
                parent = current.parent as? View
            }
            require(parent == null) { "SystemUI sampling ancestor depth exceeded" }
            bound = true
        }
        for (entry in ancestors) {
            val parent = entry.view.get() ?: error("Detached native spring ancestor")
            val helper = entry.contract.helper.get(parent) ?: error("Missing native spring helper")
            // getSpringX/Y expose raw drag distance. draw() uses the helper's damped integer distance.
            val x = entry.contract.horizontal.invoke(helper) as Int
            val y = entry.contract.vertical.invoke(helper) as Int
            if (x == 0 && y == 0) continue
            parentMatrix.reset()
            parent.transformMatrixToGlobal(parentMatrix)
            translateCanvas(matrix, parentMatrix, x, y, delta)
            if (!reported) {
                reported = true
                SystemUiGlass.diagnostic("MIUI spring Canvas translation included: (${-x},${-y}) px")
            }
        }
    }

    companion object {
        private const val OWNER = "androidx.recyclerview.widget.SpringRecyclerView"
        private val contracts = WeakHashMap<Class<*>, Result<Contract?>>()
        private var reported = false
        private var mainPanel = WeakReference<Class<*>>(null)
        private val movingPanels = WeakHashMap<View, RenderNode>()
        fun panelMaterialY(view: View): Float = movingPanels[view]?.translationY ?: 0f
        fun isMainPanel(view: View) = mainPanel.get()?.isInstance(view) == true
        // Read only on an explicit debug status request, outside the drawing loop.
        fun panelVerticalDistance(panel: View): Int? {
            val binding = contract(panel.javaClass) ?: return null
            val helper = binding.helper.get(panel) ?: return null
            return binding.vertical.invoke(helper) as Int
        }
        private fun contract(type: Class<*>): Contract? {
            contracts[type]?.let { return it.getOrThrow() }
            val result = runCatching {
                var owner: Class<*>? = type
                var depth = 0
                while (owner != null && owner.name != OWNER && depth++ < 16) owner = owner.superclass
                owner?.takeIf { it.name == OWNER }?.let {
                val field = it.getDeclaredField("mSpringHelper").apply { isAccessible = true }
                require(field.type.name == "miuix.spring.view.SpringHelper")
                Contract(field,
                    SystemUiMemberContract.unique(field.type, "getHorizontalDistance", Int::class.javaPrimitiveType),
                    SystemUiMemberContract.unique(field.type, "getVerticalDistance", Int::class.javaPrimitiveType))
                }
            }
            contracts[type] = result
            return result.getOrThrow()
        }

        fun install(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>) = runCatching {
            // MyHyperOS perf: skip SpringRecyclerView.draw per-frame reflection hook completely
            // because liquid-glass movingPanels RenderNode transfer is disabled in native-material mode.
            // Resolve only MainPanelRecyclerView for O(1) isMainPanel(view) ownership checks.
            val owner = Class.forName(OWNER, false, loader)
            require(View::class.java.isAssignableFrom(owner))
            mainPanel = WeakReference(runCatching {
                Class.forName("miui.systemui.controlcenter.widget.MainPanelRecyclerView", false, loader)
                    .also { require(owner.isAssignableFrom(it)) }
            }.onFailure { SystemUiGlass.diagnostic("control center spring owner: ${it.message}") }.getOrNull())
            SystemUiScope.invalidateOwnership()
            SystemUiGlass.diagnostic("native spring ownership resolved (zero per-frame draw hook)")
        }.onFailure { SystemUiGlass.diagnostic("native spring sampling contract: ${it.javaClass.simpleName}") }

        fun forget(loader: ClassLoader) {
            movingPanels.keys.removeAll { it.javaClass.classLoader === loader }
            contracts.keys.removeAll { it.classLoader === loader }
            if (mainPanel.get()?.classLoader === loader) mainPanel.clear()
            SystemUiScope.invalidateOwnership()
        }

        internal fun translateCanvas(matrix: Matrix, parent: Matrix, x: Int, y: Int, scratch: FloatArray) {
            scratch[0] = -x.toFloat(); scratch[1] = -y.toFloat()
            parent.mapVectors(scratch)
            matrix.postTranslate(scratch[0], scratch[1])
        }
    }
}
