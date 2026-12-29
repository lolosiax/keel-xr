package moe.lolosia.keelxr.ui.ime

import kotlin.math.max
import kotlin.math.min

/**
 * 虚拟键盘/候选条的布局与命中几何：纯函数，输出相对整个 surface 的矩形，
 * 供 JVM 演示、预览快照与后续 VR 指针命中共用。
 */
object VirtualKeyboardGeometry {

    data class Rect(val x: Float, val y: Float, val width: Float, val height: Float) {
        val right: Float get() = x + width
        val bottom: Float get() = y + height
        val centerX: Float get() = x + width / 2f
        val centerY: Float get() = y + height / 2f

        fun contains(px: Float, py: Float): Boolean =
            px >= x && py >= y && px <= right && py <= bottom
    }

    data class KeyRect(val key: VirtualKey, val rect: Rect)

    data class CandidateRect(val index: Int, val rect: Rect)

    data class Layout(
        val panel: Rect,
        val strip: Rect,
        val keys: List<KeyRect>,
        val collapsedCandidates: List<CandidateRect>,
        val expandButton: Rect?,
        val layoutButton: Rect,
        val hideButton: Rect,
        val expandedPanel: Rect?,
        val expandedCandidates: List<CandidateRect>,
        val pagerPrev: Rect?,
        val pagerNext: Rect?,
        val expandedPage: Int,
        val expandedPageCount: Int,
        val candidateCount: Int,
        val hasMoreCandidates: Boolean,
    ) {
        fun hit(px: Float, py: Float): VirtualKeyboardHit? {
            expandedCandidates.firstOrNull { it.rect.contains(px, py) }?.let { return VirtualKeyboardHit.Candidate(it.index) }
            pagerPrev?.takeIf { it.contains(px, py) }?.let { return VirtualKeyboardHit.Control(KeyboardControl.CANDIDATE_PREV) }
            pagerNext?.takeIf { it.contains(px, py) }?.let { return VirtualKeyboardHit.Control(KeyboardControl.CANDIDATE_NEXT) }
            expandButton?.takeIf { it.contains(px, py) }?.let { return VirtualKeyboardHit.Control(KeyboardControl.EXPAND_CANDIDATES) }
            layoutButton.takeIf { it.contains(px, py) }?.let { return VirtualKeyboardHit.Control(KeyboardControl.TOGGLE_LAYOUT) }
            if (hideButton.contains(px, py)) return VirtualKeyboardHit.Control(KeyboardControl.HIDE_KEYBOARD)
            collapsedCandidates.firstOrNull { it.rect.contains(px, py) }?.let { return VirtualKeyboardHit.Candidate(it.index) }
            keys.firstOrNull { it.rect.contains(px, py) }?.let { return VirtualKeyboardHit.Key(it.key) }
            return null
        }
    }

    fun layout(
        surfaceWidth: Float,
        surfaceHeight: Float,
        state: VirtualKeyboardState,
        candidates: List<String>,
    ): Layout {
        val m = VirtualKeyboardMetrics
        val variant = state.variant
        val rows = VirtualKeyboardLayout.rows(state)
        val panelWidth = min(m.maxWidth(variant), max(360f, surfaceWidth - 32f))
        val padding = m.panelPadding(variant)
        val innerWidth = panelWidth - padding * 2f
        val gapRatio = m.keyGapRatio(variant)
        val rowWeight = m.rowWeight(variant)
        // 微软 OSK 的键宽公式：width(w) = w * (keyW + gap) - gap，行权重和固定时基础键宽统一。
        val keyWidth = innerWidth / (rowWeight * (1f + gapRatio) - gapRatio)
        val keyGap = keyWidth * gapRatio
        val keyHeight = keyWidth * m.keyHeightRatio(variant)
        val rowHeight = rows.sumOf { (keyHeight * it.heightScale).toDouble() }.toFloat() +
            keyGap * max(0, rows.size - 1)
        val panelHeight = padding * 2f + m.CANDIDATE_HEIGHT + m.CANDIDATE_GAP + rowHeight
        val panelX = (surfaceWidth - panelWidth) / 2f
        val panelY = max(0f, surfaceHeight - m.BOTTOM_MARGIN - panelHeight)
        val panel = Rect(panelX, panelY, panelWidth, panelHeight)

        val strip = Rect(
            x = panelX + padding,
            y = panelY + padding,
            width = innerWidth,
            height = m.CANDIDATE_HEIGHT,
        )

        val hideButton = Rect(
            x = strip.right - m.STRIP_BUTTON_GAP - m.STRIP_HIDE_WIDTH,
            y = strip.y + (strip.height - m.STRIP_BUTTON_HEIGHT) / 2f,
            width = m.STRIP_HIDE_WIDTH,
            height = m.STRIP_BUTTON_HEIGHT,
        )
        val layoutButton = Rect(
            x = hideButton.x - m.STRIP_BUTTON_GAP - m.STRIP_LAYOUT_WIDTH,
            y = hideButton.y,
            width = m.STRIP_LAYOUT_WIDTH,
            height = m.STRIP_BUTTON_HEIGHT,
        )
        val hasMore = candidates.size > m.COLLAPSED_CANDIDATES
        val expandButton = if (hasMore) {
            Rect(
                x = layoutButton.x - m.STRIP_BUTTON_GAP - m.STRIP_EXPAND_WIDTH,
                y = hideButton.y,
                width = m.STRIP_EXPAND_WIDTH,
                height = m.STRIP_BUTTON_HEIGHT,
            )
        } else {
            null
        }

        val regionLeft = strip.x + m.STRIP_BUTTON_GAP
        val regionRight = (expandButton ?: layoutButton).x - m.STRIP_BUTTON_GAP
        val regionWidth = max(0f, regionRight - regionLeft)
        val collapsedCount = min(candidates.size, m.COLLAPSED_CANDIDATES)
        val collapsedCandidates = if (collapsedCount <= 0 || regionWidth <= 0f) {
            emptyList()
        } else {
            val slotWidth = max(24f, (regionWidth - m.CANDIDATE_SLOT_GAP * (collapsedCount - 1)) / collapsedCount)
            val slotY = strip.y + (strip.height - m.CANDIDATE_SLOT_HEIGHT) / 2f
            (0 until collapsedCount).map { index ->
                val x = regionLeft + index * (slotWidth + m.CANDIDATE_SLOT_GAP)
                CandidateRect(index, Rect(x, slotY, slotWidth, m.CANDIDATE_SLOT_HEIGHT))
            }
        }

        val pageCount = if (hasMore) (candidates.size + m.EXPANDED_PAGE_SIZE - 1) / m.EXPANDED_PAGE_SIZE else 1
        val page = state.candidatePage.coerceIn(0, max(0, pageCount - 1))
        var expandedPanel: Rect? = null
        var expandedCandidates: List<CandidateRect> = emptyList()
        var pagerPrev: Rect? = null
        var pagerNext: Rect? = null
        if (hasMore && state.candidateExpanded) {
            val baseIndex = page * m.EXPANDED_PAGE_SIZE
            val itemCount = min(m.EXPANDED_PAGE_SIZE, candidates.size - baseIndex).coerceAtLeast(0)
            val gridRows = if (itemCount == 0) 0 else (itemCount + m.EXPANDED_COLUMNS - 1) / m.EXPANDED_COLUMNS
            val gridHeight = if (gridRows == 0) 0f else gridRows * m.EXPANDED_CELL_HEIGHT + (gridRows - 1) * m.EXPANDED_GAP
            val expandedHeight = m.EXPANDED_PADDING * 2f + m.EXPANDED_HEADER_HEIGHT +
                (if (gridRows > 0) m.EXPANDED_GAP else 0f) + gridHeight
            val expandedY = max(8f, panel.y - m.EXPANDED_PANEL_GAP - expandedHeight)
            val expandedRect = Rect(panelX, expandedY, panelWidth, expandedHeight)
            expandedPanel = expandedRect
            val contentX = expandedRect.x + m.EXPANDED_PADDING
            val contentWidth = expandedRect.width - m.EXPANDED_PADDING * 2f
            val gridY = expandedRect.y + m.EXPANDED_PADDING + m.EXPANDED_HEADER_HEIGHT +
                (if (gridRows > 0) m.EXPANDED_GAP else 0f)
            if (itemCount > 0) {
                val cellWidth = (contentWidth - m.EXPANDED_GAP * (m.EXPANDED_COLUMNS - 1)) / m.EXPANDED_COLUMNS
                expandedCandidates = (0 until itemCount).map { offset ->
                    val row = offset / m.EXPANDED_COLUMNS
                    val col = offset % m.EXPANDED_COLUMNS
                    val x = contentX + col * (cellWidth + m.EXPANDED_GAP)
                    val y = gridY + row * (m.EXPANDED_CELL_HEIGHT + m.EXPANDED_GAP)
                    CandidateRect(baseIndex + offset, Rect(x, y, cellWidth, m.EXPANDED_CELL_HEIGHT))
                }
            }
            if (pageCount > 1) {
                val pagerY = expandedRect.y + m.EXPANDED_PADDING +
                    (m.EXPANDED_HEADER_HEIGHT - m.EXPANDED_PAGER_HEIGHT) / 2f
                val next = Rect(
                    x = expandedRect.right - m.EXPANDED_PADDING - m.EXPANDED_PAGER_WIDTH,
                    y = pagerY,
                    width = m.EXPANDED_PAGER_WIDTH,
                    height = m.EXPANDED_PAGER_HEIGHT,
                )
                val prev = Rect(
                    x = next.x - m.EXPANDED_GAP - m.EXPANDED_PAGER_WIDTH,
                    y = pagerY,
                    width = m.EXPANDED_PAGER_WIDTH,
                    height = m.EXPANDED_PAGER_HEIGHT,
                )
                pagerNext = next
                pagerPrev = prev
            }
        }

        val keys = mutableListOf<KeyRect>()
        var rowY = strip.bottom + m.CANDIDATE_GAP
        for (row in rows) {
            val rowH = keyHeight * row.heightScale
            val totalWeight = row.leadingInset +
                row.keys.sumOf { it.weight.toDouble() }.toFloat() +
                row.trailingInset
            val rowWidth = totalWeight * (keyWidth + keyGap) - keyGap
            var x = panel.x + padding + (innerWidth - rowWidth) / 2f + row.leadingInset * (keyWidth + keyGap)
            for (key in row.keys) {
                val width = key.weight * (keyWidth + keyGap) - keyGap
                if (width > 0f) {
                    keys += KeyRect(key, Rect(x, rowY, width, rowH))
                }
                x += width + keyGap
            }
            rowY += rowH + keyGap
        }

        return Layout(
            panel = panel,
            strip = strip,
            keys = keys,
            collapsedCandidates = collapsedCandidates,
            expandButton = expandButton,
            layoutButton = layoutButton,
            hideButton = hideButton,
            expandedPanel = expandedPanel,
            expandedCandidates = expandedCandidates,
            pagerPrev = pagerPrev,
            pagerNext = pagerNext,
            expandedPage = page,
            expandedPageCount = pageCount,
            candidateCount = candidates.size,
            hasMoreCandidates = hasMore,
        )
    }
}
