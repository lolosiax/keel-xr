package moe.lolosia.keelxr.ui.ime

/**
 * 一行虚拟按键；[heightScale] 用于微软传统布局较矮的数字行，
 * [leadingInset]/[trailingInset] 为以标准键宽为单位的行缩进（平板布局的错位行）。
 */
data class VirtualKeyboardRow(
    val keys: List<VirtualKey>,
    val heightScale: Float = 1f,
    val leadingInset: Float = 0f,
    val trailingInset: Float = 0f,
)
