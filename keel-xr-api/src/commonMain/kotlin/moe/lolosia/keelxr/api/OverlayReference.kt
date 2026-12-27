package moe.lolosia.keelxr.api

/** 空间窗口定位参考物：便于后续从 HMD 固定扩展到世界/身体/左右手锚定。 */
enum class OverlayReference(val wireName: String) {
    WORLD("world"),
    HEAD("head"),
    BODY("body"),
    LEFT_HAND("left"),
    RIGHT_HAND("right"),
    DASHBOARD("dashboard");

    companion object {
        fun fromWire(value: String?): OverlayReference =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: HEAD
    }
}
