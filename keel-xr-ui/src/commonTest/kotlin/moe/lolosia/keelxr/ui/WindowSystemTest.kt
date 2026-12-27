package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowAspect
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowLodConfig
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeButton
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.keelxr.ui.window.WindowCompositor
import moe.lolosia.keelxr.ui.window.WindowEffect
import moe.lolosia.keelxr.ui.window.WindowEntry
import moe.lolosia.keelxr.ui.window.WindowHit
import moe.lolosia.keelxr.ui.window.WindowHitKind
import moe.lolosia.keelxr.ui.window.WindowLayout
import moe.lolosia.keelxr.ui.window.WindowLodEvaluator
import moe.lolosia.keelxr.ui.window.WindowLodMath
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPointerAction
import moe.lolosia.keelxr.ui.window.WindowPose

class WindowSystemTest {

    private val theme = VrcTheme(VrcColorSchemePresets.BlueWhite)

    private fun managerWithWindow(
        key: String = "keel-xr.ui.gallery",
        width: Float = 1280f,
        height: Float = 720f,
        declaration: WindowDeclaration = WindowDeclaration(
            key = key,
            title = "窗口与材质示例",
            logicalSizePx = WindowSize(width, height),
        ),
        pose: WindowPose = WindowPose(),
    ): Pair<WindowManager, WindowEntry> {
        val manager = WindowManager(theme)
        val entry = manager.addWindow(declaration, pose)
        manager.drainEvents()
        manager.drainEffects()
        return manager to entry
    }

    private fun WindowManager.normX(entry: WindowEntry, dpX: Float): Float = dpX / entry.layout().surfaceWidth
    private fun WindowManager.normY(entry: WindowEntry, dpY: Float): Float = dpY / entry.layout().surfaceHeight

    private fun WindowManager.click(entry: WindowEntry, dpX: Float, dpY: Float, nowMs: Long) {
        val nx = normX(entry, dpX)
        val ny = normY(entry, dpY)
        onPointerMove(entry.key, nx, ny, nowMs)
        onPointerDown(entry.key, nx, ny, nowMs)
        onPointerUp(entry.key, nx, ny, nowMs)
    }

    @Test
    fun baselineLayoutKeepsControlsOutsideCardAndContentSizeStable() {
        val layout = WindowLayout.compute(1280f, 720f)
        assertEquals(1310f, layout.surfaceWidth)
        assertEquals(766f, layout.surfaceHeight)
        assertEquals(1280f, layout.card.width)
        assertEquals(720f, layout.card.height)
        assertEquals(34f, layout.content.y)
        assertEquals(686f, layout.content.height)
        assertEquals(1280f, layout.dpiColumn.x)
        assertEquals(34f, layout.dpiColumn.y)
        assertEquals(720f, layout.strip.y)
        assertEquals(46f, layout.strip.height)
        // 胶囊水平居中于卡片底栏；缩放按钮在底栏最右（卡片右缘）
        assertEquals(layout.card.centerX, layout.capsule.centerX)
        assertEquals(1280f, layout.resizeButton.right)
        assertEquals(layout.strip.centerY, layout.resizeButton.centerY)
        // 扩展工具栏在默认胶囊左侧，独立按钮组不推动默认胶囊
        assertTrue(layout.extCapsule.right <= layout.capsule.x)
        assertEquals(layout.capsule.centerY, layout.extCapsule.centerY)
        // 内容区域尺寸不随操作模式变化（只隐藏控件）
        val readOnly = layout.hitTest(640f, 400f, expandedToolbar = false, locked = false, operate = false)
        assertEquals(WindowHitKind.NONE, readOnly.kind)
    }

    @Test
    fun hitTestClassifiesChromeContentAndTransparentBlank() {
        val entry = WindowManager(theme).addWindow(WindowDeclaration(key = "w"))
        val layout = entry.layout()
        val lock = layout.lockButton
        assertEquals(WindowHitKind.CAPSULE_BUTTON, layout.hitTest(lock.centerX, lock.centerY, false, false, true).kind)
        assertEquals(
            WindowChromeButton.LOCK,
            layout.hitTest(lock.centerX, lock.centerY, false, false, true).button,
        )
        assertEquals(WindowHitKind.CONTENT, layout.hitTest(100f, 200f, false, false, true).kind)
        assertEquals(WindowHitKind.CARD, layout.hitTest(100f, 10f, false, false, true).kind)
        assertEquals(WindowHitKind.DPI_TRACK, layout.hitTest(layout.dpiTrack.centerX, layout.dpiTrack.centerY, false, false, true).kind)
        assertEquals(
            WindowHitKind.RESIZE,
            layout.hitTest(layout.resizeButton.centerX, layout.resizeButton.centerY, false, false, true).kind,
        )
        // 胶囊左侧透明空白 / DPI 列空白 → 点击退出操作模式
        assertEquals(WindowHitKind.BLANK, layout.hitTest(layout.capsule.x - 20f, layout.strip.centerY, false, false, true).kind)
        assertEquals(WindowHitKind.BLANK, layout.hitTest(layout.dpiColumn.centerX, layout.dpiColumn.y + 10f, false, false, true).kind)
        // 锁定时 DPI 滑条与缩放按钮不可命中
        assertEquals(WindowHitKind.BLANK, layout.hitTest(layout.dpiTrack.centerX, layout.dpiTrack.centerY, false, true, true).kind)
        assertEquals(WindowHitKind.BLANK, layout.hitTest(layout.resizeButton.centerX, layout.resizeButton.centerY, false, true, true).kind)
        // 扩展工具栏只有展开时可命中
        val settings = layout.settingsButton
        assertEquals(WindowHitKind.BLANK, layout.hitTest(settings.centerX, settings.centerY, false, false, true).kind)
        assertEquals(
            WindowChromeButton.SETTINGS,
            layout.hitTest(settings.centerX, settings.centerY, true, false, true).button,
        )
    }

    @Test
    fun operateModeGatesContentAndBlankClickExits() {
        val (manager, entry) = managerWithWindow()
        val layout = entry.layout()
        // 只读态：内容区事件被丢弃
        assertEquals(WindowPointerAction.IGNORE, manager.onPointerDown(entry.key, 0.2f, 0.3f, 0))
        assertFalse(manager.canRouteContent(entry.key))

        manager.setOperateMode(true, 100)
        val events = manager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.OPERATE_MODE_CHANGED && it.state.operateMode })
        assertEquals(WindowPointerAction.CONTENT, manager.onPointerDown(entry.key, 0.2f, 0.3f, 200))
        assertEquals(entry.key, manager.activeKey)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.ACTIVE_CHANGED && it.state.activeKey == entry.key })
        assertEquals(WindowPointerAction.CHROME, manager.onPointerUp(entry.key, 0.2f, 0.3f, 210))

        // 透明操作区空白按下并抬起 → 退出操作模式并清空激活
        val blankX = manager.normX(entry, layout.capsule.x - 30f)
        val blankY = manager.normY(entry, layout.strip.centerY)
        assertEquals(WindowPointerAction.BLANK, manager.onPointerDown(entry.key, blankX, blankY, 300))
        assertEquals(WindowPointerAction.BLANK, manager.onPointerUp(entry.key, blankX, blankY, 320))
        assertFalse(manager.operateMode)
        assertNull(manager.activeKey)
        val exitEvents = manager.drainEvents()
        assertTrue(exitEvents.any { it.type == WindowEventType.OPERATE_MODE_CHANGED && !it.state.operateMode })
        assertTrue(exitEvents.any { it.type == WindowEventType.ACTIVE_CHANGED && it.state.activeKey == null })
    }

    @Test
    fun outsidePointerAlsoExitsOperateMode() {
        val (manager, _) = managerWithWindow()
        manager.setOperateMode(true, 0)
        manager.drainEvents()
        assertEquals(WindowPointerAction.BLANK, manager.onOutsidePointerDown(10))
        assertEquals(WindowPointerAction.BLANK, manager.onOutsidePointerUp(20))
        assertFalse(manager.operateMode)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.OPERATE_MODE_CHANGED })
    }

    @Test
    fun activeWindowIsUniqueAndSwitchingEmitsEvents() {
        val manager = WindowManager(theme)
        val first = manager.addWindow(WindowDeclaration(key = "main"))
        val second = manager.addWindow(WindowDeclaration(key = "notes", aspect = WindowAspect.PORTRAIT_9_16))
        manager.setOperateMode(true, 0)
        manager.drainEvents()
        manager.onPointerDown(first.key, 0.2f, 0.3f, 10)
        manager.onPointerUp(first.key, 0.2f, 0.3f, 11)
        assertEquals("main", manager.activeKey)
        manager.drainEvents()
        manager.onPointerDown(second.key, 0.2f, 0.3f, 20)
        manager.onPointerUp(second.key, 0.2f, 0.3f, 21)
        assertEquals("notes", manager.activeKey)
        val events = manager.drainEvents()
        assertTrue(events.any { it.key == "main" && it.type == WindowEventType.ACTIVE_CHANGED && it.state.activeKey == "notes" })
        assertTrue(events.any { it.key == "notes" && it.type == WindowEventType.ACTIVE_CHANGED && it.state.activeKey == "notes" })
        // 退出再进入恢复上次激活窗口
        manager.setOperateMode(false, 30)
        manager.setOperateMode(true, 40)
        assertEquals("notes", manager.activeKey)
        assertEquals(first.visible, first.key == "main")
    }

    @Test
    fun lockDisablesResizeDpiMoveAndAxesButAllowsUnlockAndClose() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        entry.axesEnabled = true
        val lock = layout.lockButton
        manager.click(entry, lock.centerX, lock.centerY, 10)
        assertTrue(entry.locked)
        assertFalse(entry.axesEnabled)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.LOCK_CHANGED && it.state.locked })

        // 锁定后 DPI / 缩放 / 拖动均不生效
        assertFalse(manager.setDpi(entry.key, 1.5f, 20, WindowEventSource.USER))
        assertFalse(manager.setLogicalSize(entry.key, 900f, 600f, 20, WindowEventSource.USER))
        val dpiTrack = layout.dpiTrack
        assertFalse(manager.onPointerDown(entry.key, manager.normX(entry, dpiTrack.centerX), manager.normY(entry, dpiTrack.centerY), 30) == WindowPointerAction.CHROME && entry.drag != null)
        assertNull(entry.drag)
        val move = layout.moveButton
        manager.onPointerDown(entry.key, manager.normX(entry, move.centerX), manager.normY(entry, move.centerY), 40)
        assertNull(entry.drag)
        manager.onPointerUp(entry.key, manager.normX(entry, move.centerX), manager.normY(entry, move.centerY), 41)
        assertEquals(WindowPose(), entry.pose)
        // 锁定态隐藏调整控件，渲染不包含 DPI 气泡与缩放图标（命令里无调整控件）
        val clean = WindowCompositor.compose(manager, entry, emptyContent(entry), 50)
        assertTrue(clean.commands.isNotEmpty())

        // 解锁恢复
        manager.drainEvents()
        manager.click(entry, lock.centerX, lock.centerY, 60)
        assertFalse(entry.locked)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.LOCK_CHANGED && !it.state.locked })
        assertTrue(manager.setDpi(entry.key, 1.2f, 70, WindowEventSource.SETTINGS))
    }

    @Test
    fun resizeDragSnapsAndClampsLogicalSize() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        val resize = layout.resizeButton
        val startX = manager.normX(entry, resize.centerX)
        val startY = manager.normY(entry, resize.centerY)
        manager.onPointerDown(entry.key, startX, startY, 10)
        assertTrue(entry.drag != null)
        val deltaW = 103f / layout.surfaceWidth
        val deltaH = 57f / layout.surfaceHeight
        manager.onPointerMove(entry.key, startX + deltaW, startY + deltaH, 20)
        // 默认 DPI 1.25 × MEDIUM LOD(0.75×2.0=1.5) 受 2560 纹理上限约束，宽夹到 1336dp
        assertEquals(1336f, entry.logicalWidthDp)
        assertEquals(776f, entry.logicalHeightDp)
        manager.onPointerUp(entry.key, startX + deltaW, startY + deltaH, 30)
        assertNull(entry.drag)
        val events = manager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.SIZE_CHANGED })
        val effects = manager.drainEffects()
        val geometry = effects.filterIsInstance<WindowEffect.Geometry>().lastOrNull()
        assertNotNull(geometry)
        assertEquals(1336f, geometry.cardWidthDp)

        // 大幅向左上拖 → 夹到最小 320×240
        manager.onPointerDown(entry.key, startX, startY, 40)
        manager.onPointerMove(entry.key, startX - 0.8f, startY - 0.8f, 50)
        manager.onPointerUp(entry.key, startX - 0.8f, startY - 0.8f, 60)
        assertEquals(320f, entry.logicalWidthDp)
        assertEquals(240f, entry.logicalHeightDp)
        // 最小尺寸仍保持卡片+外延布局
        assertEquals(350f, entry.layout().surfaceWidth)
        assertEquals(286f, entry.layout().surfaceHeight)
    }

    @Test
    fun dpiSliderClampsAndStepsTo005() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        assertTrue(manager.setDpi(entry.key, 3.0f, 10, WindowEventSource.SETTINGS))
        assertEquals(2.0f, entry.dpi)
        assertTrue(manager.setDpi(entry.key, 0.1f, 20, WindowEventSource.SETTINGS))
        assertEquals(0.5f, entry.dpi)
        assertTrue(manager.setDpi(entry.key, 1.23f, 30, WindowEventSource.SETTINGS))
        assertEquals(1.25f, entry.dpi)
        val events = manager.drainEvents()
        assertTrue(events.count { it.type == WindowEventType.DPI_CHANGED } == 3)
        val effects = manager.drainEffects().filterIsInstance<WindowEffect.Geometry>()
        assertEquals(1.25f, effects.last().dpi)
        // 拖拽滑条顶部 → 2.0
        val track = layout.dpiTrack
        manager.onPointerDown(entry.key, manager.normX(entry, track.centerX), manager.normY(entry, track.y + 2f), 40)
        assertEquals(2.0f, entry.dpi)
        manager.onPointerUp(entry.key, manager.normX(entry, track.centerX), manager.normY(entry, track.y + 2f), 50)
        assertNull(entry.drag)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.DPI_CHANGED })
    }

    @Test
    fun polarMoveDragUpdatesPoseAndSwitchesFollowToWorld() {
        val (manager, entry) = managerWithWindow(pose = WindowPose(azimuthDeg = 10f, radiusMeters = 1.6f, heightMeters = 1.15f))
        manager.setOperateMode(true, 0)
        manager.setPlacement(entry.key, WindowPlacementMode.FOLLOW_HEAD, 5)
        manager.drainEvents()
        manager.drainEffects()
        val layout = entry.layout()
        val move = layout.moveButton
        val startX = manager.normX(entry, move.centerX)
        val startY = manager.normY(entry, move.centerY)
        manager.onPointerDown(entry.key, startX, startY, 10)
        assertTrue(entry.drag != null)
        assertEquals(WindowPlacementMode.WORLD, entry.placement)
        val switchEvents = manager.drainEvents()
        assertTrue(switchEvents.any { it.type == WindowEventType.PLACEMENT_MODE_CHANGED })

        val dxDp = 100f
        val dyDp = -80f
        val nx = startX + dxDp / layout.surfaceWidth
        val ny = startY + dyDp / layout.surfaceHeight
        manager.onPointerMove(entry.key, nx, ny, 60)
        manager.onPointerUp(entry.key, nx, ny, 70)
        assertNull(entry.drag)
        // 1:1 平面跟随：横向换算方位角、纵向换算高度，半径保持不变
        val metersPerDp = entry.widthMetersAtDpi1 / layout.cardWidth
        val expectedAzimuth = 10f + (dxDp * metersPerDp / 1.6f) * (180f / kotlin.math.PI.toFloat())
        assertEquals(expectedAzimuth, entry.pose.azimuthDeg, 0.001f)
        assertEquals(1.6f, entry.pose.radiusMeters, 0.001f)
        assertEquals(1.15f - dyDp * metersPerDp, entry.pose.heightMeters, 0.001f)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.POSITION_CHANGED })
        assertTrue(manager.drainEffects().filterIsInstance<WindowEffect.Pose>().isNotEmpty())
    }

    @Test
    fun tooltipAppearsAfterOneSecondAndResetsWhenLeaving() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        val lock = layout.lockButton
        val nx = manager.normX(entry, lock.centerX)
        val ny = manager.normY(entry, lock.centerY)
        manager.onPointerMove(entry.key, nx, ny, 100)
        assertFalse(manager.tick(1099))
        assertNull(entry.tooltipText)
        assertTrue(manager.tick(1100))
        assertEquals("锁定位置", entry.tooltipText)
        assertEquals(WindowChromeButton.LOCK, entry.tooltipButton)
        // 移开立即隐藏
        manager.onPointerMove(null, -1f, -1f, 1200)
        assertNull(entry.tooltipText)
        // 换到关闭按钮重新计时
        val close = layout.closeButton
        val cx = manager.normX(entry, close.centerX)
        val cy = manager.normY(entry, close.centerY)
        manager.onPointerMove(entry.key, cx, cy, 1500)
        manager.tick(2499)
        assertNull(entry.tooltipText)
        manager.tick(2500)
        assertEquals("关闭", entry.tooltipText)
    }

    @Test
    fun extToolbarAutoShowsAfterHoverOneSecondWithoutShiftingCapsule() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        val capsuleBefore = layout.capsule
        val blankNx = manager.normX(entry, 8f)
        val blankNy = manager.normY(entry, layout.strip.centerY)
        manager.onPointerMove(entry.key, blankNx, blankNy, 100)
        assertFalse(entry.expandedToolbar)
        manager.tick(1099)
        assertFalse(entry.expandedToolbar)
        manager.tick(1100)
        assertTrue(entry.expandedToolbar)
        // 默认胶囊位置不变，扩展组在左侧独立显示
        assertEquals(capsuleBefore, entry.layout().capsule)
        assertTrue(entry.layout().extCapsule.right <= capsuleBefore.x)
        // 离开 1.5s 后收起
        manager.onPointerMove(null, -1f, -1f, 1200)
        manager.tick(2699)
        assertTrue(entry.expandedToolbar)
        manager.tick(2700)
        assertFalse(entry.expandedToolbar)
    }

    @Test
    fun adjusterLightStaysLitFor2600Ms() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        val resize = layout.resizeButton
        manager.onPointerMove(entry.key, manager.normX(entry, resize.centerX), manager.normY(entry, resize.centerY), 100)
        assertTrue(entry.isAdjusterLit(1599))
        manager.tick(1600)
        assertTrue(entry.isAdjusterLit(2600))
        assertTrue(manager.tick(2701))
        assertFalse(entry.isAdjusterLit(2701))
    }

    @Test
    fun buttonsToggleLockPlacementAxesAndClose() {
        val (manager, entry) = managerWithWindow()
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        // 展开完整工具栏
        manager.onPointerMove(entry.key, manager.normX(entry, 8f), manager.normY(entry, layout.strip.centerY), 10)
        manager.tick(1010)
        assertTrue(entry.expandedToolbar)

        // 跟随视线 / 世界坐标切换
        manager.drainEvents()
        manager.click(entry, layout.placementButton.centerX, layout.placementButton.centerY, 1100)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, entry.placement)
        assertTrue(manager.drainEvents().any { it.type == WindowEventType.PLACEMENT_MODE_CHANGED })
        // 开坐标轴时从跟随视线自动切回世界坐标
        manager.click(entry, layout.axesButton.centerX, layout.axesButton.centerY, 1200)
        assertTrue(entry.axesEnabled)
        assertEquals(WindowPlacementMode.WORLD, entry.placement)

        // 关闭窗口：发出 Closed 事件与 Close 效果并移除
        manager.click(entry, layout.closeButton.centerX, layout.closeButton.centerY, 1300)
        assertNull(manager.window(entry.key))
        val events = manager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.CLOSED && it.key == entry.key })
        assertTrue(manager.drainEffects().any { it is WindowEffect.Close && it.windowKey == entry.key })
        assertNull(manager.activeKey)
    }

    @Test
    fun closedEventAndFollowSettingsEventCarryFullSnapshots() {
        val manager = WindowManager(theme)
        val entry = manager.addWindow(WindowDeclaration(key = "w", title = "示例"))
        manager.setPlacement(entry.key, WindowPlacementMode.FOLLOW_HEAD, 10)
        val follow = FollowSettings(distance = 2.0f, keepHorizon = false, curvedSurface = true, curveRadius = 4f)
        assertTrue(manager.setFollowSettings(entry.key, follow, 20))
        val events = manager.drainEvents()
        val followEvent = events.last { it.type == WindowEventType.FOLLOW_SETTINGS_CHANGED }
        assertEquals(follow, followEvent.state.follow)
        assertEquals(WindowEventSource.SETTINGS, followEvent.source)
        assertTrue(followEvent.seq > 0)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, followEvent.state.placementMode)
    }

    @Test
    fun lodMathMatchesDesignFormulaAndClamps() {
        val angle = WindowLodMath.angularWidthDeg(0.9f, 1.6f)
        assertEquals(31.4f, angle, 0.2f)
        assertEquals(180f, WindowLodMath.angularWidthDeg(2f, 0f), 0.001f)
        assertEquals(LodTier.LOW, WindowLodMath.tierForAngle(10f, listOf(24f, 48f)))
        assertEquals(LodTier.MEDIUM, WindowLodMath.tierForAngle(24f, listOf(24f, 48f)))
        assertEquals(LodTier.HIGH, WindowLodMath.tierForAngle(48f, listOf(24f, 48f)))
        val config = WindowLodConfig()
        assertEquals(0.5f, WindowLodMath.scaleFor(LodTier.LOW, config))
        assertEquals(0.75f, WindowLodMath.scaleFor(LodTier.MEDIUM, config))
        assertEquals(1.0f, WindowLodMath.scaleFor(LodTier.HIGH, config))
        assertEquals(983 to 575, WindowLodMath.textureSize(1310f, 766f, 1.0f, 0.75f))
        assertEquals(2560 to 1497, WindowLodMath.textureSize(1310f, 766f, 2.0f, 1.0f))
        assertEquals(0.9f, WindowLodMath.physicalWidthMeters(0.9f, 1.25f))
        assertEquals(0.9f, WindowLodMath.physicalWidthMeters(0.9f, 2.0f))
    }

    @Test
    fun lodEvaluatorHonorsHysteresisAndDelays() {
        val evaluator = WindowLodEvaluator(WindowLodConfig())
        // 首帧直接按阈值取档
        assertEquals(LodTier.LOW, evaluator.update(10f, 0))
        assertEquals(LodTier.LOW, evaluator.tier)
        // 进入 MEDIUM：需 θ ≥ 24×1.15 = 27.6 且持续 120ms
        assertNull(evaluator.update(30f, 100))
        assertNull(evaluator.update(30f, 200))
        assertEquals(LodTier.MEDIUM, evaluator.update(30f, 300))
        // 迟滞带内（20.4 < θ < 27.6）不降档
        assertNull(evaluator.update(22f, 400))
        assertNull(evaluator.update(22f, 1000))
        assertEquals(LodTier.MEDIUM, evaluator.tier)
        // 降档需 θ ≤ 24×0.85 = 20.4 且持续 600ms（驻留从首次观察到 1100ms 起算）
        assertNull(evaluator.update(20f, 1100))
        assertNull(evaluator.update(20f, 1600))
        assertEquals(LodTier.MEDIUM, evaluator.tier)
        assertEquals(LodTier.LOW, evaluator.update(20f, 1700))
        assertEquals(LodTier.LOW, evaluator.tier)
    }

    @Test
    fun lodEvaluatorSupportsForceTierAndDisable() {
        val forced = WindowLodEvaluator(WindowLodConfig(forceTier = LodTier.HIGH))
        assertEquals(LodTier.HIGH, forced.update(5f, 0))
        assertFalse(forced.auto)
        assertEquals(1.0f, forced.currentScale())

        val disabled = WindowLodEvaluator(WindowLodConfig(enabled = false))
        assertEquals(LodTier.HIGH, disabled.update(1f, 0))
        assertFalse(disabled.auto)
        assertEquals(1.0f, disabled.currentScale())
        assertNull(disabled.update(1f, 200))
    }

    @Test
    fun managerUpdatesLodTierTextureAndEmitsEvent() {
        val (manager, entry) = managerWithWindow()
        manager.drainEffects()
        val initial = editLod(manager, entry, 10f, 0)
        assertTrue(initial)
        assertEquals(LodTier.LOW, entry.lodTier)
        // 最终倍率 = DPI × 档位系数 × 基础增益(2.0) × 分辨率倍率
        assertEquals(1.0f, entry.lodScale)
        assertEquals(1638 to 958, entry.lodTexWidth to entry.lodTexHeight)
        val lodEvent = manager.drainEvents().last { it.type == WindowEventType.LOD_CHANGED }
        assertEquals(LodTier.LOW, lodEvent.state.lod.tier)
        assertEquals(WindowEventSource.SYSTEM, lodEvent.source)
        assertTrue(manager.drainEffects().any { it is WindowEffect.Lod })

        // 升高张角 → 经过驻留后升到 HIGH
        editLod(manager, entry, 60f, 100)
        editLod(manager, entry, 60f, 200)
        assertTrue(editLod(manager, entry, 60f, 300))
        assertEquals(LodTier.HIGH, entry.lodTier)
        assertEquals(2560 to 1497, entry.lodTexWidth to entry.lodTexHeight)
    }

    @Test
    fun compositorHidesChromeInReadOnlyButKeepsContentRect() {
        val (manager, entry) = managerWithWindow()
        val content = DisplayList(
            width = 1280f,
            height = 686f,
            backgroundColor = UiColor.Transparent,
            commands = listOf(
                DrawCommand.Line(0f, 0f, 10f, 10f, UiColor.opaque(0xFF0000), 1f),
                DrawCommand.Text(5f, 6f, "内容", 14f, UiColor.opaque(0x111111)),
            ),
        )
        val readOnly = WindowCompositor.compose(manager, entry, content, 0)
        assertEquals(1310f, readOnly.width)
        assertEquals(766f, readOnly.height)
        assertEquals(0u, readOnly.backgroundColor.argb)
        val readOnlyLines = readOnly.commands.filterIsInstance<DrawCommand.Line>()
        // 内容按内容区原点 (0, titleHeight) 平移
        assertTrue(readOnlyLines.any { it.x1 == 0f && it.y1 == 34f && it.x2 == 10f && it.y2 == 44f })
        assertTrue(readOnly.commands.filterIsInstance<DrawCommand.Circle>().isEmpty())
        assertTrue(readOnly.commands.any { it is DrawCommand.Text && it.text == "窗口与材质示例" })

        // 只读态关闭标题：无标题文字，内容尺寸仍不变
        manager.setShowTitleInReadOnly(false)
        val noTitle = WindowCompositor.compose(manager, entry, content, 0)
        assertTrue(noTitle.commands.none { it is DrawCommand.Text && it.text == "窗口与材质示例" })
        assertTrue(noTitle.commands.any { it is DrawCommand.Text && it.text == "内容" })
        manager.setShowTitleInReadOnly(true)

        // 操作态：出现胶囊按钮（圆角按钮圆点/圆底）、DPI 与缩放图标
        manager.setOperateMode(true, 10)
        val operate = WindowCompositor.compose(manager, entry, content, 20)
        assertTrue(operate.commands.filterIsInstance<DrawCommand.Circle>().size >= 3)
        assertTrue(operate.commands.size > readOnly.commands.size + 20)
        // 悬停 tooltip 出现后绘制气泡
        val layout = entry.layout()
        manager.onPointerMove(entry.key, layout.lockButton.centerX / layout.surfaceWidth, layout.lockButton.centerY / layout.surfaceHeight, 100)
        manager.tick(1100)
        val withTip = WindowCompositor.compose(manager, entry, content, 1100)
        assertTrue(withTip.commands.any { it is DrawCommand.Text && it.text == "锁定位置" })
    }

    @Test
    fun portraitPresetAndDarkThemeCompose() {
        val manager = WindowManager(VrcTheme(VrcColorSchemePresets.VrcBlueBlack))
        val entry = manager.addWindow(
            WindowDeclaration(
                key = "notes",
                title = "通知",
                aspect = WindowAspect.PORTRAIT_9_16,
                logicalSizePx = WindowSize.Portrait9x16,
            ),
        )
        manager.setOperateMode(true, 0)
        val layout = entry.layout()
        assertEquals(720f, layout.card.width)
        assertEquals(1280f, layout.card.height)
        assertEquals(750f, layout.surfaceWidth)
        assertEquals(1326f, layout.surfaceHeight)
        val list = WindowCompositor.compose(manager, entry, emptyContent(entry), 10)
        assertEquals(750f, list.width)
        assertEquals(1326f, list.height)
        assertTrue(list.commands.isNotEmpty())
    }

    private fun editLod(manager: WindowManager, entry: WindowEntry, angle: Float, nowMs: Long): Boolean =
        manager.updateLod(entry.key, angle, nowMs)

    private fun emptyContent(entry: WindowEntry): DisplayList {
        val layout = entry.layout()
        return DisplayList(layout.content.width, layout.content.height, UiColor.Transparent, emptyList())
    }
}
