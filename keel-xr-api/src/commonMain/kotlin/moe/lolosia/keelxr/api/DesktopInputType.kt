package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 桌面主面板内容区输入事件类型（仅选中页面的拥有者接收）。 */
@Serializable
enum class DesktopInputType {
    POINTER_MOVE,
    POINTER_DOWN,
    POINTER_UP,
    WHEEL,
    KEY_CHAR,
    KEY_BACKSPACE,
    KEY_ENTER,
    KEY_ESCAPE,
    FILE_DROP,
    RESIZE,
    FOCUS,
    BLUR,
    KEY_DELETE,
    KEY_LEFT,
    KEY_RIGHT,
    KEY_UP,
    KEY_DOWN,
    KEY_HOME,
    KEY_END,
}
