package moe.lolosia.keelxr.ui.ime

import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics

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

    data class CategoryRect(val index: Int, val rect: Rect)

    data class Layout(
        val panel: Rect,
        val strip: Rect,
        val keys: List<KeyRect>,
        val collapsedCandidates: List<CandidateRect>,
        val topButton: Rect,
        val categoryTabs: List<CategoryRect>,
        val expandedPanel: Rect?,
        val expandedCandidates: List<CandidateRect>,
        val pagerPrev: Rect?,
        val pagerNext: Rect?,
        val expandedPage: Int,
        val expandedPageCount: Int,
        val candidateCount: Int,
        val hasMoreCandidates: Boolean,
        /** 当前已加载候选全部显示后，折叠候选条是否仍有空间容纳下一个候选（用于自动预取下一页）。 */
        val collapsedHasRoom: Boolean,
    ) {
        fun hit(px: Float, py: Float): VirtualKeyboardHit? {
            val expanded = expandedPanel
            if (expanded != null && expanded.contains(px, py)) {
                // 展开面板覆盖下方按键，空白区域也要吞掉命中，避免误触到底层键盘。
                expandedCandidates.firstOrNull { it.rect.contains(px, py) }?.let {
                    return VirtualKeyboardHit.Candidate(it.index)
                }
                pagerPrev?.takeIf { it.contains(px, py) }?.let {
                    return VirtualKeyboardHit.Control(KeyboardControl.CANDIDATE_PREV)
                }
                pagerNext?.takeIf { it.contains(px, py) }?.let {
                    return VirtualKeyboardHit.Control(KeyboardControl.CANDIDATE_NEXT)
                }
                return null
            }
            topButton.takeIf { it.contains(px, py) }?.let {
                return VirtualKeyboardHit.Control(KeyboardControl.TOP_BUTTON)
            }
            categoryTabs.firstOrNull { it.rect.contains(px, py) }?.let {
                return VirtualKeyboardHit.Category(it.index)
            }
            collapsedCandidates.firstOrNull { it.rect.contains(px, py) }?.let {
                return VirtualKeyboardHit.Candidate(it.index)
            }
            keys.firstOrNull { it.rect.contains(px, py) }?.let {
                return VirtualKeyboardHit.Key(it.key)
            }
            return null
        }
    }

    fun layout(
        surfaceWidth: Float,
        surfaceHeight: Float,
        state: VirtualKeyboardState,
        candidates: List<String>,
        maxPanelWidth: Float = -1f,
    ): Layout {
        val m = VirtualKeyboardMetrics
        val variant = state.variant
        val rows = VirtualKeyboardLayout.rows(state)
        val widthLimit = if (maxPanelWidth > 0f) maxPanelWidth else m.maxWidth(variant)
        val panelWidth = min(widthLimit, max(360f, surfaceWidth - 32f))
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

        val topButton = Rect(
            // 右上角单按钮与候选条右边缘保留统一内边距，避免贴边。
            x = strip.right - m.STRIP_BUTTON_GAP - m.STRIP_TOP_BUTTON_SIZE,
            y = strip.y + (strip.height - m.STRIP_TOP_BUTTON_SIZE) / 2f,
            width = m.STRIP_TOP_BUTTON_SIZE,
            height = m.STRIP_TOP_BUTTON_SIZE,
        )

        val regionLeft = strip.x + m.STRIP_BUTTON_GAP
        val regionRight = topButton.x - m.STRIP_BUTTON_GAP
        val regionWidth = max(0f, regionRight - regionLeft)

        val categoryTabs = if (state.page == VirtualKeyboardPage.SYMBOLS && regionWidth > 0f) {
            val count = SymbolCategory.entries.size
            val gap = m.CATEGORY_TAB_GAP
            val tabWidth = max(24f, (regionWidth - gap * (count - 1)) / count)
            val tabY = strip.y + (strip.height - m.CATEGORY_TAB_HEIGHT) / 2f
            (0 until count).map { index ->
                CategoryRect(
                    index,
                    Rect(regionLeft + index * (tabWidth + gap), tabY, tabWidth, m.CATEGORY_TAB_HEIGHT),
                )
            }
        } else {
            emptyList()
        }

        val collapsedCandidates = if (state.page == VirtualKeyboardPage.LETTERS && candidates.isNotEmpty() && regionWidth > 0f) {
            val slotY = strip.y + (strip.height - m.CANDIDATE_SLOT_HEIGHT) / 2f
            val packed = mutableListOf<CandidateRect>()
            var usedWidth = 0f
            for (index in candidates.indices) {
                val textWidth = UiTextMetrics.lineWidth(candidates[index], m.CANDIDATE_FONT_SIZE, m.CANDIDATE_FONT_WEIGHT)
                val slotWidth = (textWidth + m.CANDIDATE_SLOT_PADDING)
                    .coerceIn(m.CANDIDATE_SLOT_MIN_WIDTH, m.CANDIDATE_SLOT_MAX_WIDTH)
                val gap = if (packed.isEmpty()) 0f else m.CANDIDATE_SLOT_GAP
                if (usedWidth + gap + slotWidth > regionWidth + 0.5f) break
                val x = regionLeft + usedWidth + gap
                packed += CandidateRect(index, Rect(x, slotY, slotWidth, m.CANDIDATE_SLOT_HEIGHT))
                usedWidth += gap + slotWidth
            }
            packed
        } else {
            emptyList()
        }
        val collapsedHasRoom = if (
            state.page == VirtualKeyboardPage.LETTERS &&
            candidates.isNotEmpty() &&
            collapsedCandidates.size == candidates.size &&
            regionWidth > 0f
        ) {
            val nextGap = if (collapsedCandidates.isEmpty()) 0f else m.CANDIDATE_SLOT_GAP
            var used = 0f
            for (slot in collapsedCandidates) used = slot.rect.right - regionLeft
            used + nextGap + m.CANDIDATE_SLOT_MIN_WIDTH <= regionWidth + 0.5f
        } else {
            false
        }

        val canExpand = state.page == VirtualKeyboardPage.LETTERS && state.candidateExpanded && candidates.isNotEmpty()
        val pageCount = if (candidates.isNotEmpty()) {
            (candidates.size + m.EXPANDED_PAGE_SIZE - 1) / m.EXPANDED_PAGE_SIZE
        } else {
            1
        }
        val page = state.candidatePage.coerceIn(0, max(0, pageCount - 1))
        var expandedPanel: Rect? = null
        var expandedCandidates: List<CandidateRect> = emptyList()
        var pagerPrev: Rect? = null
        var pagerNext: Rect? = null
        if (canExpand) {
            // 向下展开并铺满候选条以下的整块键盘区域，不再向键盘外/上方悬浮。
            val expandedTop = strip.bottom + m.CANDIDATE_GAP
            val expandedBottom = max(expandedTop + 120f, surfaceHeight - m.BOTTOM_MARGIN)
            val expandedRect = Rect(panelX, expandedTop, panelWidth, expandedBottom - expandedTop)
            expandedPanel = expandedRect
            val baseIndex = page * m.EXPANDED_PAGE_SIZE
            val itemCount = min(m.EXPANDED_PAGE_SIZE, candidates.size - baseIndex).coerceAtLeast(0)
            val contentX = expandedRect.x + m.EXPANDED_PADDING
            val contentWidth = expandedRect.width - m.EXPANDED_PADDING * 2f
            val gridY = expandedRect.y + m.EXPANDED_PADDING + m.EXPANDED_HEADER_HEIGHT + m.EXPANDED_GAP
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
            topButton = topButton,
            categoryTabs = categoryTabs,
            expandedPanel = expandedPanel,
            expandedCandidates = expandedCandidates,
            pagerPrev = pagerPrev,
            pagerNext = pagerNext,
            expandedPage = page,
            expandedPageCount = pageCount,
            candidateCount = candidates.size,
            hasMoreCandidates = candidates.size > collapsedCandidates.size,
            collapsedHasRoom = collapsedHasRoom,
        )
    }
}
