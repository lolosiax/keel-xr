package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口内容背景是否透出 3D 场景；透明窗口可叠加背景采样毛玻璃。 */
@Serializable
enum class WindowBackground {
    OPAQUE,
    TRANSPARENT,
}
