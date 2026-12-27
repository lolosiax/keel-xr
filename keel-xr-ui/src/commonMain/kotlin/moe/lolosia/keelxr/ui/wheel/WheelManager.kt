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

    private var wheelKeyHeld: Boolean = false
    private var sequence: Long = 0L
    private val pendingEvents: MutableList<WheelEvent> = mutableListOf()
    private var hapticTicks: Int = 0
    private var dirtySignature: Int = -1

    // ------------------------------------------------------------------ 注册

    /** 插件写入/更新轮盘声明（槽位、模式、显隐）；轮盘打开时立即生效。 */
    fun updateDeclaration(declaration: WheelDeclaration) {
        registry.update(declaration)
        val event = WheelEvent.DeclarationUpdated(seq = nextSeq(), pluginId = declaration.pluginId)
        pendingEvents += event
        // 槽位变化后若当前悬停槽位已不存在则回到死区
        val hovered = hoveredSlotId
        if (opened && hovered != null && registry.resolved().none { it.id == hovered && it.enabled }) {
            hoveredSlotId = null
        }
    }

    fun removePlugin(pluginId: String) {
        registry.remove(pluginId)
        val hovered = hoveredSlotId
        if (opened && hovered != null && registry.resolved().none { it.id == hovered && it.enabled }) {
            hoveredSlotId = null
        }
    }

    fun resolvedSlots(): List<WheelSlot> = registry.resolved()

    // ------------------------------------------------------------------ 展开 / 收起

    /** 展开轮盘；操作模式内默认不展开（轮盘与窗口操作互斥）。 */
    fun open(nowMs: Long, operateMode: Boolean = false): Boolean {
        if (opened || operateMode) return false
        opened = true
        openedByHold = false
        hoveredSlotId = null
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
            if (!wheelKeyHeld && !opened && !operateMode) {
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
            confirm(nowMs)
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
        val hit = WheelGeometry.hitSlot(registry.resolved(), xDp, yDp)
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

    /** 确认当前悬停槽位；无悬停或槽位禁用时按取消处理。返回选中的槽位 id。 */
    fun confirm(nowMs: Long): String? {
        if (!opened) return null
        val slot = registry.resolved().firstOrNull { it.id == hoveredSlotId }
        if (slot == null || !slot.enabled) {
            cancel(nowMs)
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
        val slots = registry.resolved().filter { it.enabled }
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

    /** 取消轮盘（无选中收起）。 */
    fun cancel(nowMs: Long) {
        if (!opened) return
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
        if (!opened || registry.externalPluginId() != null) return null
        return WheelCompositor.compose(this, nowMs)
    }

    /** 视觉状态签名（宿主据此判断是否需要重新合成轮盘帧）。 */
    fun visualSignature(): Int {
        var h = opened.hashCode()
        h = h * 31 + (hoveredSlotId?.hashCode() ?: 0)
        h = h * 31 + theme.colors.id.hashCode()
        h = h * 31 + (registry.externalPluginId()?.hashCode() ?: 0)
        for (slot in registry.resolved()) {
            h = h * 31 + slot.id.hashCode()
            h = h * 31 + slot.title.hashCode()
            h = h * 31 + slot.enabled.hashCode()
            h = h * 31 + WheelGeometry.angleDeg(slot).toInt()
            h = h * 31 + (slot.iconId?.hashCode() ?: 0)
        }
        return h
    }

    private fun nextSeq(): Long {
        sequence += 1
        return sequence
    }
}
