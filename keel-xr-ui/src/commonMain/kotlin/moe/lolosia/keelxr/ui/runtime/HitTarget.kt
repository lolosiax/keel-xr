package moe.lolosia.keelxr.ui.runtime

/** 命中的交互目标（绝对 dp 坐标 + 节点快照）。 */
data class HitTarget(
    val id: String,
    val node: UiNode,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)
