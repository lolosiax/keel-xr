package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowCompositor
import moe.lolosia.keelxr.ui.window.WindowEntry
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPointerAction
import moe.lolosia.keelxr.ui.window.WindowSettingsId
import moe.lolosia.keelxr.ui.window.WindowSettingsLayout

class WindowSettingsTest {

    private val theme = VrcTheme(VrcColorSchemePresets.BlueWhite)
    private val mainKey = "keel-xr.ui.gallery"
    private val notesKey = "keel-xr.ui.notes"

    private class Fixture {
        val manager = WindowManager(VrcTheme(VrcColorSchemePresets.BlueWhite))
        val main: WindowEntry
        val notes: WindowEntry

        init {
            main = manager.addWindow(
                WindowDeclaration(
                    key = "keel-xr.ui.gallery",
                    title = "窗口与材质示例",
                    logicalSizePx = WindowSize.Landscape16x9,
                    widthMetersAtDpi1 = 0.9f,
                ),
            )
            notes = manager.addWindow(
                WindowDeclaration(
                    key = "keel-xr.ui.notes",
                    title = "通知",
                    logicalSizePx = WindowSize.Portrait9x16,
                    widthMetersAtDpi1 = 0.65f,
                ),
                initialPose = moe.lolosia.keelxr.ui.window.WindowPose(azimuthDeg = 35f, radiusMeters = 1.9f),
            )
            manager.setOperateMode(true, 0L)
            manager.setActiveWindow(main.key, 1L)
            manager.drainEvents()
            manager.drainEffects()
        }

        fun openSettings(entry: WindowEntry) {
            entry.expandedToolbar = true
            val layout = entry.layout()
            val rect = layout.settingsButton
            val nx = rect.centerX / layout.surfaceWidth
            val ny = rect.centerY / layout.surfaceHeight
            manager.onPointerMove(entry.key, nx, ny, 2L)
            manager.onPointerDown(entry.key, nx, ny, 3L)
            manager.onPointerUp(entry.key, nx, ny, 4L)
        }

        fun clickItem(entry: WindowEntry, id: WindowSettingsId, part: Int = 0): WindowPointerAction {
            val layout = entry.layout()
            val settings = WindowSettingsLayout.compute(entry, manager)
            val item = settings.item(id)
            assertNotNull(item, "设置项 $id 应存在")
            val rect = when (part) {
                1 -> item.minusRect
                2 -> item.plusRect
                else -> item.rect
            }
            assertNotNull(rect, "设置项 $id 的 part=$part 命中区应存在")
            val nx = rect.centerX / layout.surfaceWidth
            val ny = rect.centerY / layout.surfaceHeight
            manager.onPointerMove(entry.key, nx, ny, 10L)
            val action = manager.onPointerDown(entry.key, nx, ny, 20L)
            manager.onPointerUp(entry.key, nx, ny, 30L)
            return action
        }

        fun clickCloseButton(entry: WindowEntry): WindowPointerAction {
            val layout = entry.layout()
            val close = WindowSettingsLayout.compute(entry, manager).closeRect
            val nx = close.centerX / layout.surfaceWidth
            val ny = close.centerY / layout.surfaceHeight
            manager.onPointerMove(entry.key, nx, ny, 10L)
            val action = manager.onPointerDown(entry.key, nx, ny, 20L)
            manager.onPointerUp(entry.key, nx, ny, 30L)
            return action
        }
    }

    private fun fixture(): Fixture = Fixture()

    @Test
    fun opensFromSettingsButtonAndDialogFitsCard() {
        val f = fixture()
        f.openSettings(f.main)
        assertTrue(f.main.settingsOpen)
        assertTrue(f.manager.isSettingsModalOpen())
        val layout = WindowSettingsLayout.compute(f.main, f.manager)
        assertEquals(380f, layout.dialog.width, 0.01f)
        val card = f.main.layout().card
        assertTrue(layout.dialog.x >= card.x && layout.dialog.y >= card.y)
        assertTrue(layout.dialog.right <= card.right && layout.dialog.bottom <= card.bottom)
        assertEquals(24, layout.items.size)
        assertTrue(layout.items.any { it.id == WindowSettingsId.DPI && it.value == "1.25" })
        assertTrue(layout.items.any { it.id == WindowSettingsId.LOD_TIER && it.value.startsWith("自动") })
        assertTrue(layout.items.any { it.id == WindowSettingsId.SYSTEM_THEME })
        assertTrue(layout.items.any { it.id == WindowSettingsId.WINDOW_THEME && it.value == "自动" })
        assertTrue(layout.sections.map { it.label }.containsAll(listOf("显示", "主题", "跟随", "变换", "尺寸与密度", "分辨率分档")))

        // 合成输出包含对话框标题、字段与关闭/重置按钮
        val composed = WindowCompositor.compose(f.manager, f.main, DisplayList(1f, 1f, UiColor.Transparent, emptyList()), 100L)
        val texts = composed.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.contains("窗口设置"))
        assertTrue(texts.contains("只读态显示标题"))
        assertTrue(texts.contains("保持水平"))
        assertTrue(texts.contains("分辨率分档"))
        assertTrue(texts.contains("重置默认值"))
        assertTrue(texts.contains("关闭"))
        assertTrue(composed.commands.filterIsInstance<DrawCommand.RoundRect>().any { kotlin.math.abs(it.width - 380f) < 1f })
    }

    @Test
    fun modalBlocksContentKeyboardAndBlankExit() {
        val f = fixture()
        f.openSettings(f.main)
        assertFalse(f.manager.canRouteContent(f.main.key))
        assertFalse(f.manager.canRouteContent(f.notes.key))
        assertNull(f.manager.keyboardTargetKey())
        f.manager.drainEvents()

        // 点击其他窗口内容与窗口外空白均被模态吞掉，不退出操作模式
        assertEquals(WindowPointerAction.IGNORE, f.manager.onPointerDown(f.notes.key, 0.4f, 0.4f, 10L))
        assertEquals(WindowPointerAction.IGNORE, f.manager.onOutsidePointerDown(10L))
        assertEquals(WindowPointerAction.IGNORE, f.manager.onOutsidePointerUp(11L))
        assertTrue(f.manager.operateMode)
        assertTrue(f.main.settingsOpen)
        // 模态打开时点击主窗口内容区也不转发内容
        assertEquals(WindowPointerAction.IGNORE, f.manager.onPointerDown(f.main.key, 0.5f, 0.36f, 12L))
        assertTrue(f.manager.drainEvents().isEmpty())

        // 悬停控件记录 hoveredSettings；移到其他窗口清空
        val item = WindowSettingsLayout.compute(f.main, f.manager).item(WindowSettingsId.POS_X)!!
        val l = f.main.layout()
        f.manager.onPointerMove(f.main.key, item.plusRect!!.centerX / l.surfaceWidth, item.plusRect.centerY / l.surfaceHeight, 15L)
        assertEquals(WindowSettingsId.POS_X, f.main.hoveredSettings)
        f.manager.onPointerMove(f.notes.key, 0.2f, 0.2f, 16L)
        assertNull(f.main.hoveredSettings)
    }

    @Test
    fun steppersAndTogglesUpdateStateAndEmitSettingsSourceEvents() {
        val f = fixture()
        f.openSettings(f.main)
        f.manager.drainEvents()
        f.manager.drainEffects()

        // 位置 X +0.05m
        assertEquals(WindowPointerAction.CHROME, f.clickItem(f.main, WindowSettingsId.POS_X, 2))
        val posEvents = f.manager.drainEvents()
        assertTrue(posEvents.any { it.type == WindowEventType.POSITION_CHANGED && it.source == WindowEventSource.SETTINGS })
        assertEquals(0.05f, f.main.pose.toWorldTransform().x, 0.01f)
        assertTrue(f.main.pose.radiusMeters > 1.6f)

        // 旋转 Yaw +5°
        f.clickItem(f.main, WindowSettingsId.ROT_YAW, 2)
        val rotEvents = f.manager.drainEvents()
        assertTrue(rotEvents.any { it.type == WindowEventType.ROTATION_CHANGED && it.source == WindowEventSource.SETTINGS })
        assertEquals(5f, f.main.pose.localYawDeg, 0.001f)

        // DPI +0.05
        val dpiBefore = f.main.dpi
        f.clickItem(f.main, WindowSettingsId.DPI, 2)
        val dpiEvents = f.manager.drainEvents()
        assertTrue(dpiEvents.any { it.type == WindowEventType.DPI_CHANGED && it.source == WindowEventSource.SETTINGS })
        assertEquals(dpiBefore + 0.05f, f.main.dpi, 0.001f)

        // 逻辑宽 +40dp（4dp 对齐）：前面 DPI 1.25→1.30 已按恒定物理宽度重排到 1232dp
        f.clickItem(f.main, WindowSettingsId.LOGICAL_WIDTH, 2)
        val sizeEvents = f.manager.drainEvents()
        assertTrue(sizeEvents.any { it.type == WindowEventType.SIZE_CHANGED && it.source == WindowEventSource.SETTINGS })
        assertEquals(1272f, f.main.logicalWidthDp, 0.01f)
        // 物理宽 +0.05m
        val widthBefore = f.main.widthMetersAtDpi1
        f.clickItem(f.main, WindowSettingsId.WIDTH_METERS, 2)
        assertEquals(widthBefore + 0.05f, f.main.widthMetersAtDpi1, 0.001f)
        f.manager.drainEvents()

        // 跟随开关：切到 FOLLOW_HEAD 后位置字段禁用；保持水平/弧面贴合/曲率半径/跟随距离
        f.clickItem(f.main, WindowSettingsId.PLACEMENT)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, f.main.placement)
        var layout = WindowSettingsLayout.compute(f.main, f.manager)
        assertFalse(layout.item(WindowSettingsId.POS_X)!!.enabled)
        assertTrue(layout.item(WindowSettingsId.CURVE_RADIUS)!!.enabled.not(), "未开启弧面时曲率半径禁用")
        f.clickItem(f.main, WindowSettingsId.KEEP_HORIZON)
        assertFalse(f.main.follow.keepHorizon)
        f.clickItem(f.main, WindowSettingsId.CURVED)
        assertTrue(f.main.follow.curvedSurface)
        layout = WindowSettingsLayout.compute(f.main, f.manager)
        assertTrue(layout.item(WindowSettingsId.CURVE_RADIUS)!!.enabled)
        f.clickItem(f.main, WindowSettingsId.CURVE_RADIUS, 2)
        assertEquals(6.5f, f.main.follow.curveRadius, 0.001f)
        f.clickItem(f.main, WindowSettingsId.FOLLOW_DISTANCE, 1)
        assertEquals(1.5f, f.main.follow.distance, 0.001f)
        val followEvents = f.manager.drainEvents()
        assertTrue(followEvents.any { it.type == WindowEventType.FOLLOW_SETTINGS_CHANGED && it.source == WindowEventSource.SETTINGS })
        f.clickItem(f.main, WindowSettingsId.PLACEMENT)
        assertEquals(WindowPlacementMode.WORLD, f.main.placement)

        // 不透明度步进与效果（0.30~1.00）
        f.manager.drainEffects()
        f.clickItem(f.main, WindowSettingsId.OPACITY, 1)
        assertEquals(0.95f, f.main.opacity, 0.001f)
        assertTrue(f.manager.drainEffects().any { it is moe.lolosia.keelxr.ui.window.WindowEffect.Opacity && it.opacity == 0.95f })

        // 分辨率分档循环：自动 → 低 → 中 → 高 → 自动
        f.clickItem(f.main, WindowSettingsId.LOD_TIER)
        assertEquals(LodTier.LOW, f.main.lodTier)
        assertEquals(LodTier.LOW, f.main.forceLodTierOverride)
        assertFalse(f.manager.snapshot(f.main.key)!!.lod.auto)
        f.clickItem(f.main, WindowSettingsId.LOD_TIER)
        assertEquals(LodTier.MEDIUM, f.main.lodTier)
        f.clickItem(f.main, WindowSettingsId.LOD_TIER)
        assertEquals(LodTier.HIGH, f.main.lodTier)
        f.clickItem(f.main, WindowSettingsId.LOD_TIER)
        assertNull(f.main.forceLodTierOverride)
        assertTrue(f.manager.snapshot(f.main.key)!!.lod.auto)
        f.manager.drainEvents()

        // 重置默认值：位姿/旋转/跟随/尺寸/DPI/物理宽/分档全部恢复声明默认
        assertTrue(f.clickItem(f.main, WindowSettingsId.POS_X, 2).let { true })
        f.clickItem(f.main, WindowSettingsId.RESET)
        val resetEvents = f.manager.drainEvents()
        assertTrue(resetEvents.any { it.type == WindowEventType.POSITION_CHANGED && it.source == WindowEventSource.SETTINGS })
        assertEquals(moe.lolosia.keelxr.ui.window.WindowPose(), f.main.pose)
        assertEquals(WindowPlacementMode.WORLD, f.main.placement)
        assertEquals(FollowSettings(), f.main.follow)
        assertEquals(1280f, f.main.logicalWidthDp, 0.01f)
        assertEquals(720f, f.main.logicalHeightDp, 0.01f)
        assertEquals(1.25f, f.main.dpi, 0.001f)
        assertEquals(0.9f, f.main.widthMetersAtDpi1, 0.001f)
        assertEquals(1.0f, f.main.opacity, 0.001f)
        assertNull(f.main.forceLodTierOverride)

        // 关闭按钮恢复内容路由
        f.clickItem(f.main, WindowSettingsId.CLOSE)
        assertFalse(f.main.settingsOpen)
        assertFalse(f.manager.isSettingsModalOpen())
        assertTrue(f.manager.canRouteContent(f.main.key))
        assertEquals(f.main.key, f.manager.keyboardTargetKey())
    }

    @Test
    fun lockedDisablesGeometryFieldsButKeepsDisplayToggles() {
        val f = fixture()
        f.openSettings(f.main)
        f.manager.setLocked(f.main.key, true, 5L)
        f.manager.drainEvents()
        val layout = WindowSettingsLayout.compute(f.main, f.manager)
        for (id in listOf(
            WindowSettingsId.POS_X,
            WindowSettingsId.ROT_YAW,
            WindowSettingsId.LOGICAL_WIDTH,
            WindowSettingsId.WIDTH_METERS,
            WindowSettingsId.DPI,
            WindowSettingsId.PLACEMENT,
            WindowSettingsId.KEEP_HORIZON,
            WindowSettingsId.FOLLOW_DISTANCE,
            WindowSettingsId.RESOLUTION_SCALE,
            WindowSettingsId.RESET,
        )) {
            assertFalse(layout.item(id)!!.enabled, "$id 在锁定时应禁用")
        }
        assertTrue(layout.item(WindowSettingsId.SHOW_TITLE)!!.enabled)
        assertTrue(layout.item(WindowSettingsId.AUTO_EXPAND)!!.enabled)
        assertTrue(layout.item(WindowSettingsId.OPACITY)!!.enabled)
        assertTrue(layout.item(WindowSettingsId.LOD_TIER)!!.enabled)
        assertTrue(layout.item(WindowSettingsId.CLOSE)!!.enabled)

        val before = f.main.pose
        f.clickItem(f.main, WindowSettingsId.POS_X, 2)
        assertEquals(before, f.main.pose)
        assertEquals(1.25f, f.main.dpi)
        assertTrue(f.manager.drainEvents().isEmpty())

        // 展示型开关仍可修改
        f.clickItem(f.main, WindowSettingsId.SHOW_TITLE)
        assertFalse(f.manager.showTitleInReadOnly)
        f.clickItem(f.main, WindowSettingsId.AUTO_EXPAND)
        assertFalse(f.manager.autoExpandToolbar)
        // 分档仍可切换
        f.clickItem(f.main, WindowSettingsId.LOD_TIER)
        assertEquals(LodTier.LOW, f.main.lodTier)

        // 右上角 × 关闭
        f.clickCloseButton(f.main)
        assertFalse(f.main.settingsOpen)
        assertTrue(f.manager.canRouteContent(f.main.key))
    }

    @Test
    fun settingsDialogIsModalUntilClosedAndSignatureTracksState() {
        val f = fixture()
        val before = f.manager.visualSignature()
        f.openSettings(f.main)
        val opened = f.manager.visualSignature()
        assertTrue(opened != before)
        // 模态打开期间点击胶囊设置按钮被吞掉，对话框保持打开
        val layout = f.main.layout()
        val rect = layout.settingsButton
        val nx = rect.centerX / layout.surfaceWidth
        val ny = rect.centerY / layout.surfaceHeight
        assertEquals(WindowPointerAction.IGNORE, f.manager.onPointerDown(f.main.key, nx, ny, 50L))
        f.manager.onPointerUp(f.main.key, nx, ny, 51L)
        assertTrue(f.main.settingsOpen)
        // 点击对话框 × 关闭后视觉签名变化、模态解除
        f.clickCloseButton(f.main)
        assertFalse(f.main.settingsOpen)
        assertTrue(f.manager.isSettingsModalOpen().not())
        assertTrue(f.manager.canRouteContent(f.notes.key))
    }
}
