package moe.lolosia.keelxr.api

/** 触控事件阶段，数值与既有 C ABI 的 `VRCP_TOUCH_*` 对齐。 */
enum class OverlayTouchState(val cValue: Int) {
    MOVE(0),
    DOWN(1),
    UP(2);

    companion object {
        fun fromCValue(value: Int): OverlayTouchState =
            entries.firstOrNull { it.cValue == value } ?: MOVE
    }
}
