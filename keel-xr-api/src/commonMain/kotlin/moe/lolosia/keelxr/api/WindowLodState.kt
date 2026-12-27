package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 当前 LOD 档位、栅格像素尺寸与张角；[auto] 为 false 表示被强制档位。 */
@Serializable
data class WindowLodState(
    val tier: LodTier = LodTier.MEDIUM,
    val texWidth: Int = 1280,
    val texHeight: Int = 720,
    val angularDeg: Float = 0f,
    val auto: Boolean = true,
)
