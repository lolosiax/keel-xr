package moe.lolosia.keelxr.ui.gizmo

/** 坐标轴 Gizmo 与 3D Surface 的固定形态常量（dp / 米 / 度）；布局不随主题变化。 */
object GizmoMetrics {
    const val SURFACE_SIZE_DP = 360f
    const val SURFACE_WIDTH_METERS = 0.35f
    const val ANCHOR_OFFSET_METERS = 0.055f
    const val OVERLAY_KEY_PREFIX = "keel-xr.gizmo."

    /** 模型空间 1 单位对应的世界米数（轴全长 1.0 单位 = 0.20m）。 */
    const val METERS_PER_UNIT = 0.20f
    const val AXIS_LENGTH_UNITS = 1.0f
    const val RING_RADIUS_UNITS = 0.78f

    /** 平移吸附/刻度：大刻度 0.10m，小刻度 0.01m（0.20m 轴上的 0.05 单位与 0.5 单位）。 */
    const val TRANSLATE_MAJOR_M = 0.10f
    const val TRANSLATE_MINOR_M = 0.01f
    const val TRANSLATE_MINOR_UNITS = TRANSLATE_MINOR_M / METERS_PER_UNIT
    const val TRANSLATE_MAJOR_UNITS = TRANSLATE_MAJOR_M / METERS_PER_UNIT

    /** 旋转刻度/吸附：大刻度 15°，小刻度 5°。 */
    const val ROTATE_MAJOR_DEG = 15f
    const val ROTATE_MINOR_DEG = 5f

    /** 命中阈值（dp）：距轴段/环折线 12dp 内；中心方块 24dp。 */
    const val HIT_THRESHOLD_DP = 12f
    const val CENTER_BOX_DP = 24f

    /** 假 3D 投影相机：绕 Y 偏航 32°、抬头 22°、距原点 3.4 单位、焦距 360 单位（原点处约 106px/单位）。 */
    const val CAMERA_YAW_DEG = 32f
    const val CAMERA_PITCH_DEG = 22f
    const val CAMERA_DISTANCE_UNITS = 3.4f
    const val FOCAL_UNITS = 360f

    fun overlayKey(windowKey: String): String = "$OVERLAY_KEY_PREFIX$windowKey"
}
