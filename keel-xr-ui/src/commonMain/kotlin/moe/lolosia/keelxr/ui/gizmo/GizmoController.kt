package moe.lolosia.keelxr.ui.gizmo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import moe.lolosia.keelxr.ui.window.WindowPose

/**
 * 坐标轴变换手柄状态机（设计文档 §6.6）：假 3D 投影绘制三轴/三环/刻度，
 * 指针在 360×360dp 的 Scene3dSurface 上命中手柄并拖拽，吸附到 0.01m / 5° 并触发触觉 tick；
 * 输出更新后的 [WindowPose]（位置折算为极坐标，旋转写入局部 yaw/pitch/roll）。
 */
class GizmoController(
    initialPose: WindowPose,
    val windowKey: String = "",
    val projection: GizmoProjection = GizmoProjection(),
    var snapEnabled: Boolean = true,
) {
    var pose: WindowPose = initialPose
        private set
    var hovered: GizmoHandle = GizmoHandle.NONE
        private set
    var drag: GizmoDrag? = null
        private set
    var active: Boolean = true
        private set

    private var worldX: Float = 0f
    private var worldY: Float = 0f
    private var worldZ: Float = 0f
    private var rotationYaw: Float = 0f
    private var rotationPitch: Float = 0f
    private var rotationRoll: Float = 0f
    private var hapticTicks: Int = 0

    init {
        deriveFromPose(initialPose)
    }

    /** 绑定/切换到新窗口位姿（开启坐标轴或窗口位姿被外部修改后重同步）。 */
    fun activate(newPose: WindowPose) {
        drag = null
        hovered = GizmoHandle.NONE
        active = true
        deriveFromPose(newPose)
    }

    fun deactivate() {
        drag = null
        hovered = GizmoHandle.NONE
        active = false
    }

    /** 关闭吸附（按住握持键临时关闭），保留当前拖拽。 */
    fun updateSnapEnabled(enabled: Boolean) {
        snapEnabled = enabled
        drag?.snap = enabled
    }

    fun takeHapticTicks(): Int {
        val ticks = hapticTicks
        hapticTicks = 0
        return ticks
    }

    val isDragging: Boolean get() = drag != null
    val activeHandle: GizmoHandle get() = drag?.handle ?: hovered

    // ------------------------------------------------------------------ 指针输入

    /** 指针在 3D 表面移动（归一化 0..1，左上原点）；返回视觉状态是否变化。 */
    fun onPointerMove(normX: Float, normY: Float): Boolean {
        if (!active) return false
        val px = normX * GizmoMetrics.SURFACE_SIZE_DP
        val py = normY * GizmoMetrics.SURFACE_SIZE_DP
        val current = drag
        if (current != null) {
            applyDrag(current, px, py)
            return true
        }
        val hit = hitTest(px, py)
        if (hit == hovered) return false
        hovered = hit
        if (hit != GizmoHandle.NONE) hapticTicks += 1
        return true
    }

    /** 指针按下：命中手柄则开始拖拽；返回是否进入拖拽。 */
    fun onPointerDown(normX: Float, normY: Float, nowMs: Long = 0L): Boolean {
        if (!active) return false
        val px = normX * GizmoMetrics.SURFACE_SIZE_DP
        val py = normY * GizmoMetrics.SURFACE_SIZE_DP
        hovered = hitTest(px, py)
        val handle = hovered
        if (handle == GizmoHandle.NONE) return false
        val ringAngle = if (handle.isRing) screenAngleDeg(px, py) else 0f
        drag = GizmoDrag(
            handle = handle,
            startWorldX = worldX,
            startWorldY = worldY,
            startWorldZ = worldZ,
            startYawDeg = rotationYaw,
            startPitchDeg = rotationPitch,
            startRollDeg = rotationRoll,
            startPointerX = px,
            startPointerY = py,
            startRingAngleDeg = ringAngle,
            snap = snapEnabled,
        )
        hapticTicks += 1
        return true
    }

    /** 指针抬起：结束拖拽；返回是否结束了一次拖拽。 */
    fun onPointerUp(nowMs: Long = 0L): Boolean {
        if (drag == null) return false
        drag = null
        return true
    }

    // ------------------------------------------------------------------ 命中测试

    /** 表面 dp 坐标命中手柄：中心方块优先，其次三轴段与三环折线（12dp 阈值）。 */
    fun hitTest(x: Float, y: Float): GizmoHandle {
        val origin = projection.project(0f, 0f, 0f)
        val half = GizmoMetrics.CENTER_BOX_DP / 2f
        if (abs(x - origin.x) <= half && abs(y - origin.y) <= half) return GizmoHandle.CENTER

        var bestAxis = GizmoHandle.NONE
        var bestAxisDist = GizmoMetrics.HIT_THRESHOLD_DP
        for (axis in AXIS_HANDLES) {
            val tip = projection.project(axis.x * GizmoMetrics.AXIS_LENGTH_UNITS, axis.y * GizmoMetrics.AXIS_LENGTH_UNITS, axis.z * GizmoMetrics.AXIS_LENGTH_UNITS)
            val dist = distanceToSegment(x, y, origin.x, origin.y, tip.x, tip.y)
            if (dist <= bestAxisDist) {
                bestAxisDist = dist
                bestAxis = axis.handle
            }
        }
        var bestRing = GizmoHandle.NONE
        var bestRingDist = GizmoMetrics.HIT_THRESHOLD_DP
        for (ring in RING_HANDLES) {
            val dist = distanceToRing(x, y, ring)
            if (dist <= bestRingDist) {
                bestRingDist = dist
                bestRing = ring.handle
            }
        }
        if (bestRing != GizmoHandle.NONE && bestRingDist + 2.5f < bestAxisDist) return bestRing
        if (bestAxis != GizmoHandle.NONE) return bestAxis
        return bestRing
    }

    // ------------------------------------------------------------------ Hud 文案

    /** 操作中显示数值 HUD；未拖拽时提示当前手柄或默认用法。 */
    fun hudText(): String {
        val current = drag
        if (current != null) {
            return when (current.handle) {
                GizmoHandle.X_AXIS, GizmoHandle.Y_AXIS, GizmoHandle.Z_AXIS ->
                    "平移 ${current.handle.axisName} ${signed(current.valueMeters, 2)} m"
                GizmoHandle.CENTER ->
                    "平移 X ${signed(current.valueMetersX, 2)}  Y ${signed(current.valueMetersY, 2)} m"
                GizmoHandle.RING_X, GizmoHandle.RING_Y, GizmoHandle.RING_Z ->
                    "旋转 ${current.handle.axisName} ${signed(current.valueDeg, 0)}°"
                else -> "拖动坐标轴调整窗口位姿"
            }
        }
        return when (hovered) {
            GizmoHandle.X_AXIS, GizmoHandle.Y_AXIS, GizmoHandle.Z_AXIS ->
                "平移 ${hovered.axisName} · 拖拽沿轴移动（吸附 0.01m）"
            GizmoHandle.RING_X, GizmoHandle.RING_Y, GizmoHandle.RING_Z ->
                "旋转 ${hovered.axisName} · 沿环拖拽（吸附 5°）"
            GizmoHandle.CENTER -> "平移 · 表面 XY（吸附 0.01m）"
            GizmoHandle.NONE -> "拖动坐标轴调整窗口位姿"
        }
    }

    fun visualSignature(): Int {
        var h = active.hashCode()
        h = h * 31 + hovered.ordinal
        val current = drag
        h = h * 31 + (current?.handle?.ordinal ?: -1)
        h = h * 31 + ((current?.valueMeters ?: 0f) * 200f).roundToInt()
        h = h * 31 + ((current?.valueMetersX ?: 0f) * 200f).roundToInt()
        h = h * 31 + ((current?.valueMetersY ?: 0f) * 200f).roundToInt()
        h = h * 31 + ((current?.valueDeg ?: 0f) * 4f).roundToInt()
        h = h * 31 + ((rotationYaw) * 4f).roundToInt()
        h = h * 31 + ((rotationPitch) * 4f).roundToInt()
        h = h * 31 + ((rotationRoll) * 4f).roundToInt()
        return h
    }

    // ------------------------------------------------------------------ 内部实现

    private fun deriveFromPose(source: WindowPose) {
        val rad = source.azimuthDeg * PI.toFloat() / 180f
        worldX = source.radiusMeters * sin(rad)
        worldY = source.heightMeters
        worldZ = -source.radiusMeters * cos(rad)
        rotationYaw = source.localYawDeg
        rotationPitch = source.localPitchDeg
        rotationRoll = source.localRollDeg
        pose = source
    }

    private fun syncPoseFromWorld() {
        pose = pose.withWorldPosition(worldX, worldY, worldZ)
    }

    private fun syncPoseFromRotation() {
        pose = pose.copy(localYawDeg = rotationYaw, localPitchDeg = rotationPitch, localRollDeg = rotationRoll)
    }

    private fun applyDrag(d: GizmoDrag, px: Float, py: Float) {
        when {
            d.handle.isAxis -> {
                val axis = AXIS_HANDLES.first { it.handle == d.handle }
                val p0 = projection.project(0f, 0f, 0f)
                val p1 = projection.project(
                    axis.x * GizmoMetrics.AXIS_LENGTH_UNITS,
                    axis.y * GizmoMetrics.AXIS_LENGTH_UNITS,
                    axis.z * GizmoMetrics.AXIS_LENGTH_UNITS,
                )
                val sx = p1.x - p0.x
                val sy = p1.y - p0.y
                val len2 = sx * sx + sy * sy
                if (len2 < 1e-3f) return
                val rawUnits = ((px - d.startPointerX) * sx + (py - d.startPointerY) * sy) / len2
                val rawMeters = rawUnits * GizmoMetrics.METERS_PER_UNIT
                val meters = if (d.snap) snapTo(rawMeters, GizmoMetrics.TRANSLATE_MINOR_M) else rawMeters
                d.valueMeters = meters
                updateTick(d, (meters / GizmoMetrics.TRANSLATE_MINOR_M).roundToInt())
                worldX = d.startWorldX + axis.x * meters
                worldY = d.startWorldY + axis.y * meters
                worldZ = d.startWorldZ + axis.z * meters
                syncPoseFromWorld()
            }
            d.handle == GizmoHandle.CENTER -> {
                val scale = projection.screenPerUnit().coerceAtLeast(1f)
                val rawDx = (px - d.startPointerX) / scale * GizmoMetrics.METERS_PER_UNIT
                val rawDy = -(py - d.startPointerY) / scale * GizmoMetrics.METERS_PER_UNIT
                val dx = if (d.snap) snapTo(rawDx, GizmoMetrics.TRANSLATE_MINOR_M) else rawDx
                val dy = if (d.snap) snapTo(rawDy, GizmoMetrics.TRANSLATE_MINOR_M) else rawDy
                d.valueMetersX = dx
                d.valueMetersY = dy
                val ix = (dx / GizmoMetrics.TRANSLATE_MINOR_M).roundToInt()
                val iy = (dy / GizmoMetrics.TRANSLATE_MINOR_M).roundToInt()
                updateTick(d, ix * 1000 + iy)
                worldX = d.startWorldX + dx
                worldY = d.startWorldY + dy
                syncPoseFromWorld()
            }
            d.handle.isRing -> {
                val angle = screenAngleDeg(px, py)
                val rawDeg = wrap180(angle - d.startRingAngleDeg)
                val deg = if (d.snap) snapTo(rawDeg, GizmoMetrics.ROTATE_MINOR_DEG) else rawDeg
                d.valueDeg = deg
                updateTick(d, (deg / GizmoMetrics.ROTATE_MINOR_DEG).roundToInt())
                when (d.handle) {
                    GizmoHandle.RING_X -> rotationPitch = wrap180(d.startPitchDeg + deg)
                    GizmoHandle.RING_Y -> rotationYaw = wrap180(d.startYawDeg + deg)
                    GizmoHandle.RING_Z -> rotationRoll = wrap180(d.startRollDeg + deg)
                    else -> Unit
                }
                syncPoseFromRotation()
            }
        }
    }

    private fun updateTick(d: GizmoDrag, index: Int) {
        if (d.tickIndex == Int.MIN_VALUE) {
            d.tickIndex = index
            return
        }
        if (index != d.tickIndex) {
            d.tickIndex = index
            hapticTicks += 1
        }
    }

    private fun screenAngleDeg(px: Float, py: Float): Float {
        val origin = projection.project(0f, 0f, 0f)
        return atan2(py - origin.y, px - origin.x) * 180f / PI.toFloat()
    }

    private fun distanceToRing(x: Float, y: Float, ring: RingAxis): Float {
        val r = GizmoMetrics.RING_RADIUS_UNITS
        val steps = 48
        var best = Float.MAX_VALUE
        var prevX = 0f
        var prevY = 0f
        for (i in 0..steps) {
            val t = i.toFloat() / steps * 2f * PI.toFloat()
            val cx = cos(t) * r
            val sy = sin(t) * r
            val px = ring.u.x * cx + ring.v.x * sy
            val py = ring.u.y * cx + ring.v.y * sy
            val pz = ring.u.z * cx + ring.v.z * sy
            val p = projection.project(px, py, pz)
            if (i > 0) {
                val dist = distanceToSegment(x, y, prevX, prevY, p.x, p.y)
                if (dist < best) best = dist
            }
            prevX = p.x
            prevY = p.y
        }
        return best
    }

    private fun snapTo(value: Float, step: Float): Float = (value / step).roundToInt() * step

    private fun wrap180(deg: Float): Float {
        var v = (deg + 180f) % 360f
        if (v < 0f) v += 360f
        return v - 180f
    }

    private fun signed(value: Float, decimals: Int): String {
        val scaled = value * pow10(decimals)
        val rounded = if (scaled >= 0f) (scaled + 0.5f).toInt() else (scaled - 0.5f).toInt()
        val sign = if (rounded >= 0) "+" else "-"
        val abs = abs(rounded)
        val unit = pow10(decimals)
        val whole = abs / unit
        if (decimals == 0) return "$sign$whole"
        val frac = (abs % unit).toString().padStart(decimals, '0')
        return "$sign$whole.$frac"
    }

    private fun pow10(decimals: Int): Int {
        var v = 1
        repeat(decimals) { v *= 10 }
        return v
    }

    private data class Axis3(val handle: GizmoHandle, val x: Float, val y: Float, val z: Float)

    private data class RingAxis(
        val handle: GizmoHandle,
        val u: Vec3,
        val v: Vec3,
    )

    private data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f)

    companion object {
        private val AXIS_HANDLES = listOf(
            Axis3(GizmoHandle.X_AXIS, 1f, 0f, 0f),
            Axis3(GizmoHandle.Y_AXIS, 0f, 1f, 0f),
            Axis3(GizmoHandle.Z_AXIS, 0f, 0f, 1f),
        )
        private val RING_HANDLES = listOf(
            RingAxis(GizmoHandle.RING_X, Vec3(y = 1f), Vec3(z = 1f)),
            RingAxis(GizmoHandle.RING_Y, Vec3(x = 1f), Vec3(z = 1f)),
            RingAxis(GizmoHandle.RING_Z, Vec3(x = 1f), Vec3(y = 1f)),
        )

        internal fun distanceToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-5f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
            val nx = ax + dx * t
            val ny = ay + dy * t
            val ex = px - nx
            val ey = py - ny
            return sqrt(ex * ex + ey * ey)
        }
    }
}
