package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘纯 UI 状态；候选内容与输入法组合态由宿主/演示控制器维护。 */
data class VirtualKeyboardState(
    val page: VirtualKeyboardPage = VirtualKeyboardPage.LETTERS,
    val variant: VirtualKeyboardVariant = VirtualKeyboardVariant.TRADITIONAL,
    val language: VirtualKeyboardLanguage = VirtualKeyboardLanguage.CHINESE,
    val inputMethodLabel: String = "输入法",
    val shifted: Boolean = false,
    val candidateExpanded: Boolean = false,
    val candidatePage: Int = 0,
    val selectedIndex: Int = 0,
)
