package moe.lolosia.keelxr.ui.runtime

/** 节点内部的子命中区域（标签页项、星标、按钮等），坐标相对所属节点左上角。 */
data class LayoutSlot(
    val id: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    fun contains(px: Float, py: Float): Boolean =
        px >= x && py >= y && px <= x + width && py <= y + height
}
