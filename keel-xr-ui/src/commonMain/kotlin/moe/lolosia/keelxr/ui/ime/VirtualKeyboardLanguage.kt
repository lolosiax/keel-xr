package moe.lolosia.keelxr.ui.ime

/**
 * 键盘语言/布局；目前只实现中文拼音与英文 QWERTY。
 * 后续按路线图扩展日文、韩文、繁体中文等地区键盘（低优先级）。
 */
enum class VirtualKeyboardLanguage(val displayName: String) {
    CHINESE("中文"),
    ENGLISH("English");

    val switchLabel: String
        get() = when (this) {
            CHINESE -> "中/EN"
            ENGLISH -> "EN/中"
        }
}
