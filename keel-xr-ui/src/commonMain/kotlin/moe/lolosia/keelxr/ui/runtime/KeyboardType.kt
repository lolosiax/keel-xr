package moe.lolosia.keelxr.ui.runtime

/** 输入框键盘类型提示；[Numeric] 额外允许小数与负号，[Email]/[Password] 仅提示宿主键盘。 */
enum class KeyboardType {
    Text,
    Numeric,
    Email,
    Password,
}
