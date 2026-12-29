package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 外部窗口拥有者收到的内容区输入事件类型（基准边框控件由 keel-xr 宿主处理，不下发）。 */
@Serializable
enum class WindowInputType {
    POINTER_MOVE,
    POINTER_DOWN,
    POINTER_UP,
    WHEEL,
    KEY_CHAR,
    KEY_BACKSPACE,
    KEY_ENTER,
    KEY_CLOSE,
    TEXT_INPUT,
    KEY_DELETE,
    KEY_TAB,
    KEY_ESCAPE,
    CARET_LEFT,
    CARET_RIGHT,
    CARET_UP,
    CARET_DOWN,
    KEY_HOME,
    KEY_END,
    IME_COMPOSITION,
    IME_CLEAR_COMPOSITION,
    IME_COMMIT_TEXT,
}
