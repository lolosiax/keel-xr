package moe.lolosia.keelxr.ui.runtime

/** Box 内容对齐与 Modifier.align 的二维对齐枚举。 */
enum class ContentAlignment {
    TopStart,
    TopCenter,
    TopEnd,
    CenterStart,
    Center,
    CenterEnd,
    BottomStart,
    BottomCenter,
    BottomEnd,
    ;

    val horizontal: HorizontalAlignment
        get() = when (this) {
            TopStart, CenterStart, BottomStart -> HorizontalAlignment.Start
            TopCenter, Center, BottomCenter -> HorizontalAlignment.Center
            TopEnd, CenterEnd, BottomEnd -> HorizontalAlignment.End
        }

    val vertical: VerticalAlignment
        get() = when (this) {
            TopStart, TopCenter, TopEnd -> VerticalAlignment.Top
            CenterStart, Center, CenterEnd -> VerticalAlignment.Center
            BottomStart, BottomCenter, BottomEnd -> VerticalAlignment.Bottom
        }
}
