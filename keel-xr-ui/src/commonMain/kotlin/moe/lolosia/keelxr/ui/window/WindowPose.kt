package moe.lolosia.keelxr.ui.window

import moe.lolosia.keelxr.api.WindowWorldTransform
import kotlin.math.cos
import kotlin.math.sin

/**
 * 围绕用户的极坐标位姿：方位角 θ（0° 为初始正前方，向右为正）、半径 r（米）、离地高度 y（米）。
 * 窗口始终正面朝向极点（保持水平不倾斜），与设计文档 6.4 一致。
 */
data class WindowPose(
    val azimuthDeg: Float = 0f,
    val radiusMeters: Float = 1.6f,
    val heightMeters: Float = WindowChromeMetrics.defaultHeightMeters,
) {
    /** 换算到 Standing 空间位姿（极点位于原点、正前方为 -Z）。 */
    fun toWorldTransform(): WindowWorldTransform {
        val rad = azimuthDeg * kotlin.math.PI.toFloat() / 180f
        return WindowWorldTransform(
            x = radiusMeters * sin(rad),
            y = heightMeters,
            z = -radiusMeters * cos(rad),
            yawDeg = -azimuthDeg,
            pitchDeg = 0f,
            rollDeg = 0f,
        )
    }
}
