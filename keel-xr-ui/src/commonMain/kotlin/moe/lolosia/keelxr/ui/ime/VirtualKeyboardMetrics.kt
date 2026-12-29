package moe.lolosia.keelxr.ui.ime

/**
 * 虚拟键盘与候选条的统一度量；比例来自两张微软 OSK 截图的 OpenCV 测量：
 * 传统布局主键宽高比 107:106，键间隙 16px（约 0.15 键宽），数字行高 73px（主键的 0.70）；
 * 平板布局根据透视校正后的照片取触屏比例：键更宽更矮、间隙约 0.08 键宽、圆角更大。
 */
object VirtualKeyboardMetrics {
    const val TRADITIONAL_MAX_WIDTH = 1080f
    const val TABLET_MAX_WIDTH = 1100f
    const val ANDROID_MAX_WIDTH = 840f
    const val TRADITIONAL_PANEL_PADDING = 20f
    const val TABLET_PANEL_PADDING = 24f
    const val ANDROID_PANEL_PADDING = 8f
    const val PANEL_RADIUS = 22f
    const val TABLET_PANEL_RADIUS = 26f
    const val ANDROID_PANEL_RADIUS = 18f
    const val BOTTOM_MARGIN = 18f

    const val CANDIDATE_HEIGHT = 52f
    const val CANDIDATE_GAP = 10f
    const val CANDIDATE_SLOT_GAP = 6f
    const val CANDIDATE_SLOT_HEIGHT = 38f
    const val CANDIDATE_FONT_SIZE = 16f
    const val CANDIDATE_FONT_WEIGHT = 500
    // 折叠候选条不再固定数量，按候选词实际宽度动态装入，布局宽度本身会限制显示数量。
    const val CANDIDATE_SLOT_PADDING = 32f
    const val CANDIDATE_SLOT_MIN_WIDTH = 60f
    const val CANDIDATE_SLOT_MAX_WIDTH = 240f

    const val STRIP_BUTTON_HEIGHT = 34f
    const val STRIP_BUTTON_GAP = 8f
    const val STRIP_TOP_BUTTON_SIZE = 34f
    const val CATEGORY_TAB_GAP = 4f
    const val CATEGORY_TAB_HEIGHT = 34f
    const val CATEGORY_TAB_FONT_SIZE = 13f
    const val PREEDIT_BUBBLE_MARGIN = 18f
    const val PREEDIT_BUBBLE_HEIGHT = 36f
    const val PREEDIT_BUBBLE_FONT_SIZE = 16f

    // 传统布局：行权重和 15.5（OpenCV 验证所有行总宽一致），标准键为方形。
    const val TRADITIONAL_ROW_WEIGHT = 15.5f
    const val TRADITIONAL_KEY_GAP_RATIO = 0.15f
    const val TRADITIONAL_KEY_HEIGHT_RATIO = 1.0f
    const val TRADITIONAL_KEY_RADIUS = 7f
    const val TRADITIONAL_KEY_FONT_SIZE = 19f
    const val TRADITIONAL_FUNCTION_FONT_SIZE = 13.5f
    const val TRADITIONAL_HINT_FONT_SIZE = 10.5f

    // 平板布局：行权重和 11.6，键更宽、圆角更大；行内数字/功能键按权重缩放。
    const val TABLET_ROW_WEIGHT = 11.6f
    const val TABLET_KEY_GAP_RATIO = 0.08f
    const val TABLET_KEY_HEIGHT_RATIO = 0.88f
    const val TABLET_KEY_RADIUS = 13f
    const val TABLET_KEY_FONT_SIZE = 23f
    const val TABLET_FUNCTION_FONT_SIZE = 15f
    const val TABLET_HINT_FONT_SIZE = 12f

    // Android 普通 UI 键盘：10 列 QWERTY、圆角键帽、较紧凑的面板与更明显的键高。
    const val ANDROID_ROW_WEIGHT = 10f
    const val ANDROID_KEY_GAP_RATIO = 0.09f
    const val ANDROID_KEY_HEIGHT_RATIO = 1.05f
    const val ANDROID_KEY_RADIUS = 10f
    const val ANDROID_KEY_FONT_SIZE = 22f
    const val ANDROID_FUNCTION_FONT_SIZE = 14f
    const val ANDROID_HINT_FONT_SIZE = 11f

    const val EXPANDED_COLUMNS = 8
    const val EXPANDED_ROWS = 6
    const val EXPANDED_PAGE_SIZE = EXPANDED_COLUMNS * EXPANDED_ROWS
    const val EXPANDED_CELL_HEIGHT = 38f
    const val EXPANDED_GAP = 8f
    const val EXPANDED_HEADER_HEIGHT = 30f
    const val EXPANDED_PADDING = 12f
    const val EXPANDED_PANEL_RADIUS = 18f
    const val EXPANDED_FONT_SIZE = 15f
    const val EXPANDED_PAGER_WIDTH = 72f
    const val EXPANDED_PAGER_HEIGHT = 26f

    fun maxWidth(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_MAX_WIDTH
        VirtualKeyboardVariant.TABLET -> TABLET_MAX_WIDTH
        VirtualKeyboardVariant.ANDROID -> ANDROID_MAX_WIDTH
    }

    fun panelPadding(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_PANEL_PADDING
        VirtualKeyboardVariant.TABLET -> TABLET_PANEL_PADDING
        VirtualKeyboardVariant.ANDROID -> ANDROID_PANEL_PADDING
    }

    fun panelRadius(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> PANEL_RADIUS
        VirtualKeyboardVariant.TABLET -> TABLET_PANEL_RADIUS
        VirtualKeyboardVariant.ANDROID -> ANDROID_PANEL_RADIUS
    }

    fun rowWeight(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_ROW_WEIGHT
        VirtualKeyboardVariant.TABLET -> TABLET_ROW_WEIGHT
        VirtualKeyboardVariant.ANDROID -> ANDROID_ROW_WEIGHT
    }

    fun keyGapRatio(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_KEY_GAP_RATIO
        VirtualKeyboardVariant.TABLET -> TABLET_KEY_GAP_RATIO
        VirtualKeyboardVariant.ANDROID -> ANDROID_KEY_GAP_RATIO
    }

    fun keyHeightRatio(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_KEY_HEIGHT_RATIO
        VirtualKeyboardVariant.TABLET -> TABLET_KEY_HEIGHT_RATIO
        VirtualKeyboardVariant.ANDROID -> ANDROID_KEY_HEIGHT_RATIO
    }

    fun keyRadius(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_KEY_RADIUS
        VirtualKeyboardVariant.TABLET -> TABLET_KEY_RADIUS
        VirtualKeyboardVariant.ANDROID -> ANDROID_KEY_RADIUS
    }

    fun keyFontSize(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_KEY_FONT_SIZE
        VirtualKeyboardVariant.TABLET -> TABLET_KEY_FONT_SIZE
        VirtualKeyboardVariant.ANDROID -> ANDROID_KEY_FONT_SIZE
    }

    fun functionFontSize(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_FUNCTION_FONT_SIZE
        VirtualKeyboardVariant.TABLET -> TABLET_FUNCTION_FONT_SIZE
        VirtualKeyboardVariant.ANDROID -> ANDROID_FUNCTION_FONT_SIZE
    }

    fun hintFontSize(variant: VirtualKeyboardVariant): Float = when (variant) {
        VirtualKeyboardVariant.TRADITIONAL -> TRADITIONAL_HINT_FONT_SIZE
        VirtualKeyboardVariant.TABLET -> TABLET_HINT_FONT_SIZE
        VirtualKeyboardVariant.ANDROID -> ANDROID_HINT_FONT_SIZE
    }
}
