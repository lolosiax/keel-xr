package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘形态：传统指针/鼠标布局、触屏平板布局与 Android 风格普通 UI 布局。 */
enum class VirtualKeyboardVariant {
    TRADITIONAL,
    TABLET,
    ANDROID;

    val displayName: String
        get() = when (this) {
            TRADITIONAL -> "传统"
            TABLET -> "平板"
            ANDROID -> "Android"
        }
}
