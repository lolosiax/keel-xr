package moe.lolosia.keelxr.ui.ime

/**
 * 虚拟键盘单个按键定义；[weight] 为行内宽度权重。
 * [hint] 用于双标签键（数字/符号上档、平板数字提示、功能键副标题）；
 * [hintCorner] 为 true 时提示画在左上角，否则画在键顶居中。
 */
data class VirtualKey(
    val id: String,
    val label: String,
    val action: VirtualKeyboardAction,
    val text: String = "",
    val weight: Float = 1f,
    val hint: String = "",
    val hintCorner: Boolean = false,
    val icon: VirtualKeyIcon = VirtualKeyIcon.NONE,
)
