package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 跟随视线设置：距离、是否保持与地面水平、是否贴合视角球弧面及曲率半径。 */
@Serializable
data class FollowSettings(
    val distance: Float = 1.6f,
    val keepHorizon: Boolean = true,
    val curvedSurface: Boolean = false,
    val curveRadius: Float = 6f,
    val verticalOffset: Float = 0f,
)
