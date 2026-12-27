package moe.lolosia.keelxr.ui.window

/**
 * 基准边框布局（dp，左上原点）。
 *
 * 窗口卡片（云母本体）为 [card]，只含标题与内容；底部胶囊条、右侧纵向 DPI 竖条、
 * 右下角正方形缩放按钮均位于卡片外部、表面透明区域中：
 * 表面尺寸 = card + 右侧 DPI 列（30dp）+ 底部操作条（46dp）。
 * 只读态仅隐藏控件，卡片与内容区域尺寸保持不变。
 */
data class WindowLayout(
    val cardWidth: Float,
    val cardHeight: Float,
    val surfaceWidth: Float,
    val surfaceHeight: Float,
    val card: WindowRect,
    val title: WindowRect,
    val content: WindowRect,
    val dpiColumn: WindowRect,
    val dpiTrack: WindowRect,
    val strip: WindowRect,
    val capsule: WindowRect,
    val extCapsule: WindowRect,
    val resizeButton: WindowRect,
    val lockButton: WindowRect,
    val moveButton: WindowRect,
    val closeButton: WindowRect,
    val settingsButton: WindowRect,
    val placementButton: WindowRect,
    val axesButton: WindowRect,
) {

    fun buttonRect(button: WindowChromeButton): WindowRect = when (button) {
        WindowChromeButton.SETTINGS -> settingsButton
        WindowChromeButton.PLACEMENT -> placementButton
        WindowChromeButton.AXES -> axesButton
        WindowChromeButton.LOCK -> lockButton
        WindowChromeButton.MOVE -> moveButton
        WindowChromeButton.CLOSE -> closeButton
    }

    fun compactButtons(): List<Pair<WindowChromeButton, WindowRect>> = listOf(
        WindowChromeButton.LOCK to lockButton,
        WindowChromeButton.MOVE to moveButton,
        WindowChromeButton.CLOSE to closeButton,
    )

    fun extButtons(): List<Pair<WindowChromeButton, WindowRect>> = listOf(
        WindowChromeButton.SETTINGS to settingsButton,
        WindowChromeButton.PLACEMENT to placementButton,
        WindowChromeButton.AXES to axesButton,
    )

    /**
     * 命中测试：只在操作模式下生效。扩展工具栏仅在 [expandedToolbar] 为 true 时可命中；
     * 锁定时 DPI 滑条与缩放按钮不可见也不可命中。透明操作区空白返回 [WindowHitKind.BLANK]。
     */
    fun hitTest(x: Float, y: Float, expandedToolbar: Boolean, locked: Boolean, operate: Boolean): WindowHit {
        if (!operate) return WindowHit.None
        if (x < 0f || y < 0f || x >= surfaceWidth || y >= surfaceHeight) return WindowHit.None
        if (expandedToolbar) {
            for ((button, rect) in extButtons()) {
                if (rect.contains(x, y)) return WindowHit(WindowHitKind.EXT_BUTTON, button)
            }
        }
        for ((button, rect) in compactButtons()) {
            if (rect.contains(x, y)) return WindowHit(WindowHitKind.CAPSULE_BUTTON, button)
        }
        if (!locked) {
            if (resizeButton.contains(x, y)) return WindowHit(WindowHitKind.RESIZE)
            if (dpiTrack.contains(x, y)) return WindowHit(WindowHitKind.DPI_TRACK)
        }
        if (content.contains(x, y)) return WindowHit.Content
        if (card.contains(x, y)) return WindowHit.Card
        return WindowHit.Blank
    }

    companion object {
        fun compute(cardWidth: Float, cardHeight: Float): WindowLayout {
            val w = cardWidth.coerceAtLeast(1f)
            val h = cardHeight.coerceAtLeast(1f)
            val m = WindowChromeMetrics
            val surfaceWidth = w + m.dpiColumnWidth
            val surfaceHeight = h + m.stripHeight

            val card = WindowRect(0f, 0f, w, h)
            val title = WindowRect(0f, 0f, w, minOf(m.titleHeight, h))
            val content = WindowRect(0f, title.height, w, (h - title.height).coerceAtLeast(0f))

            val dpiColumn = WindowRect(w, title.height, m.dpiColumnWidth, content.height)
            val trackHeight = minOf(m.dpiTrackHeight, (dpiColumn.height - 24f).coerceAtLeast(40f))
            val dpiTrack = WindowRect(
                x = dpiColumn.x + (m.dpiColumnWidth - m.dpiTrackWidth) / 2f,
                y = dpiColumn.y + (dpiColumn.height - trackHeight) / 2f,
                width = m.dpiTrackWidth,
                height = trackHeight,
            )

            val strip = WindowRect(0f, h, w, m.stripHeight)
            val capsuleWidth = m.compactCapsuleWidth
            val capsule = WindowRect(
                x = (w - capsuleWidth) / 2f,
                y = h + (m.stripHeight - m.capsuleHeight) / 2f,
                width = capsuleWidth,
                height = m.capsuleHeight,
            )
            val extCapsule = WindowRect(
                x = capsule.x - m.extGap - m.extCapsuleWidth,
                y = capsule.y,
                width = m.extCapsuleWidth,
                height = m.capsuleHeight,
            )

            val buttonY = capsule.y + (m.capsuleHeight - m.buttonSize) / 2f
            val lockX = capsule.x + m.capsulePadding
            val moveX = lockX + m.buttonSize + m.capsuleGap
            val closeX = moveX + m.moveButtonWidth + m.capsuleGap
            val lockButton = WindowRect(lockX, buttonY, m.buttonSize, m.buttonSize)
            val moveButton = WindowRect(moveX, buttonY, m.moveButtonWidth, m.buttonSize)
            val closeButton = WindowRect(closeX, buttonY, m.buttonSize, m.buttonSize)

            val extButtonY = extCapsule.y + (m.capsuleHeight - m.buttonSize) / 2f
            val settingsX = extCapsule.x + m.capsulePadding
            val placementX = settingsX + m.buttonSize + m.capsuleGap
            val axesX = placementX + m.buttonSize + m.capsuleGap
            val settingsButton = WindowRect(settingsX, extButtonY, m.buttonSize, m.buttonSize)
            val placementButton = WindowRect(placementX, extButtonY, m.buttonSize, m.buttonSize)
            val axesButton = WindowRect(axesX, extButtonY, m.buttonSize, m.buttonSize)

            val resizeButton = WindowRect(
                x = w - m.resizeButtonSize,
                y = h + (m.stripHeight - m.resizeButtonSize) / 2f,
                width = m.resizeButtonSize,
                height = m.resizeButtonSize,
            )

            return WindowLayout(
                cardWidth = w,
                cardHeight = h,
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
                card = card,
                title = title,
                content = content,
                dpiColumn = dpiColumn,
                dpiTrack = dpiTrack,
                strip = strip,
                capsule = capsule,
                extCapsule = extCapsule,
                resizeButton = resizeButton,
                lockButton = lockButton,
                moveButton = moveButton,
                closeButton = closeButton,
                settingsButton = settingsButton,
                placementButton = placementButton,
                axesButton = axesButton,
            )
        }
    }
}
