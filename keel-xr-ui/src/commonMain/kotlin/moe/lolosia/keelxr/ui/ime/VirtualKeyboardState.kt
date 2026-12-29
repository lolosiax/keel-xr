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
    /** VR 键盘弹窗是否显示窗口控件（标题栏/DPI 竖条/缩放按钮/工具栏）；由键盘上的“窗口控件”键切换。 */
    val windowChromeVisible: Boolean = false,
)
