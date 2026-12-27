package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 系统轮盘状态机（设计文档 §10）：槽位注册与解析、按住轮盘键展开/松开触发、X 键确认、
 * 指针悬停与点击选择、EXTERNAL 事件协议、触觉 tick 计数与主题渲染输出。
 *
 * 无内部时钟，所有时间由调用方传入 `nowMs`；状态机不直接依赖原生后端，由宿主插件驱动。
 */
class WheelManager(initialTheme: VrcTheme = VrcTheme(VrcColorSchemePresets.default)) {

    var theme: VrcTheme = initialTheme
    val registry: WheelRegistry = WheelRegistry()

    var opened: Boolean = false
        private set
    var openedByHold: Boolean = false
        private set
    var hoveredSlotId: String? = null
        private set
    var lastSelectedSlotId: String? = null
        private set
    var lastSelectionMs: Long = -1L
        private set
    /** 系统轮盘显隐开关（设置项）：关闭后不响应轮盘键、不展开、不渲染。 */
    var wheelVisible: Boolean = true
        private set

    private val submenuStack: MutableList<WheelSlot> = mutableListOf()
    private var wheelKeyHeld: Boolean = false
    private var sequence: Long = 0L
    private val pendingEvents: MutableList<WheelEvent> = mutableListOf()
    private var hapticTicks: Int = 0
    private var dirtySignature: Int = -1

    // ------------------------------------------------------------------ 注册

    fun setVisible(value: Boolean) {
        wheelVisible = value
        if (!value && opened) close(0L, "hidden")
    }

    /** 系统内置右扇区（操作模式）开关；关闭后该扇区空出可供插件注册。 */
    fun setSystemOperateEnabled(enabled: Boolean) {
        registry.systemOperateEnabled = enabled
        validateSubmenu()
    }

    fun isSystemOperateEnabled(): Boolean = registry.systemOperateEnabled

    /** 插件写入/更新轮盘声明（槽位、模式、显隐）；轮盘打开时立即生效。 */
    fun updateDeclaration(declaration: WheelDeclaration) {
        registry.update(declaration)
        val event = WheelEvent.DeclarationUpdated(seq = nextSeq(), pluginId = declaration.pluginId)
        pendingEvents += event
        validateSubmenu()
        val hovered = hoveredSlotId
        if (opened && hovered != null && currentSlots().none { it.id == hovered && it.enabled }) {
            hoveredSlotId = null
        }
    }

    fun removePlugin(pluginId: String) {
        registry.remove(pluginId)
        validateSubmenu()
        val hovered = hoveredSlotId
        if (opened && hovered != null && currentSlots().none { it.id == hovered && it.enabled }) {
            hoveredSlotId = null
        }
    }

    /** 根菜单解析后的槽位（含递归解析的子菜单）。 */
    fun resolvedSlots(): List<WheelSlot> = registry.resolved()

    /** 当前层级可见槽位：根菜单或当前二级/更深子菜单。 */
    fun currentSlots(): List<WheelSlot> = submenuStack.lastOrNull()?.children ?: registry.resolved()

    /** 子菜单路径（槽位 id，自根起）；空表示在根菜单。 */
    fun submenuPath(): List<String> = submenuStack.map { it.id }

    /** 当前子菜单的父槽位标题；根菜单返回 null。 */
    fun parentTitle(): String? = submenuStack.lastOrNull()?.title

    /** 返回上一级子菜单；已在根菜单返回 false。 */
    fun back(nowMs: Long): Boolean {
        if (submenuStack.isEmpty()) return false
        submenuStack.removeAt(submenuStack.size - 1)
        hoveredSlotId = null
        hapticTicks += 1
        val target = registry.externalPluginId() ?: submenuStack.lastOrNull()?.pluginId ?: WheelDefaults.SYSTEM_PLUGIN_ID
        pendingEvents += WheelEvent.SubmenuExited(seq = nextSeq(), pluginId = target, path = submenuPath())
        return true
    }

    private fun validateSubmenu() {
        if (submenuStack.isEmpty()) return
        var level: List<WheelSlot> = registry.resolved()
        val next = ArrayList<WheelSlot>()
        for (item in submenuStack) {
            val found = level.firstOrNull { it.id == item.id && it.visible }
            if (found == null) {
                submenuStack.clear()
                hoveredSlotId = null
                return
            }
            next += found
            level = found.children
        }
        submenuStack.clear()
        submenuStack.addAll(next)
    }

    // ------------------------------------------------------------------ 展开 / 收起

    /** 展开轮盘；操作模式内默认不展开（轮盘与窗口操作互斥）。 */
    fun open(nowMs: Long, operateMode: Boolean = false): Boolean {
        if (!wheelVisible) return false
        if (opened || operateMode) return false
        opened = true
        openedByHold = false
        hoveredSlotId = null
        submenuStack.clear()
        pendingEvents += WheelEvent.Opened(
            seq = nextSeq(),
            pluginId = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID,
            nowMs = nowMs,
        )
        return true
    }

    fun close(nowMs: Long, reason: String = "close") {
        if (!opened) return
        opened = false
        openedByHold = false
        hoveredSlotId = null
        submenuStack.clear()
        pendingEvents += WheelEvent.Closed(
            seq = nextSeq(),
            pluginId = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID,
            reason = reason,
            nowMs = nowMs,
        )
    }

    fun toggle(nowMs: Long, operateMode: Boolean = false) {
        if (opened) close(nowMs, "toggle") else open(nowMs, operateMode)
    }

    // ------------------------------------------------------------------ 轮盘键 / X 键

    /**
     * 轮盘键（左 X 等）按住语义：按下展开；松开时若已悬停有效槽位则触发，否则取消收起。
     */
    fun onWheelKey(pressed: Boolean, nowMs: Long, operateMode: Boolean = false) {
        if (pressed) {
            if (!wheelKeyHeld && !opened && !operateMode && wheelVisible) {
                if (open(nowMs, operateMode)) openedByHold = true
            }
            wheelKeyHeld = true
            return
        }
        wheelKeyHeld = false
        if (opened && openedByHold) {
            if (hoveredSlotId != null) confirm(nowMs) else cancel(nowMs)
        }
    }

    /**
     * X 键（确认/切换）：
     * - 轮盘展开时确认当前悬停扇区；
     * - 操作模式内请求退出操作模式（发出 [WheelEvent.OperateToggle] enter=false）；
     * - 空闲时展开轮盘（按 X 唤起习惯）。
     */
    fun onXKey(nowMs: Long, operateMode: Boolean = false): Boolean {
        if (opened) {
            if (hoveredSlotId != null) confirm(nowMs) else if (!back(nowMs)) cancel(nowMs)
            return true
        }
        if (operateMode) {
            val target = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID
            pendingEvents += WheelEvent.OperateToggle(seq = nextSeq(), pluginId = target, enter = false)
            return true
        }
        return open(nowMs, operateMode)
    }

    // ------------------------------------------------------------------ 指针 / 选择

    /** 指针在轮盘表面移动（归一化 0..1，左上原点）；返回悬停是否变化。 */
    fun onPointerMove(normX: Float, normY: Float, nowMs: Long): Boolean {
        if (!opened) return false
        val xDp = normX * WheelDefaults.SURFACE_WIDTH_DP
        val yDp = normY * WheelDefaults.SURFACE_HEIGHT_DP
        val hit = WheelGeometry.hitSlot(currentSlots(), xDp, yDp)
        val nextId = hit?.id
        if (nextId == hoveredSlotId) return false
        hoveredSlotId = nextId
        if (nextId != null) hapticTicks += 1
        pendingEvents += WheelEvent.Hover(
            seq = nextSeq(),
            pluginId = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID,
            slotId = nextId,
        )
        return true
    }

    /** 指针在轮盘表面按下：先更新悬停再立即确认（点击即选择）。返回选中的槽位 id。 */
    fun onPointerDown(normX: Float, normY: Float, nowMs: Long): String? {
        if (!opened) return null
        onPointerMove(normX, normY, nowMs)
        return confirm(nowMs)
    }

    /** 确认当前悬停槽位；带子项时进入子菜单；无悬停/无子项按选择或取消处理。 */
    fun confirm(nowMs: Long): String? {
        if (!opened) return null
        val slot = currentSlots().firstOrNull { it.id == hoveredSlotId }
        if (slot == null || !slot.enabled) {
            cancel(nowMs)
            return null
        }
        if (slot.children.isNotEmpty()) {
            submenuStack += slot
            hoveredSlotId = null
            hapticTicks += 1
            val target = registry.externalPluginId() ?: slot.pluginId
            pendingEvents += WheelEvent.SubmenuEntered(
                seq = nextSeq(),
                pluginId = target,
                slotId = slot.id,
                path = submenuPath(),
            )
            return null
        }
        val external = registry.externalPluginId()
        lastSelectedSlotId = slot.id
        lastSelectionMs = nowMs
        pendingEvents += WheelEvent.SlotSelected(
            seq = nextSeq(),
            pluginId = slot.pluginId,
            slotId = slot.id,
            action = slot.action,
            payload = slot.payload,
        )
        if (external != null && external != slot.pluginId) {
            pendingEvents += WheelEvent.SlotSelected(
                seq = nextSeq(),
                pluginId = external,
                slotId = slot.id,
                action = slot.action,
                payload = slot.payload,
            )
        }
        close(nowMs, "select")
        return slot.id
    }

    /** 按方向扇区直接选择（mock 注入/快捷键）：必要时展开轮盘，悬停最接近该方向的槽位并确认。 */
    fun selectSector(sector: WheelSector, nowMs: Long): String? {
        if (!opened) {
            if (!open(nowMs, operateMode = false)) return null
        }
        val slots = currentSlots().filter { it.enabled }
        val best = slots.minByOrNull { WheelSector.angularDistance(WheelGeometry.angleDeg(it), sector.centerAngleDeg) }
        if (best == null || WheelSector.angularDistance(WheelGeometry.angleDeg(best), sector.centerAngleDeg) > 60f) {
            cancel(nowMs)
            return null
        }
        val cx = WheelGeometry.slotCenterX(best) / WheelDefaults.SURFACE_WIDTH_DP
        val cy = WheelGeometry.slotCenterY(best) / WheelDefaults.SURFACE_HEIGHT_DP
        onPointerMove(cx, cy, nowMs)
        return confirm(nowMs)
    }

    /** 取消：在子菜单内先返回上一级；已在根菜单则取消并收起。 */
    fun cancel(nowMs: Long) {
        if (!opened) return
        if (back(nowMs)) return
        val target = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID
        pendingEvents += WheelEvent.Cancel(seq = nextSeq(), pluginId = target, nowMs = nowMs)
        close(nowMs, "cancel")
    }

    /** 取得并清零触觉 tick 计数（悬停换槽/刻度吸附）。 */
    fun takeHapticTicks(): Int {
        val ticks = hapticTicks
        hapticTicks = 0
        return ticks
    }

    // ------------------------------------------------------------------ 事件 / 渲染

    fun drainEvents(): List<WheelEvent> {
        val copy = pendingEvents.toList()
        pendingEvents.clear()
        return copy
    }

    fun events(): List<WheelEvent> = pendingEvents

    /** 系统默认轮盘 DisplayList：仅展开且非 EXTERNAL 模式时有输出，收起即释放纹理。 */
    fun renderList(nowMs: Long): DisplayList? {
        if (!opened || !wheelVisible || registry.externalPluginId() != null) return null
        return WheelCompositor.compose(this, nowMs)
    }

    /** 视觉状态签名（宿主据此判断是否需要重新合成轮盘帧）。 */
    fun visualSignature(): Int {
        var h = opened.hashCode()
        h = h * 31 + (hoveredSlotId?.hashCode() ?: 0)
        h = h * 31 + theme.colors.id.hashCode()
        h = h * 31 + (registry.externalPluginId()?.hashCode() ?: 0)
        h = h * 31 + wheelVisible.hashCode()
        for (part in submenuPath()) {
            h = h * 31 + part.hashCode()
        }
        for (slot in currentSlots()) {
            h = h * 31 + slot.id.hashCode()
            h = h * 31 + slot.title.hashCode()
            h = h * 31 + slot.enabled.hashCode()
            h = h * 31 + WheelGeometry.angleDeg(slot).toInt()
            h = h * 31 + (slot.iconId?.hashCode() ?: 0)
            h = h * 31 + slot.children.size
        }
        return h
    }

    private fun nextSeq(): Long {
        sequence += 1
        return sequence
    }
}
