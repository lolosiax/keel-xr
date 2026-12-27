package moe.lolosia.keelxr.ui.runtime

/** 一次布局后的盒子：绝对坐标（dp）+ 裁剪区 + 子节点；供绘制、命中与 lint 共用。 */
class LayoutBox(val node: UiNode) {
    var x: Float = 0f
    var y: Float = 0f
    var width: Float = 0f
    var height: Float = 0f

    var clipX: Float = 0f
    var clipY: Float = 0f
    var clipWidth: Float = Float.MAX_VALUE
    var clipHeight: Float = Float.MAX_VALUE

    var contentHeight: Float = 0f
    var textMaxWidth: Float = 0f
    val children: MutableList<LayoutBox> = mutableListOf()

    /** 文本节点排版后的逐行内容与行高，供绘制与跨后端一致对齐。 */
    var textLines: List<String> = emptyList()
    var lineHeight: Float = 0f

    /** Scroll 的当前偏移与最大可滚动距离（供滚动条绘制）。 */
    var scrollOffset: Float = 0f
    var maxScroll: Float = 0f

    /** TextField 输入区域相对节点顶部的偏移与高度。 */
    var fieldOffsetY: Float = 0f
    var fieldHeight: Float = 0f

    /** 节点内部子命中区域（相对节点左上角，place 时不做平移）。 */
    var slots: List<LayoutSlot> = emptyList()

    fun containsPoint(px: Float, py: Float): Boolean =
        px >= x && py >= y && px <= x + width && py <= y + height &&
            px >= clipX && py >= clipY && px <= clipX + clipWidth && py <= clipY + clipHeight
}
