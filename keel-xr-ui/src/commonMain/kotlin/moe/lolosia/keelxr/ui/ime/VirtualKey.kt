package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘单个按键定义；[weight] 为行内宽度权重。 */
data class VirtualKey(
    val id: String,
    val label: String,
    val action: VirtualKeyboardAction,
    val text: String = "",
    val weight: Float = 1f,
)
