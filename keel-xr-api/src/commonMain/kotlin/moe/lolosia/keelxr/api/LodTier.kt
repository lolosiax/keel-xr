package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口自动分辨率分档（Window LOD）。 */
@Serializable
enum class LodTier {
    LOW,
    MEDIUM,
    HIGH,
}
