package moe.lolosia.keelxr.ui.window

/** 正在进行中的边框拖拽会话（缩放 / DPI / 极坐标移动）。 */
sealed interface WindowDrag {
    /** 长胶囊极坐标移动。 */
    data class Move(
        val startNormX: Float,
        val startNormY: Float,
        val startPose: WindowPose,
        val surfaceWidthDp: Float,
        val surfaceHeightDp: Float,
        var lastEmitMs: Long,
    ) : WindowDrag

    /** 右下角正方形缩放。 */
    data class Resize(
        val startNormX: Float,
        val startNormY: Float,
        val startWidthDp: Float,
        val startHeightDp: Float,
        val startSurfaceWidthDp: Float,
        val startSurfaceHeightDp: Float,
        var lastNormX: Float,
        var lastNormY: Float,
        var accumWidthDp: Float = 0f,
        var accumHeightDp: Float = 0f,
        var lastEmitMs: Long,
    ) : WindowDrag

    /** 纵向 DPI 滑条。 */
    data class Dpi(
        val startDpi: Float,
        val track: WindowRect,
        /** 拖拽开始时的表面高度 dp：DPI 改变会改变界面 dp 密度，滑条映射必须用冻结基准。 */
        val surfaceHeightDp: Float,
        var lastEmitMs: Long,
    ) : WindowDrag
}
