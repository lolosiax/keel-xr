package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘区域内的命中结果；不在此列内的坐标交还给页面 UI。 */
sealed interface VirtualKeyboardHit {
    data class Key(val key: VirtualKey) : VirtualKeyboardHit

    data class Candidate(val index: Int) : VirtualKeyboardHit

    data class Category(val index: Int) : VirtualKeyboardHit

    data class Control(val control: KeyboardControl) : VirtualKeyboardHit

    /** 用于悬停/按下高亮的稳定标识。 */
    val hoverId: String
        get() = when (this) {
            is Key -> key.id
            is Candidate -> "cand:$index"
            is Category -> "category:$index"
            is Control -> "control:${control.name}"
        }
}
