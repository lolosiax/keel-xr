package moe.lolosia.keelxr.ui.window

/**
 * 窗口完整可持久化状态（宿主配置与外部窗口历史记录共用）。
 * 可空字段表示旧配置未保存该项，应用时保留当前值；[closed] 表示用户通过窗口边框关闭。
 */
data class WindowPersistedState(
    val azimuthDeg: Float? = null,
    val radiusMeters: Float? = null,
    val heightMeters: Float? = null,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val logicalWidthDp: Float? = null,
    val logicalHeightDp: Float? = null,
    val dpi: Float? = null,
    val widthMetersAtDpi1: Float? = null,
    val opacity: Float = 1f,
    val placement: String = "",
    val followDistance: Float? = null,
    val keepHorizon: Boolean? = null,
    val curvedSurface: Boolean? = null,
    val curveRadius: Float? = null,
    val lodOverride: String = "",
    val resolutionScale: Float = 1.0f,
    /** 窗口主题配色 id；空串表示跟随系统主题。 */
    val themeId: String = "",
    val closed: Boolean = false,
)
