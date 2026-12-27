package moe.lolosia.keelxr.ui.runtime

import moe.lolosia.keelxr.ui.graphics.UiColor

/** 节点通用布局/外观修饰符；链式调用返回新实例。 */
data class Modifier(
    val widthDp: Float? = null,
    val heightDp: Float? = null,
    val fillMaxWidth: Boolean = false,
    val paddingStart: Float = 0f,
    val paddingEnd: Float = 0f,
    val paddingTop: Float = 0f,
    val paddingBottom: Float = 0f,
    val weight: Float = 0f,
    val background: UiColor? = null,
    val backgroundRadius: Float = 0f,
    val border: UiColor? = null,
    val borderWidth: Float = 0f,
    val minHeight: Float? = null,
    val fillMaxHeight: Boolean = false,
    val align: ContentAlignment? = null,
    val horizontalAlign: HorizontalAlignment? = null,
    val clickableId: String? = null,
    val onClick: (() -> Unit)? = null,
    val clickableEnabled: Boolean = true,
) {
    fun width(dp: Float): Modifier = copy(widthDp = dp)
    fun height(dp: Float): Modifier = copy(heightDp = dp)
    fun fillMaxWidth(): Modifier = copy(fillMaxWidth = true)
    fun fillMaxHeight(): Modifier = copy(fillMaxHeight = true)
    fun padding(all: Float): Modifier = copy(
        paddingStart = all,
        paddingEnd = all,
        paddingTop = all,
        paddingBottom = all,
    )
    fun padding(horizontal: Float, vertical: Float): Modifier = copy(
        paddingStart = horizontal,
        paddingEnd = horizontal,
        paddingTop = vertical,
        paddingBottom = vertical,
    )
    fun paddingStart(value: Float): Modifier = copy(paddingStart = value)
    fun paddingEnd(value: Float): Modifier = copy(paddingEnd = value)
    fun paddingTop(value: Float): Modifier = copy(paddingTop = value)
    fun paddingBottom(value: Float): Modifier = copy(paddingBottom = value)
    fun weight(value: Float): Modifier = copy(weight = value)
    fun background(color: UiColor, radius: Float = 0f): Modifier =
        copy(background = color, backgroundRadius = radius)
    fun border(color: UiColor, width: Float = 1f, radius: Float = 0f): Modifier =
        copy(border = color, borderWidth = width, backgroundRadius = if (backgroundRadius == 0f) radius else backgroundRadius)
    fun minHeight(value: Float): Modifier = copy(minHeight = value)

    /** Box 子节点按二维对齐；Row/Column 中由具体容器决定是否生效。 */
    fun align(value: ContentAlignment): Modifier = copy(align = value)

    /** 纵向容器子节点的水平对齐覆盖。 */
    fun align(value: HorizontalAlignment): Modifier = copy(horizontalAlign = value)

    /** 任意节点点击：悬停/按下/焦点态使用 [id]，命中与键盘激活由运行时统一分发。 */
    fun clickable(
        id: String,
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ): Modifier = copy(clickableId = id, onClick = onClick, clickableEnabled = enabled)
}
