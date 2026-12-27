package moe.lolosia.keelxr.plugin

import moe.lolosia.keelxr.api.DesktopPageDeclaration
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.IconRegistry
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.theme.MicaStyle
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 桌面主面板外壳合成器：背景 + 左侧导航栏（图标位/标题/选中高亮）+ 内容区裁剪；
 * 选中页面最近提交的 DisplayList 平移到内容区合成（只翻译坐标，不缩放）。
 */
object DesktopShellCompositor {

    const val SIDEBAR_WIDTH_DP = 220f
    const val NAV_START_Y_DP = 76f
    const val NAV_ITEM_HEIGHT_DP = 46f
    const val NAV_ITEM_GAP_DP = 6f
    const val NAV_MARGIN_X_DP = 12f

    private const val NAV_TEXT_SIZE = 14f
    private const val PLACEHOLDER_TEXT_SIZE = 15f

    fun contentWidth(widthDp: Float): Float = (widthDp - SIDEBAR_WIDTH_DP).coerceAtLeast(0f)

    /** 命中左侧导航项序号；未命中（空白/间隙/超出）返回 -1。 */
    fun hitNavIndex(x: Float, y: Float, widthDp: Float, heightDp: Float, count: Int): Int {
        if (count <= 0 || widthDp <= 0f || heightDp <= 0f) return -1
        if (x < NAV_MARGIN_X_DP || x > SIDEBAR_WIDTH_DP - NAV_MARGIN_X_DP) return -1
        if (y < NAV_START_Y_DP || y > heightDp) return -1
        val stride = NAV_ITEM_HEIGHT_DP + NAV_ITEM_GAP_DP
        val index = ((y - NAV_START_Y_DP) / stride).toInt()
        if (index !in 0 until count) return -1
        val top = NAV_START_Y_DP + index * stride
        return if (y <= top + NAV_ITEM_HEIGHT_DP) index else -1
    }

    fun compose(
        theme: VrcTheme,
        widthDp: Float,
        heightDp: Float,
        declarations: List<DesktopPageDeclaration>,
        selectedKey: String?,
        contents: Map<String, DisplayList?>,
    ): DisplayList {
        val width = widthDp.coerceAtLeast(1f)
        val height = heightDp.coerceAtLeast(1f)
        val colors = theme.colors
        val sidebarWidth = minOf(SIDEBAR_WIDTH_DP, width)
        val contentX = sidebarWidth
        val contentW = (width - sidebarWidth).coerceAtLeast(0f)
        val selectedContent = selectedKey?.let { contents[it] }
        val out = ArrayList<DrawCommand>(64 + (selectedContent?.commands?.size ?: 0))

        // 1) 左侧导航栏（浅色云母表面 + 细描边）
        out += DrawCommand.RoundRect(
            x = 0f,
            y = 0f,
            width = sidebarWidth,
            height = height,
            radius = 0f,
            fill = colors.surface.withAlpha(0.90f),
            fillGradientEnd = colors.surfaceAlt.withAlpha(0.84f),
            border = colors.outline,
            borderWidth = 1f,
        )
        out += DrawCommand.Text(
            x = 20f,
            y = 20f,
            text = "Keel",
            fontSize = 22f,
            color = colors.inkStrong,
            weight = MicaStyle.weightSemiBold,
        )
        out += DrawCommand.Text(
            x = 20f,
            y = 50f,
            text = "桌面主面板",
            fontSize = 12f,
            color = colors.textSecondary,
            weight = MicaStyle.weightRegular,
        )

        // 2) 导航项：图标位（内置矢量图标或首字符）+ 标题 + 选中高亮
        val itemX = NAV_MARGIN_X_DP
        val itemW = (sidebarWidth - NAV_MARGIN_X_DP * 2f).coerceAtLeast(0f)
        if (itemW > 0f) {
            for ((index, page) in declarations.withIndex()) {
                val top = NAV_START_Y_DP + index * (NAV_ITEM_HEIGHT_DP + NAV_ITEM_GAP_DP)
                if (top >= height) break
                val selected = page.key == selectedKey
                out += DrawCommand.RoundRect(
                    x = itemX,
                    y = top,
                    width = itemW,
                    height = NAV_ITEM_HEIGHT_DP,
                    radius = MicaStyle.radiusControl,
                    fill = if (selected) colors.accentSoft else UiColor.Transparent,
                    border = if (selected) colors.accent.withAlpha(0.55f) else UiColor.Transparent,
                    borderWidth = if (selected) 1f else 0f,
                )
                val iconCx = itemX + 24f
                val iconCy = top + NAV_ITEM_HEIGHT_DP / 2f
                val titleText = page.title.ifBlank { page.key }
                val iconName = page.iconId.trim()
                val glyph = if (iconName.isNotEmpty() && IconRegistry.has(iconName)) {
                    iconName
                } else {
                    titleText.ifBlank { iconName }.trim().take(1).ifEmpty { "?" }
                }
                IconRegistry.drawGlyphOrIcon(
                    out = out,
                    glyphOrName = glyph,
                    cx = iconCx,
                    cy = iconCy,
                    size = 18f,
                    color = if (selected) colors.accent else colors.textSecondary,
                    fallbackFontSize = 14f,
                    weight = MicaStyle.weightSemiBold,
                )
                val availableTextW = (itemW - 52f).coerceAtLeast(0f)
                val fitted = fitSingleLine(titleText, NAV_TEXT_SIZE, MicaStyle.weightMedium, availableTextW)
                val textHeight = UiTextMetrics.measure(fitted, NAV_TEXT_SIZE, MicaStyle.weightMedium, 0f).height
                out += DrawCommand.Text(
                    x = itemX + 42f,
                    y = iconCy - textHeight / 2f,
                    text = fitted,
                    fontSize = NAV_TEXT_SIZE,
                    color = if (selected) colors.inkStrong else colors.textPrimary,
                    weight = if (selected) MicaStyle.weightSemiBold else MicaStyle.weightMedium,
                    maxWidth = availableTextW,
                    maxHeight = NAV_ITEM_HEIGHT_DP,
                )
            }
        }

        // 3) 内容区：裁剪到导航栏右侧，平移到内容区原点合成选中页面
        if (contentW > 0f) {
            out += DrawCommand.PushClip(x = contentX, y = 0f, width = contentW, height = height, radius = 0f)
            val selected = declarations.firstOrNull { it.key == selectedKey }
            if (selected != null && selectedContent != null) {
                if ((selectedContent.backgroundColor.argb and 0xFF000000u) != 0u) {
                    out += DrawCommand.RoundRect(
                        x = contentX,
                        y = 0f,
                        width = contentW,
                        height = height,
                        radius = 0f,
                        fill = selectedContent.backgroundColor,
                    )
                }
                appendTranslated(out, selectedContent.commands, contentX, 0f)
            } else {
                val placeholder = when {
                    declarations.isEmpty() -> "暂无已注册页面"
                    selected == null -> "请选择左侧页面"
                    else -> "页面「${selected.title.ifBlank { selected.key }}」暂无内容"
                }
                val measured = UiTextMetrics.measure(placeholder, PLACEHOLDER_TEXT_SIZE, MicaStyle.weightRegular, 0f)
                out += DrawCommand.Text(
                    x = contentX + (contentW - measured.width) / 2f,
                    y = (height - measured.height) / 2f,
                    text = placeholder,
                    fontSize = PLACEHOLDER_TEXT_SIZE,
                    color = colors.textSecondary,
                    weight = MicaStyle.weightRegular,
                )
            }
            out += DrawCommand.PopClip
        }

        return DisplayList(
            width = width,
            height = height,
            backgroundColor = colors.canvas,
            commands = out,
            images = selectedContent?.images.orEmpty(),
        )
    }

    private fun appendTranslated(out: MutableList<DrawCommand>, commands: List<DrawCommand>, dx: Float, dy: Float) {
        for (command in commands) {
            when (command) {
                is DrawCommand.RoundRect -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Text -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Line -> out += command.copy(
                    x1 = command.x1 + dx,
                    y1 = command.y1 + dy,
                    x2 = command.x2 + dx,
                    y2 = command.y2 + dy,
                )
                is DrawCommand.Circle -> out += command.copy(cx = command.cx + dx, cy = command.cy + dy)
                is DrawCommand.PushClip -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Image -> out += command.copy(x = command.x + dx, y = command.y + dy)
                DrawCommand.PopClip -> out += DrawCommand.PopClip
            }
        }
    }

    private fun fitSingleLine(text: String, fontSize: Float, weight: Int, maxWidth: Float): String {
        val single = text.replace('\n', ' ')
        if (maxWidth <= 0f) return single
        if (UiTextMetrics.measure(single, fontSize, weight, 0f).width <= maxWidth) return single
        val ellipsis = "…"
        var end = single.length
        while (end > 0) {
            val candidate = single.substring(0, end) + ellipsis
            if (UiTextMetrics.measure(candidate, fontSize, weight, 0f).width <= maxWidth) return candidate
            end -= 1
        }
        return ellipsis
    }
}
