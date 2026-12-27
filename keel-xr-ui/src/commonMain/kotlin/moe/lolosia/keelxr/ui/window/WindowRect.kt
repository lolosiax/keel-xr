package moe.lolosia.keelxr.ui.window

/** 窗口内部 dp 矩形（左上原点）；Windows 风格命中测试与绘制共用。 */
data class WindowRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = x + width
    val bottom: Float get() = y + height
    val centerX: Float get() = x + width / 2f
    val centerY: Float get() = y + height / 2f

    fun contains(px: Float, py: Float): Boolean = px >= x && px < right && py >= y && py < bottom

    fun containsInclusive(px: Float, py: Float): Boolean = px >= x && px <= right && py >= y && py <= bottom

    fun expanded(dx: Float, dy: Float): WindowRect = WindowRect(x - dx, y - dy, width + dx * 2f, height + dy * 2f)
}
