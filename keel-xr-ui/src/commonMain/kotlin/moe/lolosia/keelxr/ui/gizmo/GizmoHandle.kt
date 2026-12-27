package moe.lolosia.keelxr.ui.gizmo

/** 坐标轴 Gizmo 的可拖拽手柄（类 Maya 三轴平移 + 三环旋转 + 中心平面）。 */
enum class GizmoHandle {
    X_AXIS,
    Y_AXIS,
    Z_AXIS,
    RING_X,
    RING_Y,
    RING_Z,
    CENTER,
    NONE,
    ;

    val isAxis: Boolean get() = this == X_AXIS || this == Y_AXIS || this == Z_AXIS
    val isRing: Boolean get() = this == RING_X || this == RING_Y || this == RING_Z

    /** 手柄所属坐标轴名（X / Y / Z）；CENTER/NONE 返回空串。 */
    val axisName: String
        get() = when (this) {
            X_AXIS, RING_X -> "X"
            Y_AXIS, RING_Y -> "Y"
            Z_AXIS, RING_Z -> "Z"
            else -> ""
        }
}
