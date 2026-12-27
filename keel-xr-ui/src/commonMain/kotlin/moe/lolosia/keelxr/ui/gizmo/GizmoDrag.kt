package moe.lolosia.keelxr.ui.gizmo

/**
 * 一次坐标轴拖拽的快照与累计结果：起点世界坐标/旋转、按下时的表面坐标与环起始角，
 * 以及当前吸附后的位移（米）/角度（度）与最近一次触觉刻度序号。
 */
data class GizmoDrag(
    val handle: GizmoHandle,
    val startWorldX: Float,
    val startWorldY: Float,
    val startWorldZ: Float,
    val startYawDeg: Float,
    val startPitchDeg: Float,
    val startRollDeg: Float,
    val startPointerX: Float,
    val startPointerY: Float,
    val startRingAngleDeg: Float,
    var snap: Boolean,
) {
    var valueMeters: Float = 0f
    var valueMetersX: Float = 0f
    var valueMetersY: Float = 0f
    var valueDeg: Float = 0f
    var tickIndex: Int = Int.MIN_VALUE
}
