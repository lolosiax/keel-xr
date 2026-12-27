package moe.lolosia.keelxr.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.ui.gizmo.GizmoCompositor
import moe.lolosia.keelxr.ui.gizmo.GizmoController
import moe.lolosia.keelxr.ui.gizmo.GizmoHandle
import moe.lolosia.keelxr.ui.gizmo.GizmoMetrics
import moe.lolosia.keelxr.ui.gizmo.GizmoProjection
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPose

class GizmoTest {

    private val theme = VrcTheme(VrcColorSchemePresets.BlueWhite)
    private val defaultPose = WindowPose(azimuthDeg = 0f, radiusMeters = 1.6f, heightMeters = 1.15f)

    private fun normalized(pointX: Float, pointY: Float): Pair<Float, Float> =
        (pointX / GizmoMetrics.SURFACE_SIZE_DP) to (pointY / GizmoMetrics.SURFACE_SIZE_DP)

    private fun controller(snap: Boolean = true, pose: WindowPose = defaultPose): GizmoController =
        GizmoController(pose, windowKey = "keel-xr.ui.gallery", snapEnabled = snap)

    @Test
    fun projectionCentersOriginAndSeparatesAxes() {
        val projection = GizmoProjection()
        val origin = projection.project(0f, 0f, 0f)
        assertEquals(GizmoMetrics.SURFACE_SIZE_DP / 2f, origin.x, 0.01f)
        assertEquals(GizmoMetrics.SURFACE_SIZE_DP / 2f, origin.y, 0.01f)
        assertTrue(origin.depth > 0f)

        val xTip = projection.project(1f, 0f, 0f)
        val yTip = projection.project(0f, 1f, 0f)
        val zTip = projection.project(0f, 0f, 1f)
        // X 朝右、Y 朝上（屏幕 y 向下）、Z 朝左下（相机偏航后朝向观察者）
        assertTrue(xTip.x > origin.x + 40f)
        assertTrue(yTip.y < origin.y - 40f)
        assertTrue(zTip.x < origin.x - 20f)
        assertTrue(zTip.y > origin.y + 10f)
        // 原点附近约 106px/模型单位
        assertEquals(105.88f, projection.screenPerUnit(), 0.5f)
        assertTrue(projection.verticalFovDeg() in 45f..65f)
    }

    @Test
    fun hitTestPrefersCenterThenAxisAndRings() {
        val gizmo = controller()
        val projection = gizmo.projection
        val origin = projection.project(0f, 0f, 0f)
        assertEquals(GizmoHandle.CENTER, gizmo.hitTest(origin.x, origin.y))
        assertEquals(GizmoHandle.CENTER, gizmo.hitTest(origin.x + 10f, origin.y - 10f))

        val xMid = projection.project(0.55f, 0f, 0f)
        assertEquals(GizmoHandle.X_AXIS, gizmo.hitTest(xMid.x, xMid.y))
        val yMid = projection.project(0f, 0.55f, 0f)
        assertEquals(GizmoHandle.Y_AXIS, gizmo.hitTest(yMid.x, yMid.y))
        val zMid = projection.project(0f, 0f, 0.55f)
        assertEquals(GizmoHandle.Z_AXIS, gizmo.hitTest(zMid.x, zMid.y))

        // Y 旋转环（XZ 平面）上 45° 处远离另两环与坐标轴
        val r = GizmoMetrics.RING_RADIUS_UNITS
        val t = 225f * PI.toFloat() / 180f
        val ringPoint = projection.project(r * cos(t), 0f, r * sin(t))
        assertEquals(GizmoHandle.RING_Y, gizmo.hitTest(ringPoint.x, ringPoint.y))
        // 空白处不命中
        assertEquals(GizmoHandle.NONE, gizmo.hitTest(24f, 24f))
    }

    @Test
    fun axisDragMovesAlongWorldAxisSnapsToCentimeterAndTicks() {
        val gizmo = controller()
        val projection = gizmo.projection
        val startWorld = projection.project(0.5f, 0f, 0f)
        val (nx, ny) = normalized(startWorld.x, startWorld.y)
        assertTrue(gizmo.onPointerMove(nx, ny))
        assertEquals(GizmoHandle.X_AXIS, gizmo.hovered)
        assertTrue(gizmo.takeHapticTicks() >= 1)
        assertTrue(gizmo.onPointerDown(nx, ny, 10))
        assertTrue(gizmo.isDragging)

        // 沿 X 轴投影方向拖到 0.8 单位处（约 +0.06m）
        val target = projection.project(0.8f, 0f, 0f)
        val (tx, ty) = normalized(target.x, target.y)
        assertTrue(gizmo.onPointerMove(tx, ty))
        val drag = gizmo.drag
        assertNotNull(drag)
        assertTrue(drag.valueMeters > 0.03f)
        // 吸附到 0.01m 的整数倍
        assertEquals(0f, abs(drag.valueMeters * 100f - (drag.valueMeters * 100f).roundToInt()), 0.001f)
        assertTrue(gizmo.takeHapticTicks() >= 1)
        assertTrue(gizmo.hudText().startsWith("平移 X +"))
        // 世界 X 增加 → 极坐标方位角为正、半径略增、高度不变
        val pose = gizmo.pose
        assertTrue(pose.azimuthDeg > 0f)
        assertTrue(pose.radiusMeters > 1.6f)
        assertEquals(1.15f, pose.heightMeters, 0.001f)

        assertTrue(gizmo.onPointerUp(20))
        assertFalse(gizmo.isDragging)
        assertNull(gizmo.drag)
    }

    @Test
    fun snapDisabledKeepsRawValueAndCenterDragMapsSurfaceXy() {
        val gizmo = controller(snap = false)
        val projection = gizmo.projection
        val origin = projection.project(0f, 0f, 0f)
        val (cx, cy) = normalized(origin.x, origin.y)
        gizmo.onPointerMove(cx, cy)
        assertTrue(gizmo.onPointerDown(cx, cy, 0))
        assertEquals(GizmoHandle.CENTER, gizmo.drag?.handle)
        // 向右 57px（约半个模型单位），向下（屏幕 y+ → 世界 Y-）
        val (mx, my) = normalized(origin.x + 57f, origin.y + 20f)
        gizmo.onPointerMove(mx, my)
        val drag = gizmo.drag!!
        val expectedDx = 57f / projection.screenPerUnit() * GizmoMetrics.METERS_PER_UNIT
        assertEquals(expectedDx, drag.valueMetersX, 0.002f)
        assertTrue(drag.valueMetersY < 0f)
        assertTrue(abs(drag.valueMetersX * 100f - (drag.valueMetersX * 100f).roundToInt()) > 0.02f)
        gizmo.onPointerUp(10)

        // 开启吸附后中心拖动吸附到 0.01m
        val snapped = controller(snap = true)
        snapped.onPointerMove(cx, cy)
        snapped.onPointerDown(cx, cy, 0)
        snapped.onPointerMove(mx, my)
        val sd = snapped.drag!!
        assertEquals(0f, abs(sd.valueMetersX * 100f - (sd.valueMetersX * 100f).roundToInt()), 0.001f)
        assertEquals(0f, abs(sd.valueMetersY * 100f - (sd.valueMetersY * 100f).roundToInt()), 0.001f)
    }

    @Test
    fun gripModifierDisablesSnapMidDragAndRestoresOnRelease() {
        val gizmo = controller(snap = true)
        val projection = gizmo.projection
        val startWorld = projection.project(0.5f, 0f, 0f)
        val (nx, ny) = normalized(startWorld.x, startWorld.y)
        gizmo.onPointerMove(nx, ny)
        assertTrue(gizmo.onPointerDown(nx, ny, 10))
        // 吸附拖到 0.8 单位
        val target = projection.project(0.8f, 0f, 0f)
        gizmo.onPointerMove(normalized(target.x, target.y).first, normalized(target.x, target.y).second)
        val snapped = gizmo.drag!!.valueMeters
        assertEquals(0f, abs(snapped * 100f - (snapped * 100f).roundToInt()), 0.001f)

        // 拖拽中按住握持键 → 临时关闭吸附，当前拖拽立即生效非整厘米值
        gizmo.updateSnapEnabled(false)
        assertFalse(gizmo.snapEnabled)
        assertFalse(gizmo.drag!!.snap)
        val target2 = projection.project(0.63f, 0f, 0f)
        gizmo.onPointerMove(normalized(target2.x, target2.y).first, normalized(target2.x, target2.y).second)
        val raw = gizmo.drag!!.valueMeters
        assertTrue(abs(raw * 100f - (raw * 100f).roundToInt()) > 0.02f)

        // 松开握持键 → 恢复吸附并立即对齐到 0.01m
        gizmo.updateSnapEnabled(true)
        assertTrue(gizmo.snapEnabled)
        val target3 = projection.project(0.68f, 0f, 0f)
        gizmo.onPointerMove(normalized(target3.x, target3.y).first, normalized(target3.x, target3.y).second)
        val resnapped = gizmo.drag!!.valueMeters
        assertEquals(0f, abs(resnapped * 100f - (resnapped * 100f).roundToInt()), 0.001f)
        gizmo.onPointerUp(20)
        // 松手后状态保持，下次按下仍按当前吸附开关
        val origin = projection.project(0f, 0f, 0f)
        gizmo.onPointerMove(normalized(origin.x, origin.y).first, normalized(origin.x, origin.y).second)
        assertTrue(gizmo.onPointerDown(normalized(origin.x, origin.y).first, normalized(origin.x, origin.y).second, 30))
        assertTrue(gizmo.drag!!.snap)
        gizmo.onPointerUp(40)
    }

    @Test
    fun ringDragRotatesSnapsToFiveDegreesAndCommitsRotation() {
        val gizmo = controller()
        val projection = gizmo.projection
        val r = GizmoMetrics.RING_RADIUS_UNITS
        val t0 = 210f * PI.toFloat() / 180f
        val start = projection.project(r * cos(t0), 0f, r * sin(t0))
        val (sx, sy) = normalized(start.x, start.y)
        gizmo.onPointerMove(sx, sy)
        assertEquals(GizmoHandle.RING_Y, gizmo.hovered)
        assertTrue(gizmo.onPointerDown(sx, sy, 0))
        assertTrue(gizmo.drag?.handle == GizmoHandle.RING_Y)
        // 绕中心顺时针转约 32°（屏幕角度增加）
        val origin = projection.project(0f, 0f, 0f)
        val radiusPx = kotlin.math.sqrt((start.x - origin.x) * (start.x - origin.x) + (start.y - origin.y) * (start.y - origin.y))
        val startAngle = kotlin.math.atan2(start.y - origin.y, start.x - origin.x)
        val targetAngle = startAngle + 32f * PI.toFloat() / 180f
        val targetX = origin.x + radiusPx * cos(targetAngle)
        val targetY = origin.y + radiusPx * sin(targetAngle)
        val (tx, ty) = normalized(targetX, targetY)
        assertTrue(gizmo.onPointerMove(tx, ty))
        val drag = gizmo.drag!!
        assertEquals(0f, abs(drag.valueDeg * 0.2f - (drag.valueDeg * 0.2f).roundToInt()), 0.001f)
        assertTrue(drag.valueDeg in 20f..40f)
        assertEquals(drag.valueDeg, gizmo.pose.localYawDeg, 0.001f)
        assertTrue(gizmo.hudText().startsWith("旋转 Y +"))
        assertTrue(gizmo.takeHapticTicks() >= 1)
        gizmo.onPointerUp(10)
        val world = gizmo.pose.toWorldTransform()
        assertEquals(gizmo.pose.localYawDeg, world.yawDeg, 0.001f)
    }

    @Test
    fun compositorDrawsThreeAxesRingsHudAndHighlightTicks() {
        val gizmo = controller()
        val idle = GizmoCompositor.compose(gizmo, theme)
        assertEquals(360f, idle.width)
        assertEquals(360f, idle.height)
        assertTrue(idle.commands.any { it is DrawCommand.Text && it.text == "X" })
        assertTrue(idle.commands.any { it is DrawCommand.Text && it.text == "Y" })
        assertTrue(idle.commands.any { it is DrawCommand.Text && it.text == "Z" })
        // 背景全透明：不铺大面积玻璃底盘/投影，只保留小方块（中心手柄）与矢量线条，避免遮挡背面窗口 UI
        assertTrue(idle.commands.filterIsInstance<DrawCommand.RoundRect>().all { it.width < 100f && it.height < 100f })
        assertTrue(idle.commands.none { it is DrawCommand.Text && it.text == "拖动坐标轴调整窗口位姿" })
        val lines = idle.commands.filterIsInstance<DrawCommand.Line>()
        assertTrue(lines.any { it.color.red > 200 && it.color.green < 100 && it.color.blue < 100 })
        assertTrue(lines.any { it.color.green > 140 && it.color.red < 100 })
        assertTrue(lines.any { it.color.blue > 200 && it.color.red < 120 })
        val idleLineCount = lines.size
        val idleSig = gizmo.visualSignature()

        // 悬停 Y 环 → 重绘高亮刻度与提示，签名变化
        val r = GizmoMetrics.RING_RADIUS_UNITS
        val t = 225f * PI.toFloat() / 180f
        val point = gizmo.projection.project(r * cos(t), 0f, r * sin(t))
        val (nx, ny) = normalized(point.x, point.y)
        gizmo.onPointerMove(nx, ny)
        assertEquals(GizmoHandle.RING_Y, gizmo.hovered)
        assertNotEquals(idleSig, gizmo.visualSignature())
        val hovered = GizmoCompositor.compose(gizmo, theme)
        assertTrue(hovered.commands.any { it is DrawCommand.Text && it.text.startsWith("旋转 Y") })
        // 悬停时才出现数值 HUD 小气泡（仍远小于表面尺寸）
        assertTrue(hovered.commands.filterIsInstance<DrawCommand.RoundRect>().any { it.width > 100f && it.height < 40f })
        assertTrue(hovered.commands.filterIsInstance<DrawCommand.Line>().size > idleLineCount)

        // 暗色主题仍可合成
        val dark = GizmoCompositor.compose(gizmo, VrcTheme(VrcColorSchemePresets.VrcBlueBlack))
        assertTrue(dark.commands.isNotEmpty())
    }

    @Test
    fun deactivateClearsHoverAndDragAndWindowManagerTracksRotationEvents() {
        val gizmo = controller()
        val origin = gizmo.projection.project(0f, 0f, 0f)
        val (cx, cy) = normalized(origin.x, origin.y)
        gizmo.onPointerMove(cx, cy)
        gizmo.onPointerDown(cx, cy, 0)
        gizmo.deactivate()
        assertFalse(gizmo.active)
        assertFalse(gizmo.isDragging)
        assertEquals(GizmoHandle.NONE, gizmo.hovered)

        // 关联 WindowManager：setPose 触发 PositionChanged + RotationChanged，锁定时拒绝
        val manager = WindowManager(theme)
        val entry = manager.addWindow(WindowDeclaration(key = "keel-xr.ui.gallery", title = "示例"))
        manager.setOperateMode(true, 0)
        manager.drainEvents()

        val moved = defaultPose.copy(azimuthDeg = 12f, radiusMeters = 1.7f)
        assertTrue(manager.setPose(entry.key, moved, 10))
        val events = manager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.POSITION_CHANGED })
        assertFalse(events.any { it.type == WindowEventType.ROTATION_CHANGED })
        assertEquals(-12f, eventState(events, WindowEventType.POSITION_CHANGED).worldTransform.yawDeg, 0.001f)

        val rotated = moved.copy(localYawDeg = 15f, localPitchDeg = -10f)
        assertTrue(manager.setPose(entry.key, rotated, 20))
        val rotateEvents = manager.drainEvents()
        assertTrue(rotateEvents.any { it.type == WindowEventType.ROTATION_CHANGED })
        assertTrue(rotateEvents.any { it.type == WindowEventType.POSITION_CHANGED })
        val snapshot = eventState(rotateEvents, WindowEventType.ROTATION_CHANGED)
        assertEquals(-12f + 15f, snapshot.worldTransform.yawDeg, 0.001f)
        assertEquals(-10f, snapshot.worldTransform.pitchDeg, 0.001f)
        assertTrue(manager.drainEffects().any { it is moe.lolosia.keelxr.ui.window.WindowEffect.Pose && it.pose == rotated })

        manager.setLocked(entry.key, true, 30)
        assertFalse(manager.setPose(entry.key, defaultPose, 40))
    }

    private fun eventState(
        events: List<moe.lolosia.keelxr.api.WindowEvent>,
        type: WindowEventType,
    ): moe.lolosia.keelxr.api.WindowStateSnapshot =
        events.first { it.type == type }.state
}
