package moe.lolosia.keelxr.ui.wheel

import kotlin.math.sqrt
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 系统轮盘状态机：移植 vrc-panel 的双层轮盘交互——内层 8 主扇区 + 悬停/滑入后常驻的外层 16 子项，
 * 按住轮盘键展开、左手位移驱动指针、松开确认；视觉样式仍由 [WheelCompositor] 按 keel-xr 主题绘制。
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

    /** 内层当前悬停/锁定的主槽位与外层当前悬停的子项。 */
    var rootHoveredSlot: WheelSlot? = null
        private set
    var outerHoveredSlot: WheelSlot? = null
        private set

    /** 已锁定的外层子菜单父项 id（滑入外层后保持，直到回到死区）。 */
    var submenuParentId: String? = null
        private set
    var outerLatched: Boolean = false
        private set

    /** 指针在轮盘表面上的归一化位置（0..1，左上原点），用于绘制光标。 */
    var pointerNormX: Float = 0.5f
        private set
    var pointerNormY: Float = 0.5f
        private set
    var pointerPresent: Boolean = false
        private set

    var lastSelectedSlotId: String? = null
        private set
    var lastSelectionMs: Long = -1L
        private set

    /** 系统轮盘显隐开关（设置项）：关闭后不响应轮盘键、不展开、不渲染。 */
    var wheelVisible: Boolean = true
        private set

    private var outerEngaged: Boolean = false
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
        validateHover()
    }

    fun isSystemOperateEnabled(): Boolean = registry.systemOperateEnabled

    /** 插件写入/更新轮盘声明（槽位、模式、显隐）；轮盘打开时立即生效。 */
    fun updateDeclaration(declaration: WheelDeclaration) {
        registry.update(declaration)
        val event = WheelEvent.DeclarationUpdated(seq = nextSeq(), pluginId = declaration.pluginId)
        pendingEvents += event
        validateHover()
    }

    fun removePlugin(pluginId: String) {
        registry.remove(pluginId)
        validateHover()
    }

    private fun validateHover() {
        val roots = rootSlots()
        val root = rootHoveredSlot
        if (root != null && roots.none { it.id == root.id && it.enabled }) {
            rootHoveredSlot = null
            outerHoveredSlot = null
        }
        val hovered = outerHoveredSlot
        if (hovered != null && roots.none { it.id == hovered.id && it.enabled }) {
            outerHoveredSlot = null
        }
        val parentId = submenuParentId
        if (parentId != null && roots.none { it.id == parentId && it.enabled && it.children.isNotEmpty() }) {
            submenuParentId = null
            outerLatched = false
            outerEngaged = false
        }
        hoveredSlotId = outerHoveredSlot?.id ?: rootHoveredSlot?.id
    }

    /** 根菜单解析后的槽位（含系统内置右扇区操作模式）。 */
    fun resolvedSlots(): List<WheelSlot> = registry.resolved()

    fun rootSlots(): List<WheelSlot> = registry.resolved()

    /** 当前层级可见槽位（兼容旧调用：根菜单）。 */
    fun currentSlots(): List<WheelSlot> = rootSlots()

    /** 子菜单路径（槽位 id，自根起）；空表示在根菜单。 */
    fun submenuPath(): List<String> = submenuParentId?.let { listOf(it) } ?: emptyList()

    fun parentTitle(): String? = activeOuterParent()?.title

    /** 当前应显示外层子项父项：已锁定父项优先，否则悬停在带子项的根槽位时预览。 */
    fun activeOuterParent(): WheelSlot? {
        val roots = rootSlots()
        val latched = submenuParentId
        if (latched != null) {
            return roots.firstOrNull { it.id == latched && it.enabled && it.children.isNotEmpty() }
        }
        val hovered = rootHoveredSlot ?: return null
        return roots.firstOrNull { it.id == hovered.id && it.enabled && it.children.isNotEmpty() }
    }

    /**
     * 父项 children 映射到外层 16 槽的角度下标：偏移交替 0, +1, -1, +2, -2…，
     * 0 偏移位于父项正方向，其余子项围绕父项展开（对应 vrc-panel 的默认动作+左右子项布局）。
     */
    fun outerSlots(): Map<Int, WheelSlot> {
        val parent = activeOuterParent() ?: return emptyMap()
        val parentIndex = WheelGeometry.gridIndex(parent)
        val children = parent.children.filter { it.visible }.take(16)
        val out = LinkedHashMap<Int, WheelSlot>()
        children.forEachIndexed { index, child ->
            val offset = when {
                index == 0 -> 0
                index % 2 == 1 -> (index + 1) / 2
                else -> -(index / 2)
            }
            val slotIndex = ((parentIndex * 2 + offset) % 16 + 16) % 16
            out[slotIndex] = child
        }
        return out
    }

    fun back(nowMs: Long): Boolean {
        if (!outerLatched && submenuParentId == null) return false
        outerLatched = false
        submenuParentId = null
        outerEngaged = false
        outerHoveredSlot = null
        hoveredSlotId = rootHoveredSlot?.id
        hapticTicks += 1
        val target = registry.externalPluginId() ?: rootHoveredSlot?.pluginId ?: WheelDefaults.SYSTEM_PLUGIN_ID
        pendingEvents += WheelEvent.SubmenuExited(seq = nextSeq(), pluginId = target, path = submenuPath())
        return true
    }

    // ------------------------------------------------------------------ 展开 / 收起

    /** 展开轮盘；操作模式内默认不展开（轮盘与窗口操作互斥）。 */
    fun open(nowMs: Long, operateMode: Boolean = false): Boolean {
        if (!wheelVisible) return false
        if (opened || operateMode) return false
        opened = true
        openedByHold = false
        resetHoverState()
        pointerNormX = 0.5f
        pointerNormY = 0.5f
        pointerPresent = false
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
        resetHoverState()
        pointerPresent = false
        pendingEvents += WheelEvent.Closed(
            seq = nextSeq(),
            pluginId = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID,
            reason = reason,
            nowMs = nowMs,
        )
    }

    private fun resetHoverState() {
        hoveredSlotId = null
        rootHoveredSlot = null
        outerHoveredSlot = null
        submenuParentId = null
        outerLatched = false
        outerEngaged = false
    }

    fun toggle(nowMs: Long, operateMode: Boolean = false) {
        if (opened) close(nowMs, "toggle") else open(nowMs, operateMode)
    }

    // ------------------------------------------------------------------ 轮盘键 / X 键

    /**
     * 轮盘键（左 X 等）按住语义：按下展开；移动左手选择主扇区/外层子项；松开确认外层子项或主扇区。
     */
    fun onWheelKey(pressed: Boolean, nowMs: Long, operateMode: Boolean = false) {
        if (pressed) {
            if (!wheelKeyHeld && !opened) {
                if (operateMode) {
                    val target = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID
                    pendingEvents += WheelEvent.OperateToggle(seq = nextSeq(), pluginId = target, enter = false)
                } else if (wheelVisible) {
                    if (open(nowMs, operateMode)) openedByHold = true
                }
            }
            wheelKeyHeld = true
            return
        }
        wheelKeyHeld = false
        if (opened && openedByHold) {
            val outer = outerHoveredSlot
            if (outer != null && outer.enabled && outer.action.isNotBlank()) {
                selectSlot(outer, nowMs)
                return
            }
            val root = rootHoveredSlot
            if (root != null && root.enabled) {
                val actionSlot = if (root.action.isNotBlank()) root else defaultChild(root)
                if (actionSlot != null && actionSlot.enabled && actionSlot.action.isNotBlank()) {
                    selectSlot(actionSlot, nowMs)
                    return
                }
            }
            cancel(nowMs)
        }
    }

    private fun defaultChild(slot: WheelSlot): WheelSlot? {
        if (slot.children.isEmpty()) return null
        val parentIndex = WheelGeometry.gridIndex(slot)
        val centerIndex = (parentIndex * 2) % 16
        return outerSlotsFor(slot)[centerIndex] ?: slot.children.firstOrNull { it.visible }
    }

    private fun outerSlotsFor(parent: WheelSlot): Map<Int, WheelSlot> {
        val parentIndex = WheelGeometry.gridIndex(parent)
        val out = LinkedHashMap<Int, WheelSlot>()
        parent.children.filter { it.visible }.take(16).forEachIndexed { index, child ->
            val offset = when {
                index == 0 -> 0
                index % 2 == 1 -> (index + 1) / 2
                else -> -(index / 2)
            }
            val slotIndex = ((parentIndex * 2 + offset) % 16 + 16) % 16
            out[slotIndex] = child
        }
        return out
    }

    /**
     * X 键（确认/切换）：
     * - 轮盘展开时确认当前悬停槽位/外层子项；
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

    /**
     * 指针在轮盘表面移动（归一化 0..1，左上原点）：复刻 vrc-panel 的分层判定——
     * 进入主扇区环高亮根槽位；带子项的根槽位自动预览外层；滑过边界坡进入外层并常驻，回死区解除。
     * 返回悬停/外层状态是否变化。
     */
    fun onPointerMove(normX: Float, normY: Float, nowMs: Long): Boolean {
        if (!opened) return false
        pointerNormX = normX.coerceIn(0f, 1f)
        pointerNormY = normY.coerceIn(0f, 1f)
        pointerPresent = true
        val xDp = pointerNormX * WheelDefaults.SURFACE_WIDTH_DP
        val yDp = pointerNormY * WheelDefaults.SURFACE_HEIGHT_DP
        val dx = xDp - WheelDefaults.CENTER
        val dy = yDp - WheelDefaults.CENTER
        val radius = sqrt(dx * dx + dy * dy)
        val prevHover = hoveredSlotId
        val prevParent = submenuParentId

        val hadSelection = rootHoveredSlot != null || outerLatched
        val threshold = if (hadSelection) WheelDefaults.SELECT_EXIT_RADIUS else WheelDefaults.SELECT_ENTER_RADIUS
        val selectZone = radius >= threshold
        val roots = rootSlots()

        if (!selectZone) {
            if (outerLatched || submenuParentId != null) {
                outerLatched = false
                submenuParentId = null
                outerEngaged = false
            }
            rootHoveredSlot = null
            outerHoveredSlot = null
        } else {
            val rootIndex = WheelGeometry.sectorIndex(xDp, yDp, 8)
            val rootCandidate = roots.firstOrNull { it.enabled && WheelGeometry.gridIndex(it) == rootIndex }
            val latchedParent = if (outerLatched) {
                submenuParentId?.let { id -> roots.firstOrNull { it.id == id && it.enabled && it.children.isNotEmpty() } }
            } else {
                null
            }
            val candidateParent = latchedParent
                ?: rootCandidate?.takeIf { it.enabled && it.children.isNotEmpty() }
            val canOuter = candidateParent != null
            if (!canOuter) {
                outerEngaged = false
            } else if (outerEngaged) {
                if (radius <= WheelDefaults.OUTER_RELEASE_RADIUS) outerEngaged = false
            } else if (radius >= WheelDefaults.OUTER_ENGAGE_RADIUS) {
                outerEngaged = true
            }
            val outerZone = outerEngaged && canOuter
            if (outerZone && candidateParent != null) {
                if (submenuParentId != candidateParent.id) {
                    submenuParentId = candidateParent.id
                    outerLatched = true
                    hapticTicks += 1
                    val target = registry.externalPluginId() ?: candidateParent.pluginId
                    pendingEvents += WheelEvent.SubmenuEntered(
                        seq = nextSeq(),
                        pluginId = target,
                        slotId = candidateParent.id,
                        path = submenuPath(),
                    )
                }
                rootHoveredSlot = candidateParent
                val outerIndex = WheelGeometry.sectorIndex(xDp, yDp, 16)
                outerHoveredSlot = outerSlotsFor(candidateParent)[outerIndex]?.takeIf { it.enabled }
            } else if (outerLatched && submenuParentId != null) {
                rootHoveredSlot = roots.firstOrNull { it.id == submenuParentId && it.enabled }
                outerHoveredSlot = null
            } else {
                outerEngaged = false
                outerHoveredSlot = null
                rootHoveredSlot = rootCandidate
            }
        }

        val nextHover = outerHoveredSlot?.id ?: rootHoveredSlot?.id
        hoveredSlotId = nextHover
        if (nextHover != prevHover) {
            if (nextHover != null) hapticTicks += 1
            pendingEvents += WheelEvent.Hover(
                seq = nextSeq(),
                pluginId = registry.externalPluginId() ?: WheelDefaults.SYSTEM_PLUGIN_ID,
                slotId = nextHover,
            )
        }
        return nextHover != prevHover || prevParent != submenuParentId
    }

    /** 指针在轮盘表面按下：先更新悬停再立即确认（点击即选择）。返回选中的槽位 id。 */
    fun onPointerDown(normX: Float, normY: Float, nowMs: Long): String? {
        if (!opened) return null
        onPointerMove(normX, normY, nowMs)
        return confirm(nowMs)
    }

    /** 确认当前悬停槽位；根槽位带子项且无自身动作时进入外层子菜单。 */
    fun confirm(nowMs: Long): String? {
        if (!opened) return null
        val outer = outerHoveredSlot
        if (outer != null && outer.enabled) return selectSlot(outer, nowMs)
        val root = rootHoveredSlot
        if (root != null && root.enabled) {
            if (root.children.isNotEmpty() && root.action.isBlank()) {
                submenuParentId = root.id
                outerLatched = true
                outerEngaged = true
                outerHoveredSlot = null
                hoveredSlotId = null
                hapticTicks += 1
                val target = registry.externalPluginId() ?: root.pluginId
                pendingEvents += WheelEvent.SubmenuEntered(
                    seq = nextSeq(),
                    pluginId = target,
                    slotId = root.id,
                    path = submenuPath(),
                )
                return null
            }
            if (root.action.isNotBlank()) return selectSlot(root, nowMs)
        }
        cancel(nowMs)
        return null
    }

    private fun selectSlot(slot: WheelSlot, nowMs: Long): String {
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

    /** 按方向扇区直接选择（mock 注入/快捷键）：必要时展开轮盘，悬停最接近该方向的根槽位并确认。 */
    fun selectSector(sector: WheelSector, nowMs: Long): String? {
        if (!opened) {
            if (!open(nowMs, operateMode = false)) return null
        }
        val slots = rootSlots().filter { it.enabled }
        val index = WheelGeometry.gridIndex(WheelSlot(id = "sector", angleDeg = sector.centerAngleDeg))
        val best = slots.firstOrNull { WheelGeometry.gridIndex(it) == index }
            ?: slots.minByOrNull { slot -> kotlin.math.abs(WheelGeometry.gridIndex(slot) - index) }
        if (best == null) {
            cancel(nowMs)
            return null
        }
        val cx = WheelGeometry.slotCenterX(best) / WheelDefaults.SURFACE_WIDTH_DP
        val cy = WheelGeometry.slotCenterY(best) / WheelDefaults.SURFACE_HEIGHT_DP
        onPointerMove(cx, cy, nowMs)
        rootHoveredSlot = best
        hoveredSlotId = best.id
        return confirm(nowMs)
    }

    /** 取消：在外层子菜单内先返回上一级；已在根菜单则取消并收起。 */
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
        h = h * 31 + (rootHoveredSlot?.id?.hashCode() ?: 0)
        h = h * 31 + (outerHoveredSlot?.id?.hashCode() ?: 0)
        h = h * 31 + (submenuParentId?.hashCode() ?: 0)
        h = h * 31 + outerLatched.hashCode()
        if (pointerPresent) {
            h = h * 31 + (pointerNormX * 2000f).toInt()
            h = h * 31 + (pointerNormY * 2000f).toInt()
        }
        h = h * 31 + theme.colors.id.hashCode()
        h = h * 31 + (registry.externalPluginId()?.hashCode() ?: 0)
        h = h * 31 + wheelVisible.hashCode()
        for (slot in rootSlots()) {
            h = h * 31 + slot.id.hashCode()
            h = h * 31 + slot.title.hashCode()
            h = h * 31 + slot.enabled.hashCode()
            h = h * 31 + WheelGeometry.angleDeg(slot).toInt()
            h = h * 31 + (slot.iconId?.hashCode() ?: 0)
            h = h * 31 + slot.children.size
        }
        for ((index, slot) in outerSlots()) {
            h = h * 31 + index
            h = h * 31 + slot.id.hashCode()
            h = h * 31 + slot.title.hashCode()
            h = h * 31 + slot.enabled.hashCode()
        }
        return h
    }

    private fun nextSeq(): Long {
        sequence += 1
        return sequence
    }
}
