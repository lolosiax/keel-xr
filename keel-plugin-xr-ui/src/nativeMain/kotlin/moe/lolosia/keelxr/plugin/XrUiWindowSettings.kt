package moe.lolosia.keelxr.plugin

import kotlinx.serialization.Serializable

/** 单个窗口持久化到插件配置的状态（缺省字段表示未保存，不覆盖默认/环境变量）。 */
@Serializable
data class XrUiWindowSettings(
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
    /** 用户是否通过窗口边框关闭；重新注册同 key 即重新打开并清除。 */
    val closed: Boolean = false,
)
