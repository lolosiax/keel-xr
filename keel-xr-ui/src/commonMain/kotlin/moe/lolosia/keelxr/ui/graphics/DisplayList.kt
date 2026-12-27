package moe.lolosia.keelxr.ui.graphics

/** 一帧 UI 的完整绘制指令与背景色；后端只执行，不保存任何控件状态。 */
data class DisplayList(
    val width: Float,
    val height: Float,
    val backgroundColor: UiColor,
    val commands: List<DrawCommand>,
    /** 指令引用到的图片资源（按 id 去重）；无图片时为空映射。 */
    val images: Map<String, ImageResource> = emptyMap(),
)
