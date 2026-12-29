package moe.lolosia.keelxr.ui.ime

/** 系统输入法隐藏宿主回传的事件（与 keel_xr_ime_event 对应）。 */
sealed interface KeyboardImeEvent {
    data class Text(val text: String) : KeyboardImeEvent

    data class Composition(val text: String, val cursor: Int, val composing: Boolean) : KeyboardImeEvent

    data class Candidates(val items: List<String>, val selection: Int, val composing: Boolean) : KeyboardImeEvent

    data class Key(val virtualKey: Int, val composing: Boolean) : KeyboardImeEvent

    data class Status(val flags: Int, val imeName: String) : KeyboardImeEvent

    companion object {
        const val TYPE_TEXT = 1
        const val TYPE_COMPOSITION = 2
        const val TYPE_CANDIDATES = 3
        const val TYPE_KEY = 4
        const val TYPE_STATUS = 5

        const val STATUS_CHINESE = 1
        const val STATUS_COMPOSING = 2
        const val STATUS_FOCUSED = 4
    }
}
