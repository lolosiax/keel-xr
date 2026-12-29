package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘纯 UI 状态；候选内容与输入法组合态由宿主/演示控制器维护。 */
data class VirtualKeyboardState(
    val page: VirtualKeyboardPage = VirtualKeyboardPage.LETTERS,
    val variant: VirtualKeyboardVariant = VirtualKeyboardVariant.TRADITIONAL,
    val language: VirtualKeyboardLanguage = VirtualKeyboardLanguage.CHINESE,
    val inputMethodLabel: String = "输入法",
    val shifted: Boolean = false,
    /** CapsLock 独立锁定状态：与 Shift 一次性上档不同，跨字符保持，仅在切换中英文/输入法时解除。 */
    val capsLocked: Boolean = false,
    val candidateExpanded: Boolean = false,
    val candidatePage: Int = 0,
    val selectedIndex: Int = 0,
    val symbolCategory: Int = 0,
    val symbolLocked: Boolean = false,
)
