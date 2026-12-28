package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelHostMode
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.wheel.WheelDefaults
import moe.lolosia.keelxr.ui.wheel.WheelGeometry
import moe.lolosia.keelxr.ui.wheel.WheelManager
import moe.lolosia.keelxr.ui.wheel.WheelRegistry

class WheelSystemTest {

    private val theme = VrcTheme(VrcColorSchemePresets.BlueWhite)

    private fun demoSlot(
        id: String,
        title: String = "静音",
        sector: WheelSector? = null,
        action: String = "toggleMute",
        payload: String = "",
        order: Int = 0,
        visible: Boolean = true,
        enabled: Boolean = true,
        angleDeg: Float? = null,
        children: List<WheelSlot> = emptyList(),
    ) = WheelSlot(
        id = id,
        pluginId = "keel-plugin-xr-ui",
        title = title,
        sector = sector,
        angleDeg = angleDeg,
        iconId = "speaker",
        order = order,
        visible = visible,
        enabled = enabled,
        action = action,
        payload = payload,
        children = children,
    )

    private fun managerWithDemoSlots(): WheelManager {
        val manager = WheelManager(theme)
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "keel-plugin-xr-ui",
                slots = listOf(
                    demoSlot("keel-plugin-xr-ui.mute", sector = WheelSector.RIGHT, payload = "on"),
                    demoSlot("keel-plugin-xr-ui.reset", title = "复位", sector = WheelSector.UP, action = "reset", order = 1),
                ),
            ),
        )
        manager.drainEvents()
        return manager
    }

    private fun pointerAt(slot: WheelSlot): Pair<Float, Float> =
        (WheelGeometry.slotCenterX(slot) / WheelDefaults.SURFACE_WIDTH_DP) to
            (WheelGeometry.slotCenterY(slot) / WheelDefaults.SURFACE_HEIGHT_DP)

    @Test
    fun registryKeepsSystemLeftSectorAndAssignsFreeSectors() {
        val registry = WheelRegistry()
        registry.update(
            WheelDeclaration(
                pluginId = "p1",
                slots = listOf(
                    WheelSlot(id = "p1.operate", pluginId = "p1", title = "抢占左", sector = WheelSector.LEFT, order = 0),
                    WheelSlot(id = "p1.mute", pluginId = "p1", title = "静音", sector = WheelSector.RIGHT, order = 0),
                    WheelSlot(id = "p1.auto1", pluginId = "p1", title = "自动一", order = 1),
                    WheelSlot(id = "p1.auto2", pluginId = "p1", title = "自动二", order = 2),
                    WheelSlot(id = "p1.hidden", pluginId = "p1", title = "隐藏", sector = WheelSector.DOWN, visible = false, order = 0),
                ),
            ),
        )
        val resolved = registry.resolved()
        val ids = resolved.map { it.id }
        assertEquals(WheelDefaults.OPERATE_SLOT_ID, ids.first())
        assertEquals(WheelSector.LEFT, resolved.first().sector)
        assertEquals("只读模式", resolved.first().title)
        // 冲突的左扇区被拒绝，不抢系统内置槽位
        assertTrue("p1.operate" in registry.lastRejected())
        assertEquals(WheelSector.RIGHT, resolved.first { it.id == "p1.mute" }.sector)
        // 自动分配按 LEFT→UP→DOWN…，LEFT 已被系统占用，auto 得到 UP/DOWN；隐藏槽位不占位
        assertEquals(WheelSector.UP, resolved.first { it.id == "p1.auto1" }.sector)
        assertEquals(WheelSector.DOWN, resolved.first { it.id == "p1.auto2" }.sector)
        assertFalse(ids.contains("p1.hidden"))
    }

    @Test
    fun disabledSlotStaysVisibleButCannotTrigger() {
        val manager = WheelManager(theme)
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "p",
                slots = listOf(demoSlot("p.mute", sector = WheelSector.RIGHT, enabled = false)),
            ),
        )
        manager.open(0)
        val slot = manager.resolvedSlots().first { it.id == "p.mute" }
        val (nx, ny) = pointerAt(slot)
        // 禁用槽位不可悬停，指针落在其卡片上也不命中
        manager.onPointerMove(nx, ny, 10)
        assertNull(manager.hoveredSlotId)
        assertNull(manager.confirm(20))
        assertFalse(manager.opened)
        // 仍参与布局（渲染时可见且带禁用样式）
        assertEquals(2, manager.resolvedSlots().size)
    }

    @Test
    fun holdWheelKeyOpensHoverAndReleaseSelects() {
        val manager = managerWithDemoSlots()
        manager.onWheelKey(true, 0, operateMode = false)
        assertTrue(manager.opened)
        assertTrue(manager.openedByHold)
        val events = manager.drainEvents()
        assertTrue(events.any { it is WheelEvent.Opened })

        val mute = manager.resolvedSlots().first { it.id == "keel-plugin-xr-ui.mute" }
        val (nx, ny) = pointerAt(mute)
        assertTrue(manager.onPointerMove(nx, ny, 10))
        assertEquals(mute.id, manager.hoveredSlotId)
        assertTrue(manager.takeHapticTicks() >= 1)
        // 同一槽位重复移动不重复触发
        assertFalse(manager.onPointerMove(nx, ny, 20))
        assertEquals(0, manager.takeHapticTicks())

        manager.onWheelKey(false, 30, operateMode = false)
        assertFalse(manager.opened)
        val drained = manager.drainEvents()
        val selected = drained.filterIsInstance<WheelEvent.SlotSelected>().firstOrNull()
        assertNotNull(selected)
        assertEquals("keel-plugin-xr-ui.mute", selected.slotId)
        assertEquals("toggleMute", selected.action)
        assertEquals("on", selected.payload)
        assertEquals("keel-plugin-xr-ui", selected.pluginId)
        assertTrue(drained.any { it is WheelEvent.Closed && it.reason == "select" })
    }

    @Test
    fun holdWheelKeyWithoutHoverCancels() {
        val manager = managerWithDemoSlots()
        manager.onWheelKey(true, 0)
        manager.drainEvents()
        manager.onWheelKey(false, 20)
        assertFalse(manager.opened)
        val events = manager.drainEvents()
        assertTrue(events.any { it is WheelEvent.Cancel })
        assertTrue(events.any { it is WheelEvent.Closed && it.reason == "cancel" })
    }

    @Test
    fun systemSlotSelectRequestsReadOnlyToggle() {
        val manager = managerWithDemoSlots()
        manager.onWheelKey(true, 0)
        val operate = manager.resolvedSlots().first { it.id == WheelDefaults.OPERATE_SLOT_ID }
        val (nx, ny) = pointerAt(operate)
        manager.onPointerMove(nx, ny, 10)
        assertEquals(operate.id, manager.hoveredSlotId)
        manager.onXKey(20)
        assertFalse(manager.opened)
        val selected = manager.drainEvents().filterIsInstance<WheelEvent.SlotSelected>().single()
        assertEquals(WheelDefaults.OPERATE_SLOT_ID, selected.slotId)
        assertEquals(WheelDefaults.OPERATE_ACTION, selected.action)
        assertEquals(WheelDefaults.SYSTEM_PLUGIN_ID, selected.pluginId)
    }

    @Test
    fun xKeyAndWheelKeyOpenWheelRegardlessOfOperateMode() {
        val manager = managerWithDemoSlots()
        // 空闲按 X → 展开轮盘
        assertTrue(manager.onXKey(0, operateMode = false))
        assertTrue(manager.opened)
        manager.drainEvents()
        // 轮盘内 X → 死区确认即取消
        manager.onXKey(10, operateMode = false)
        assertFalse(manager.opened)
        assertTrue(manager.drainEvents().any { it is WheelEvent.Cancel })

        // 交互态按 X 同样只展开轮盘，不再直接请求退出交互态
        manager.drainEvents()
        assertTrue(manager.onXKey(20, operateMode = true))
        assertTrue(manager.opened)
        assertFalse(manager.drainEvents().any { it is WheelEvent.OperateToggle })

        // 交互态/只读态下按住轮盘键都能展开轮盘
        manager.onWheelKey(false, 30, operateMode = true)
        manager.close(35)
        manager.onWheelKey(true, 40, operateMode = true)
        assertTrue(manager.opened)
    }

    @Test
    fun pointerClickAndSelectSectorInject() {
        val manager = managerWithDemoSlots()
        manager.open(0)
        val reset = manager.resolvedSlots().first { it.id == "keel-plugin-xr-ui.reset" }
        val (nx, ny) = pointerAt(reset)
        assertEquals("keel-plugin-xr-ui.reset", manager.onPointerDown(nx, ny, 10))
        assertFalse(manager.opened)

        // 按扇区注入选择（mock /wheel select）：自动展开并触发
        manager.drainEvents()
        assertEquals("keel-plugin-xr-ui.mute", manager.selectSector(WheelSector.RIGHT, 20))
        assertFalse(manager.opened)
        assertEquals("keel-plugin-xr-ui.mute", manager.lastSelectedSlotId)
        assertEquals(20L, manager.lastSelectionMs)
    }

    @Test
    fun externalModeHidesDefaultUiButStreamsEvents() {
        val manager = WheelManager(theme)
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "vrc-panel",
                mode = WheelHostMode.EXTERNAL,
                slots = listOf(demoSlot("ext.mute", sector = WheelSector.RIGHT, payload = "x")),
            ),
        )
        manager.updateDeclaration(WheelDeclaration(pluginId = "keel-plugin-xr-ui", slots = listOf(demoSlot("other.up", sector = WheelSector.UP))))
        manager.drainEvents()
        manager.open(0)
        assertNull(manager.renderList(0), "EXTERNAL 模式下系统不渲染默认轮盘 UI")
        val slot = manager.resolvedSlots().first { it.id == "ext.mute" }
        val (nx, ny) = pointerAt(slot)
        manager.onPointerMove(nx, ny, 10)
        manager.confirm(20)
        val events = manager.drainEvents()
        assertTrue(events.filterIsInstance<WheelEvent.Opened>().any { it.pluginId == "vrc-panel" })
        assertTrue(events.filterIsInstance<WheelEvent.Hover>().any { it.slotId == "ext.mute" && it.pluginId == "vrc-panel" })
        assertTrue(events.filterIsInstance<WheelEvent.SlotSelected>().any { it.pluginId == "vrc-panel" && it.action == "toggleMute" })
        assertTrue(events.filterIsInstance<WheelEvent.Closed>().any { it.pluginId == "vrc-panel" })
    }

    @Test
    fun compositorDrawsThemedWheelWithHoverHighlight() {
        val manager = managerWithDemoSlots()
        assertNull(manager.renderList(0), "收起时不产生渲染输出")
        manager.open(0)
        val list = manager.renderList(0)
        assertNotNull(list)
        assertEquals(WheelDefaults.SURFACE_WIDTH_DP, list.width)
        assertEquals(WheelDefaults.SURFACE_HEIGHT_DP, list.height)
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text == "轮盘" })
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text == "只读模式" })
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text == "静音" })
        val idleCount = list.commands.size

        val mute = manager.resolvedSlots().first { it.id == "keel-plugin-xr-ui.mute" }
        val (nx, ny) = pointerAt(mute)
        manager.onPointerMove(nx, ny, 10)
        val hovered = manager.renderList(10)
        assertNotNull(hovered)
        // 悬停：中心标题切到槽位标题、出现确认提示、命令数量增加（引导线等）
        assertTrue(hovered.commands.any { it is DrawCommand.Text && it.text == "静音" && it.fontSize == WheelDefaults.HUB_TITLE_FONT })
        assertTrue(hovered.commands.any { it is DrawCommand.Text && it.text == "松开 / X 确认" })
        assertTrue(hovered.commands.size > idleCount)

        // 主题切换：暗色主题输出不同配色但结构一致
        manager.theme = VrcTheme(VrcColorSchemePresets.VrcBlueBlack)
        val dark = manager.renderList(10)
        assertNotNull(dark)
        val idleColors = list.commands.filterIsInstance<DrawCommand.RoundRect>().first().fill
        val darkColors = dark.commands.filterIsInstance<DrawCommand.RoundRect>().first().fill
        assertTrue(idleColors != darkColors)
    }

    @Test
    fun visualSignatureTracksHoverAndSlotUpdates() {
        val manager = managerWithDemoSlots()
        manager.open(0)
        val base = manager.visualSignature()
        val mute = manager.resolvedSlots().first { it.id == "keel-plugin-xr-ui.mute" }
        val (nx, ny) = pointerAt(mute)
        manager.onPointerMove(nx, ny, 10)
        val hovered = manager.visualSignature()
        assertTrue(hovered != base)
        // 更新槽位显隐（hidden 不占位）
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "keel-plugin-xr-ui",
                slots = listOf(demoSlot("keel-plugin-xr-ui.mute", sector = WheelSector.RIGHT, visible = false)),
            ),
        )
        assertTrue(manager.visualSignature() != hovered)
        assertNull(manager.hoveredSlotId)
        assertTrue(manager.resolvedSlots().none { it.id == "keel-plugin-xr-ui.mute" })
        // 声明更新事件写入事件流
        assertTrue(manager.drainEvents().any { it is WheelEvent.DeclarationUpdated })
    }

    @Test
    fun submenuSlotsResolveChildrenAndEnterSelectBackFlow() {
        val manager = WheelManager(theme)
        val children = listOf(
            demoSlot("keel-plugin-xr-ui.more.shot", title = "截图", action = "demo.screenshot", order = 0),
            demoSlot("keel-plugin-xr-ui.more.deep", title = "更深", order = 1, children = listOf(
                demoSlot("keel-plugin-xr-ui.more.deep.a", title = "末级", action = "demo.leaf"),
            )),
        )
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "keel-plugin-xr-ui",
                slots = listOf(
                    demoSlot("keel-plugin-xr-ui.mute", sector = WheelSector.RIGHT),
                    demoSlot(
                        "keel-plugin-xr-ui.more",
                        title = "更多",
                        sector = WheelSector.UP,
                        action = "",
                        children = children,
                        order = 1,
                    ),
                ),
            ),
        )
        manager.drainEvents()
        val rootMore = manager.resolvedSlots().first { it.id == "keel-plugin-xr-ui.more" }
        assertEquals(2, rootMore.children.size)
        // 子菜单内部独立分配空扇区：LEFT → UP
        assertEquals(WheelSector.LEFT, rootMore.children[0].sector)
        assertEquals("keel-plugin-xr-ui.more.shot", rootMore.children[0].id)
        assertEquals(WheelSector.UP, rootMore.children[1].sector)
        assertEquals(1, rootMore.children[1].children.size)

        manager.open(0)
        val (mx, my) = pointerAt(rootMore)
        manager.onPointerMove(mx, my, 10)
        assertEquals("keel-plugin-xr-ui.more", manager.rootHoveredSlot?.id)
        // 无自身动作但含子项的根槽位：确认后进入外层子菜单而不是触发
        assertNull(manager.confirm(20))
        assertTrue(manager.opened)
        assertEquals(listOf("keel-plugin-xr-ui.more"), manager.submenuPath())
        assertEquals("更多", manager.parentTitle())
        assertNull(manager.hoveredSlotId)
        val entered = manager.drainEvents().filterIsInstance<WheelEvent.SubmenuEntered>().single()
        assertEquals("keel-plugin-xr-ui.more", entered.slotId)
        assertEquals(listOf("keel-plugin-xr-ui.more"), entered.path)
        val list = manager.renderList(25)
        assertNotNull(list)
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text == "截图" })
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text == "更多" && it.fontSize == WheelDefaults.HUB_TITLE_FONT })
        assertTrue(list.commands.any { it is DrawCommand.Text && it.text.contains("向外滑动展开子项") })

        // 外层空区按 X → 回到根层（不关闭轮盘）
        manager.onXKey(30)
        assertTrue(manager.opened)
        assertTrue(manager.submenuPath().isEmpty())
        val exited = manager.drainEvents().filterIsInstance<WheelEvent.SubmenuExited>().single()
        assertTrue(exited.path.isEmpty())

        // 从根槽位向外滑动进入外层，悬停子项并确认 → 触发子项 action 并收起
        manager.onPointerMove(mx, my, 40)
        val shot = rootMore.children.first()
        val outerIndex = manager.outerSlots().entries.first { it.value.id == shot.id }.key
        val ox = WheelGeometry.outerCenterX(outerIndex) / WheelDefaults.SURFACE_WIDTH_DP
        val oy = WheelGeometry.outerCenterY(outerIndex) / WheelDefaults.SURFACE_HEIGHT_DP
        manager.onPointerMove(ox, oy, 60)
        assertEquals("keel-plugin-xr-ui.more.shot", manager.outerHoveredSlot?.id)
        assertEquals("keel-plugin-xr-ui.more.shot", manager.hoveredSlotId)
        assertEquals("keel-plugin-xr-ui.more.shot", manager.confirm(70))
        assertFalse(manager.opened)
        val selected = manager.drainEvents().filterIsInstance<WheelEvent.SlotSelected>().single()
        assertEquals("demo.screenshot", selected.action)

        // 按住轮盘键在带子项的根槽位上松开：按默认子项触发并收起
        manager.onWheelKey(true, 100)
        manager.onPointerMove(mx, my, 110)
        manager.onWheelKey(false, 140)
        assertFalse(manager.opened)
        assertEquals("keel-plugin-xr-ui.more.shot", manager.lastSelectedSlotId)

        // 按扇区注入：带子项且无自身动作的根槽位进入外层；cancel 先退回根层，再取消才关闭
        assertNull(manager.selectSector(WheelSector.UP, 160))
        assertTrue(manager.opened)
        assertEquals(listOf("keel-plugin-xr-ui.more"), manager.submenuPath())
        manager.cancel(170)
        assertTrue(manager.opened)
        assertTrue(manager.submenuPath().isEmpty())
        manager.cancel(180)
        assertFalse(manager.opened)
    }

    @Test
    fun wheelVisibilityAndSystemOperateToggleAreSettingsControlled() {
        val manager = managerWithDemoSlots()
        manager.setVisible(false)
        assertFalse(manager.open(0))
        manager.setVisible(true)
        assertTrue(manager.open(10))
        assertNotNull(manager.renderList(10))
        manager.setVisible(false)
        assertFalse(manager.opened)
        assertNull(manager.renderList(20))

        // 关闭系统内置左扇区后，左扇区可被插件注册占用
        manager.setSystemOperateEnabled(false)
        manager.updateDeclaration(
            WheelDeclaration(
                pluginId = "vrc-panel",
                slots = listOf(demoSlot("vrcp.mute", title = "静音", sector = WheelSector.LEFT, action = "toggleMute")),
            ),
        )
        val left = manager.resolvedSlots().firstOrNull { it.id == "vrcp.mute" }
        assertNotNull(left)
        assertEquals(WheelSector.LEFT, left.sector)
    }
}
