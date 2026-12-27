package moe.lolosia.keelxr.ui.window

import kotlin.math.cos
import kotlin.math.sin
import moe.lolosia.keelxr.api.WindowWorldTransform

/**
 * 围绕用户的极坐标位姿：方位角 θ（0° 为初始正前方，向右为正）、半径 r（米）、离地高度 y（米）。
 * 窗口默认正面朝向极点（保持水平不倾斜），与设计文档 6.4 一致；坐标轴 Gizmo 可叠加局部旋转
 * `localYawDeg/localPitchDeg/localRollDeg`（度，作用在朝向用户的基础姿态之上）。
 */
data class WindowPose(
    val azimuthDeg: Float = 0f,
    val radiusMeters: Float = 1.6f,
    val heightMeters: Float = WindowChromeMetrics.defaultHeightMeters,
    val localYawDeg: Float = 0f,
    val localPitchDeg: Float = 0f,
    val localRollDeg: Float = 0f,
) {
    /** 换算到 Standing 空间位姿（极点位于原点、正前方为 -Z）。 */
    fun toWorldTransform(): WindowWorldTransform {
        val rad = azimuthDeg * kotlin.math.PI.toFloat() / 180f
        return WindowWorldTransform(
            x = radiusMeters * sin(rad),
            y = heightMeters,
            z = -radiusMeters * cos(rad),
            yawDeg = -azimuthDeg + localYawDeg,
            pitchDeg = localPitchDeg,
            rollDeg = localRollDeg,
        )
    }

    /** 由 Standing 世界坐标反算极坐标位姿，保留当前局部旋转。 */
    fun withWorldPosition(xMeters: Float, yMeters: Float, zMeters: Float): WindowPose {
        val radius = kotlin.math.sqrt(xMeters * xMeters + zMeters * zMeters)
            .coerceIn(WindowChromeMetrics.minRadiusMeters, WindowChromeMetrics.maxRadiusMeters)
        val azimuth = kotlin.math.atan2(xMeters, -zMeters) * 180f / kotlin.math.PI.toFloat()
        val height = yMeters.coerceIn(WindowChromeMetrics.minHeightMeters, WindowChromeMetrics.maxHeightMeters)
        return copy(azimuthDeg = azimuth, radiusMeters = radius, heightMeters = height)
    }
}
