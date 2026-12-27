package moe.lolosia.keelxr.api

/**
 * 悬浮窗口的输入路由模式。
 *
 * [cValue] 与既有 C ABI / 跨插件 JSON 中的 `none` / `pointer` / `touch` / `steamvr` 保持兼容。
 */
enum class OverlayInputMode(val cValue: Int, val wireName: String) {
    NONE(0, "none"),
    POINTER(1, "pointer"),
    TOUCH(2, "touch"),
    STEAMVR(3, "steamvr");

    companion object {
        fun fromWire(value: String?): OverlayInputMode =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: NONE

        fun fromCValue(value: Int): OverlayInputMode =
            entries.firstOrNull { it.cValue == value } ?: NONE
    }
}
