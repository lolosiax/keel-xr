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

    fun containsPoint(px: Float, py: Float): Boolean =
        px >= x && py >= y && px <= x + width && py <= y + height &&
            px >= clipX && py >= clipY && px <= clipX + clipWidth && py <= clipY + clipHeight
}
