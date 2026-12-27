package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 单个 LOD 档位及其相对基础栅格的倍率。 */
@Serializable
data class LodTierConfig(
    val tier: LodTier,
    val scale: Float,
)
