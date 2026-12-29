package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘形态：传统指针/鼠标布局与触屏平板布局，几何比例来自微软 OSK 截图测量。 */
enum class VirtualKeyboardVariant {
    TRADITIONAL,
    TABLET;

    val displayName: String
        get() = when (this) {
            TRADITIONAL -> "传统"
            TABLET -> "平板"
        }
}
