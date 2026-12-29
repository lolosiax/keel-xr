package moe.lolosia.keelxr.ui.runtime

/**
 * 当前聚焦输入框的输入亲和性（类似 Android InputType），
 * 供系统输入法与虚拟键盘判断应展示数字、密码还是中文通用键盘。
 */
data class InputAffinity(
    val keyboardType: KeyboardType = KeyboardType.Text,
    val password: Boolean = false,
    val numericOnly: Boolean = false,
    val multiline: Boolean = false,
    val maxLength: Int = 0,
    val value: String = "",
) {

    val isPassword: Boolean
        get() = password || keyboardType == KeyboardType.Password

    val isNumeric: Boolean
        get() = numericOnly || keyboardType == KeyboardType.Numeric

    val isEmail: Boolean
        get() = keyboardType == KeyboardType.Email

    /** 只有普通文本输入框允许把字母交给系统中文输入法，密码/数字/邮箱走直输。 */
    val acceptsChineseIme: Boolean
        get() = !isPassword && !isNumeric && !isEmail

    val hasText: Boolean
        get() = value.isNotEmpty()

    val displayName: String
        get() = when {
            isPassword -> "密码"
            isNumeric -> "数字"
            isEmail -> "邮箱"
            multiline -> "多行文本"
            else -> "文本"
        }
}
