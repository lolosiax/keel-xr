package moe.lolosia.keelxr.ui.graphics

/** DisplayList 的扁平绘制指令（与具体后端无关，逻辑像素坐标）。 */
sealed interface DrawCommand {

    data class RoundRect(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val radius: Float,
        val fill: UiColor = UiColor.Transparent,
        val fillGradientEnd: UiColor = UiColor.Transparent,
        val border: UiColor = UiColor.Transparent,
        val borderWidth: Float = 0f,
        val shadowColor: UiColor = UiColor.Transparent,
        val shadowBlur: Float = 0f,
        val shadowOffsetY: Float = 0f,
    ) : DrawCommand

    data class Text(
        val x: Float,
        val y: Float,
        val text: String,
        val fontSize: Float,
        val color: UiColor,
        val weight: Int = 400,
        val maxWidth: Float = 0f,
        val maxHeight: Float = 0f,
        val monospace: Boolean = false,
    ) : DrawCommand

    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val color: UiColor,
        val width: Float = 1f,
    ) : DrawCommand

    data class Circle(
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val fill: UiColor = UiColor.Transparent,
        val border: UiColor = UiColor.Transparent,
        val borderWidth: Float = 0f,
    ) : DrawCommand

    data class PushClip(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val radius: Float = 0f,
    ) : DrawCommand

    data object PopClip : DrawCommand
}
