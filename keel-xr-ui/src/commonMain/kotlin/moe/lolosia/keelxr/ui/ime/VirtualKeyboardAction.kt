package moe.lolosia.keelxr.ui.ime

/** 虚拟按键语义；字符键通过 [VirtualKey.text] 提供实际输出文本。 */
enum class VirtualKeyboardAction {
    CHARACTER,
    SHIFT,
    BACKSPACE,
    ENTER,
    SPACE,
    SWITCH_PAGE,
    SWITCH_LANGUAGE,
    SWITCH_INPUT_METHOD,
    ESCAPE,
    TAB,
    CAPS_LOCK,
    DELETE,
    MOVE_LEFT,
    MOVE_UP,
    MOVE_DOWN,
    MOVE_RIGHT,
    VOICE,
    MODIFIER,
}
