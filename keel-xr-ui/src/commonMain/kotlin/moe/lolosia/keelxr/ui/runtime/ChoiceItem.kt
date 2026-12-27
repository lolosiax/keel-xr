package moe.lolosia.keelxr.ui.runtime

/** 标签页、分段选择、侧边导航共用的简单选项结构；glyph 可为图标名或文字符号。 */
data class ChoiceItem(
    val id: String,
    val label: String,
    val glyph: String = "",
    val badge: String = "",
)
