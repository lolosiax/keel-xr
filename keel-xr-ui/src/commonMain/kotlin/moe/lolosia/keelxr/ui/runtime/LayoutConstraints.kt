package moe.lolosia.keelxr.ui.runtime

/** 布局约束；minWidth 用于 Row 权重分配后的强制宽度。 */
data class LayoutConstraints(
    val maxWidth: Float,
    val maxHeight: Float,
    val minWidth: Float = 0f,
)
