package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 桌面主面板页面生命周期事件类型。 */
@Serializable
enum class DesktopPageEventType {
    SELECTED,
    HIDDEN,
    CLOSED,
}
