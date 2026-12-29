package moe.lolosia.keelxr.ui.runtime

/** 命中的交互目标（绝对 dp 坐标 + 节点快照）。 */
data class HitTarget(
    val id: String,
    val node: UiNode,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    /** TextField 输入区相对节点顶部的偏移与高度（布局时写入，用于多行光标命中）。 */
    val fieldOffsetY: Float = 0f,
    val fieldHeight: Float = 0f,
)
