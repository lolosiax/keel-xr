package moe.lolosia.keelxr.ui.ime

/**
 * XR 虚拟键盘弹窗的按键作用目标：宿主自身的 UiRuntime 与外部窗口拥有者共用同一套按键语义。
 * 返回 false 表示目标未接受该输入（用于字符键入后复位 Shift 状态等）。
 */
interface KeyboardInputTarget {
    /** 当前输入框是否允许中文输入法组合（密码/数字等亲和为 false）。 */
    val acceptsChineseIme: Boolean get() = true
    /** 当前输入框是否已有文本（用于候选条右上角展开按钮可见性）。 */
    val hasCommittedText: Boolean get() = false

    fun insertText(text: String): Boolean
    fun onKeyBackspace(): Boolean
    fun onKeyEnter(): Boolean
    fun onKeyDelete(): Boolean
    fun onKeyEscape(): Boolean = clearFocus()
    fun onKeyHome(): Boolean = false
    fun onKeyEnd(): Boolean = false
    fun focusNextTextField(): Boolean
    fun clearFocus(): Boolean
    fun moveCaret(delta: Int): Boolean
    fun commitImeText(text: String): Boolean = insertText(text)
    fun setImeComposition(text: String, cursor: Int): Boolean = false
    fun clearImeComposition(): Boolean = true
}
