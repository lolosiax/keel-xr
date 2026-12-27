package moe.lolosia.keelxr.ui.gizmo

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 坐标轴假 3D 投影：相机绕原点轨道（偏航/俯仰/距离），透视投影到 billboard 表面。
 * 模型空间原点投影到表面中心；+X 红（右）、+Y 绿（上）、+Z 蓝（朝向观察者）。
 */
class GizmoProjection(
    yawDeg: Float = GizmoMetrics.CAMERA_YAW_DEG,
    pitchDeg: Float = GizmoMetrics.CAMERA_PITCH_DEG,
    distance: Float = GizmoMetrics.CAMERA_DISTANCE_UNITS,
    private val focal: Float = GizmoMetrics.FOCAL_UNITS,
    private val centerX: Float = GizmoMetrics.SURFACE_SIZE_DP / 2f,
    private val centerY: Float = GizmoMetrics.SURFACE_SIZE_DP / 2f,
) {
    private val eyeX: Float
    private val eyeY: Float
    private val eyeZ: Float
    private val forwardX: Float
    private val forwardY: Float
    private val forwardZ: Float
    private val rightX: Float
    private val rightY: Float
    private val rightZ: Float
    private val upX: Float
    private val upY: Float
    private val upZ: Float

    init {
        val yaw = yawDeg * PI.toFloat() / 180f
        val pitch = pitchDeg * PI.toFloat() / 180f
        val cp = cos(pitch)
        eyeX = distance * cp * sin(yaw)
        eyeY = distance * sin(pitch)
        eyeZ = distance * cp * cos(yaw)
        // forward = normalize(-eye)
        val len = sqrt(eyeX * eyeX + eyeY * eyeY + eyeZ * eyeZ).coerceAtLeast(1e-4f)
        forwardX = -eyeX / len
        forwardY = -eyeY / len
        forwardZ = -eyeZ / len
        // right = normalize(cross(forward, worldUp))
        val rx = forwardY * 0f - forwardZ * 1f
        val ry = forwardZ * 0f - forwardX * 0f
        val rz = forwardX * 1f - forwardY * 0f
        val rLen = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-4f)
        rightX = rx / rLen
        rightY = ry / rLen
        rightZ = rz / rLen
        // up = cross(right, forward)
        upX = rightY * forwardZ - rightZ * forwardY
        upY = rightZ * forwardX - rightX * forwardZ
        upZ = rightX * forwardY - rightY * forwardX
    }

    /** 投影模型空间点（单位）；深度为正数表示在相机前方。 */
    fun project(x: Float, y: Float, z: Float): GizmoPoint {
        val relX = x - eyeX
        val relY = y - eyeY
        val relZ = z - eyeZ
        val cameraX = relX * rightX + relY * rightY + relZ * rightZ
        val cameraY = relX * upX + relY * upY + relZ * upZ
        val cameraZ = relX * forwardX + relY * forwardY + relZ * forwardZ
        val safe = cameraZ.coerceAtLeast(0.05f)
        return GizmoPoint(
            x = centerX + focal * cameraX / safe,
            y = centerY - focal * cameraY / safe,
            depth = cameraZ,
        )
    }

    /** 原点附近每模型单位对应的屏幕像素数（用于中心平面拖动换算）。 */
    fun screenPerUnit(): Float = focal / GizmoMetrics.CAMERA_DISTANCE_UNITS

    /** 相机视场角（度，垂直方向），供后续 3D 内容投影对齐 HMD FOV。 */
    fun verticalFovDeg(surfaceSizeDp: Float = GizmoMetrics.SURFACE_SIZE_DP): Float =
        2f * atan((surfaceSizeDp / 2f) / focal) * 180f / PI.toFloat()
}
