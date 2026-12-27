package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口纵横比预设：默认 16:9 横屏（1280×720dp），竖版 9:16（720×1280dp）或自由比例。 */
@Serializable
enum class WindowAspect {
    LANDSCAPE_16_9,
    PORTRAIT_9_16,
    FREE,
}
