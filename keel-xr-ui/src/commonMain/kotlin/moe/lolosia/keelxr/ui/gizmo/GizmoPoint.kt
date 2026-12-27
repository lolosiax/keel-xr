package moe.lolosia.keelxr.ui.gizmo

/** 假 3D 投影后的屏幕点（表面 dp，左上原点）与相机深度（单位，正数在前方）。 */
data class GizmoPoint(
    val x: Float,
    val y: Float,
    val depth: Float,
)
