package moe.lolosia.keelxr.ui.ime

/** 虚拟键盘与候选条的统一度量；集中定义便于预览、VR 后端与命中几何保持一致。 */
object VirtualKeyboardMetrics {
    const val PANEL_WIDTH = 1000f
    const val PANEL_PADDING = 16f
    const val PANEL_RADIUS = 22f
    const val BOTTOM_MARGIN = 18f

    const val CANDIDATE_HEIGHT = 52f
    const val CANDIDATE_GAP = 10f
    const val CANDIDATE_SLOT_GAP = 6f
    const val CANDIDATE_SLOT_HEIGHT = 38f
    const val CANDIDATE_FONT_SIZE = 16f
    const val COLLAPSED_CANDIDATES = 6

    const val STRIP_BUTTON_HEIGHT = 34f
    const val STRIP_BUTTON_GAP = 8f
    const val STRIP_EXPAND_WIDTH = 76f
    const val STRIP_HIDE_WIDTH = 80f

    const val KEY_HEIGHT = 48f
    const val KEY_GAP = 8f
    const val ROW_GAP = 8f
    const val KEY_RADIUS = 10f
    const val KEY_FONT_SIZE = 20f
    const val FUNCTION_FONT_SIZE = 13f

    const val EXPANDED_COLUMNS = 8
    const val EXPANDED_ROWS = 4
    const val EXPANDED_PAGE_SIZE = EXPANDED_COLUMNS * EXPANDED_ROWS
    const val EXPANDED_CELL_HEIGHT = 38f
    const val EXPANDED_GAP = 8f
    const val EXPANDED_HEADER_HEIGHT = 30f
    const val EXPANDED_PADDING = 12f
    const val EXPANDED_PANEL_GAP = 10f
    const val EXPANDED_PANEL_RADIUS = 18f
    const val EXPANDED_FONT_SIZE = 15f
    const val EXPANDED_PAGER_WIDTH = 72f
    const val EXPANDED_PAGER_HEIGHT = 26f
}
