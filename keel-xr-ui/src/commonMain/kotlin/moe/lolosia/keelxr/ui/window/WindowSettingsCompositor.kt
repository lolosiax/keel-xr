package moe.lolosia.keelxr.ui.window

import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.theme.VrcColorScheme

/**
 * 设置对话框绘制（设计文档 §6.7）：居中云母卡片 + 标题/关闭按钮 + 分组标题 +
 * 开关/步进器/循环切换/动作按钮。仅使用 DisplayList 指令，跟随系统主题取色。
 */
object WindowSettingsCompositor {

    fun append(
        out: MutableList<DrawCommand>,
        manager: WindowManager,
        entry: WindowEntry,
        colors: VrcColorScheme,
    ) {
        val dark = colors.isDark
        val white = UiColor.opaque(0xFFFFFF)
        val layout = WindowSettingsLayout.compute(entry, manager)
        val dialog = layout.dialog
        val hoverBg = colors.accent.withAlpha(if (dark) 0.20f else 0.10f)
        val subtleBg = colors.textPrimary.withAlpha(if (dark) 0.07f else 0.045f)

        // 对话框卡片（不透明云母，模态覆盖内容区）
        out += DrawCommand.RoundRect(
            x = dialog.x,
            y = dialog.y,
            width = dialog.width,
            height = dialog.height,
            radius = 18f,
            fill = (if (dark) colors.surface else colors.surface).withAlpha(0.985f),
            fillGradientEnd = colors.surfaceAlt.withAlpha(0.965f),
            border = colors.accent.withAlpha(if (dark) 0.34f else 0.24f),
            borderWidth = 1.2f,
            shadowColor = UiColor.opaque(0x000000).withAlpha(if (dark) 0.52f else 0.34f),
            shadowBlur = 30f,
            shadowOffsetY = 12f,
        )

        // 标题与分隔线
        val titleText = "窗口设置"
        val titleFont = 14f
        val titleMeasured = UiTextMetrics.measure(titleText, titleFont, 600, 0f)
        out += DrawCommand.Text(
            x = layout.title.centerX - titleMeasured.width / 2f,
            y = layout.title.centerY - titleMeasured.height / 2f,
            text = titleText,
            fontSize = titleFont,
            color = colors.textPrimary,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        out += DrawCommand.Line(
            dialog.x + WindowSettingsLayout.PADDING,
            layout.title.bottom,
            dialog.right - WindowSettingsLayout.PADDING,
            layout.title.bottom,
            colors.textSecondary.withAlpha(if (dark) 0.18f else 0.12f),
            1f,
        )

        // 右上角关闭按钮（×）
        val closeHover = entry.hoveredSettings == WindowSettingsId.CLOSE
        val closeRect = layout.closeRect
        if (closeHover) {
            out += DrawCommand.Circle(closeRect.centerX, closeRect.centerY, 12f, fill = hoverBg)
        }
        val crossColor = if (closeHover) colors.accent else colors.textSecondary
        out += DrawCommand.Line(closeRect.centerX - 4.5f, closeRect.centerY - 4.5f, closeRect.centerX + 4.5f, closeRect.centerY + 4.5f, crossColor, 1.6f)
        out += DrawCommand.Line(closeRect.centerX + 4.5f, closeRect.centerY - 4.5f, closeRect.centerX - 4.5f, closeRect.centerY + 4.5f, crossColor, 1.6f)

        // 分组标题
        for (section in layout.sections) {
            out += DrawCommand.Text(
                x = dialog.x + WindowSettingsLayout.PADDING + 2f,
                y = section.y + 1f,
                text = section.label,
                fontSize = 10.5f,
                color = colors.accent.withAlpha(0.92f),
                weight = 600,
                maxWidth = 0f,
                maxHeight = 0f,
            )
        }

        // 字段行
        for (item in layout.items) {
            val alpha = if (item.enabled) 1f else WindowChromeMetrics.disabledAlpha + 0.08f
            val hovered = item.enabled && entry.hoveredSettings == item.id
            when (item.style) {
                WindowSettingsStyle.TOGGLE -> drawToggle(out, item, hovered, alpha, colors, dark, hoverBg, white)
                WindowSettingsStyle.STEPPER -> drawStepper(out, item, hovered, alpha, colors, dark, hoverBg, subtleBg, white)
                WindowSettingsStyle.CYCLE -> drawCycle(out, item, hovered, alpha, colors, hoverBg, subtleBg)
                WindowSettingsStyle.ACTION -> drawAction(out, item, hovered, alpha, colors, hoverBg, white)
            }
        }
    }

    private fun drawToggle(
        out: MutableList<DrawCommand>,
        item: WindowSettingsItem,
        hovered: Boolean,
        alpha: Float,
        colors: VrcColorScheme,
        dark: Boolean,
        hoverBg: UiColor,
        white: UiColor,
    ) {
        val rect = item.rect
        if (hovered) {
            out += DrawCommand.RoundRect(rect.x, rect.y, rect.width, rect.height, radius = 8f, fill = hoverBg)
        }
        val labelWidth = rect.width - 44f
        val label = fitSingleLine(item.label, 11f, 500, labelWidth)
        val measured = UiTextMetrics.measure(label, 11f, 500, 0f)
        out += DrawCommand.Text(
            x = rect.x + 6f,
            y = rect.centerY - measured.height / 2f,
            text = label,
            fontSize = 11f,
            color = colors.textPrimary.withAlpha(0.92f * alpha),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val pillW = 30f
        val pillH = 16f
        val pillX = rect.right - 6f - pillW
        val pillY = rect.centerY - pillH / 2f
        val track = if (item.active) colors.accent.withAlpha(0.95f * alpha) else colors.textPrimary.withAlpha(0.20f * alpha)
        out += DrawCommand.RoundRect(pillX, pillY, pillW, pillH, radius = pillH / 2f, fill = track)
        val knobX = if (item.active) pillX + pillW - pillH / 2f else pillX + pillH / 2f
        out += DrawCommand.Circle(
            cx = knobX,
            cy = rect.centerY,
            radius = 6f,
            fill = white.withAlpha(alpha),
            border = if (item.active) UiColor.Transparent else colors.textSecondary.withAlpha(0.22f * alpha),
            borderWidth = 1f,
        )
    }

    private fun drawStepper(
        out: MutableList<DrawCommand>,
        item: WindowSettingsItem,
        hovered: Boolean,
        alpha: Float,
        colors: VrcColorScheme,
        dark: Boolean,
        hoverBg: UiColor,
        subtleBg: UiColor,
        white: UiColor,
    ) {
        val rect = item.rect
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = 8f,
            fill = if (hovered) hoverBg else subtleBg,
            border = if (hovered) colors.accent.withAlpha(0.28f) else UiColor.Transparent,
            borderWidth = 1f,
        )
        val minus = item.minusRect ?: return
        val plus = item.plusRect ?: return
        val label = fitSingleLine(item.label, 10.5f, 500, (minus.x - 6f) - (rect.x + 7f))
        val labelMeasured = UiTextMetrics.measure(label, 10.5f, 500, 0f)
        out += DrawCommand.Text(
            x = rect.x + 7f,
            y = rect.centerY - labelMeasured.height / 2f,
            text = label,
            fontSize = 10.5f,
            color = colors.textPrimary.withAlpha(0.90f * alpha),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val valueMeasured = UiTextMetrics.measure(item.value, 10.5f, 600, 0f)
        out += DrawCommand.Text(
            x = minus.x - 4f - valueMeasured.width,
            y = rect.centerY - valueMeasured.height / 2f,
            text = item.value,
            fontSize = 10.5f,
            color = if (item.enabled) colors.textPrimary.withAlpha(0.95f) else colors.textSecondary.withAlpha(0.5f),
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val buttonFill = if (item.enabled) colors.accent.withAlpha(if (dark) 0.16f else 0.10f) else subtleBg
        val buttonColor = if (item.enabled) colors.accent else colors.textSecondary.withAlpha(0.42f)
        for ((button, isPlus) in listOf(minus to false, plus to true)) {
            out += DrawCommand.RoundRect(button.x, button.y, button.width, button.height, radius = 6f, fill = buttonFill)
            val cy = button.centerY
            val cx = button.centerX
            out += DrawCommand.Line(cx - 4f, cy, cx + 4f, cy, buttonColor, 1.7f)
            if (isPlus) {
                out += DrawCommand.Line(cx, cy - 4f, cx, cy + 4f, buttonColor, 1.7f)
            }
        }
    }

    private fun drawCycle(
        out: MutableList<DrawCommand>,
        item: WindowSettingsItem,
        hovered: Boolean,
        alpha: Float,
        colors: VrcColorScheme,
        hoverBg: UiColor,
        subtleBg: UiColor,
    ) {
        val rect = item.rect
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = 8f,
            fill = if (hovered) hoverBg else subtleBg,
            border = if (hovered) colors.accent.withAlpha(0.28f) else UiColor.Transparent,
            borderWidth = 1f,
        )
        val labelMeasured = UiTextMetrics.measure(item.label, 11f, 500, 0f)
        out += DrawCommand.Text(
            x = rect.x + 8f,
            y = rect.centerY - labelMeasured.height / 2f,
            text = item.label,
            fontSize = 11f,
            color = colors.textPrimary.withAlpha(0.92f * alpha),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val valueMeasured = UiTextMetrics.measure(item.value, 11f, 600, 0f)
        out += DrawCommand.Text(
            x = rect.right - 10f - valueMeasured.width,
            y = rect.centerY - valueMeasured.height / 2f,
            text = item.value,
            fontSize = 11f,
            color = colors.accent.withAlpha(alpha),
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun drawAction(
        out: MutableList<DrawCommand>,
        item: WindowSettingsItem,
        hovered: Boolean,
        alpha: Float,
        colors: VrcColorScheme,
        hoverBg: UiColor,
        white: UiColor,
    ) {
        val rect = item.rect
        val primary = item.id == WindowSettingsId.CLOSE
        val fill = when {
            primary -> colors.accent.withAlpha(if (hovered) 0.96f else 0.88f)
            hovered -> hoverBg
            else -> colors.accent.withAlpha(0.12f)
        }
        val border = if (primary) UiColor.Transparent else colors.accent.withAlpha(0.28f)
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = 9f,
            fill = fill,
            border = border,
            borderWidth = 1f,
        )
        val measured = UiTextMetrics.measure(item.label, 11.5f, 600, 0f)
        val color = when {
            primary -> colors.onAccent.withAlpha(alpha)
            item.enabled -> colors.accent.withAlpha(alpha)
            else -> colors.textSecondary.withAlpha(0.48f)
        }
        out += DrawCommand.Text(
            x = rect.centerX - measured.width / 2f,
            y = rect.centerY - measured.height / 2f,
            text = item.label,
            fontSize = 11.5f,
            color = color,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun fitSingleLine(text: String, fontSize: Float, weight: Int, maxWidth: Float): String {
        if (maxWidth <= 0f) return text
        if (UiTextMetrics.measure(text, fontSize, weight, 0f).width <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 0) {
            val candidate = text.substring(0, end) + ellipsis
            if (UiTextMetrics.measure(candidate, fontSize, weight, 0f).width <= maxWidth) return candidate
            end -= 1
        }
        return ellipsis
    }
}
