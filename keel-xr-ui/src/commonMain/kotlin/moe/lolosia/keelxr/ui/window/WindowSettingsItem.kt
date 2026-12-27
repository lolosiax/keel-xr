package moe.lolosia.keelxr.ui.window

/** 设置对话框中的一行控件：布局矩形、步进器 -/+ 子矩形、当前值与是否可用。 */
data class WindowSettingsItem(
    val id: WindowSettingsId,
    val style: WindowSettingsStyle,
    val label: String,
    val value: String,
    val rect: WindowRect,
    val minusRect: WindowRect? = null,
    val plusRect: WindowRect? = null,
    val active: Boolean = false,
    val enabled: Boolean = true,
)
