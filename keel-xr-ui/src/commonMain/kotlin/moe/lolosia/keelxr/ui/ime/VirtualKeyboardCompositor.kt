package moe.lolosia.keelxr.ui.ime

import kotlin.math.max
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 把虚拟键盘、顶部候选条与展开候选面板绘制成透明背景的 DisplayList。
 * 只依赖纯 Kotlin 几何与主题，JVM 演示/预览与后续 D2D Overlay 后端可共用。
 */
object VirtualKeyboardCompositor {

    fun compose(
        width: Float,
        height: Float,
        theme: VrcTheme,
        state: VirtualKeyboardState,
        candidates: List<String>,
        preedit: String = "",
        chineseMode: Boolean = false,
        focused: Boolean = true,
        visible: Boolean = true,
        hoveredId: String? = null,
        pressedId: String? = null,
    ): DisplayList {
        val safeWidth = max(1f, width)
        val safeHeight = max(1f, height)
        if (!visible) {
            return DisplayList(safeWidth, safeHeight, UiColor.Transparent, emptyList())
        }
        val layout = VirtualKeyboardGeometry.layout(safeWidth, safeHeight, state, candidates)
        val out = mutableListOf<DrawCommand>()
        drawPanel(out, layout, theme, state.variant)
        drawStrip(out, layout, theme, state, candidates, preedit, focused, hoveredId, pressedId)
        drawKeys(out, layout, theme, state, chineseMode, focused, hoveredId, pressedId)
        drawExpandedPanel(out, layout, theme, state, candidates, hoveredId, pressedId)
        return DisplayList(safeWidth, safeHeight, UiColor.Transparent, out)
    }

    private fun drawPanel(
        out: MutableList<DrawCommand>,
        layout: VirtualKeyboardGeometry.Layout,
        theme: VrcTheme,
        variant: VirtualKeyboardVariant,
    ) {
        val m = VirtualKeyboardMetrics
        val colors = theme.colors
        val panel = layout.panel
        out += DrawCommand.RoundRect(
            x = panel.x,
            y = panel.y,
            width = panel.width,
            height = panel.height,
            radius = m.panelRadius(variant),
            fill = colors.surface.withAlpha(0.97f),
            border = colors.outline.withAlpha(0.7f),
            borderWidth = 1.2f,
            shadowColor = colors.shadow,
            shadowBlur = 24f,
            shadowOffsetY = 8f,
        )
    }

    private fun drawStrip(
        out: MutableList<DrawCommand>,
        layout: VirtualKeyboardGeometry.Layout,
        theme: VrcTheme,
        state: VirtualKeyboardState,
        candidates: List<String>,
        preedit: String,
        focused: Boolean,
        hoveredId: String?,
        pressedId: String?,
    ) {
        val m = VirtualKeyboardMetrics
        val colors = theme.colors
        val style = theme.style
        val strip = layout.strip
        out += DrawCommand.RoundRect(
            x = strip.x,
            y = strip.y,
            width = strip.width,
            height = strip.height,
            radius = 14f,
            fill = colors.surfaceAlt.withAlpha(0.72f),
            border = colors.outline.withAlpha(0.35f),
            borderWidth = 1f,
        )

        if (candidates.isEmpty()) {
            val hint = when {
                preedit.isNotEmpty() -> "正在输入：$preedit"
                focused -> "使用实体键盘或点击下方按键输入"
                else -> "点击输入框唤起键盘"
            }
            val fs = 14f
            val label = UiTextMetrics.ellipsize(hint, fs, style.weightRegular, max(0f, strip.width - 280f))
            out += DrawCommand.Text(
                x = strip.x + 16f,
                y = strip.y + (strip.height - fs * 1.45f) / 2f,
                text = label,
                fontSize = fs,
                color = colors.textSecondary,
                weight = style.weightRegular,
                maxWidth = 0f,
                maxHeight = 0f,
            )
        } else {
            for (slot in layout.collapsedCandidates) {
                val text = candidates.getOrElse(slot.index) { "" }
                val id = "cand:${slot.index}"
                val selected = state.selectedIndex == slot.index
                val hovered = hoveredId == id
                val pressed = pressedId == id
                val fill = when {
                    pressed -> colors.accentSoft
                    selected -> colors.accentSoft.withAlpha(0.95f)
                    hovered -> colors.accentSoft.withAlpha(0.55f)
                    else -> UiColor.Transparent
                }
                val border = if (selected) colors.accent else UiColor.Transparent
                if (fill.alpha > 0.001f || border.alpha > 0.001f) {
                    out += DrawCommand.RoundRect(
                        x = slot.rect.x,
                        y = slot.rect.y,
                        width = slot.rect.width,
                        height = slot.rect.height,
                        radius = 10f,
                        fill = fill,
                        border = border,
                        borderWidth = if (selected) 1.4f else 0f,
                    )
                }
                val weight = if (selected) style.weightSemiBold else style.weightMedium
                val fs = m.CANDIDATE_FONT_SIZE
                val label = UiTextMetrics.ellipsize(text, fs, weight, max(0f, slot.rect.width - 16f))
                val labelWidth = UiTextMetrics.lineWidth(label, fs, weight)
                out += DrawCommand.Text(
                    x = slot.rect.x + (slot.rect.width - labelWidth) / 2f,
                    y = slot.rect.y + (slot.rect.height - fs * 1.45f) / 2f,
                    text = label,
                    fontSize = fs,
                    color = if (selected) colors.accent else colors.textPrimary,
                    weight = weight,
                    maxWidth = 0f,
                    maxHeight = 0f,
                )
            }
        }

        layout.expandButton?.let { rect ->
            val id = "control:${KeyboardControl.EXPAND_CANDIDATES.name}"
            val label = if (state.candidateExpanded) "收起" else "更多"
            drawStripButton(
                out = out,
                rect = rect,
                label = label,
                theme = theme,
                hovered = hoveredId == id,
                pressed = pressedId == id,
                chevronUp = state.candidateExpanded,
            )
        }
        val layoutId = "control:${KeyboardControl.TOGGLE_LAYOUT.name}"
        drawStripButton(
            out = out,
            rect = layout.layoutButton,
            label = "${state.variant.displayName}布局",
            theme = theme,
            hovered = hoveredId == layoutId,
            pressed = pressedId == layoutId,
            chevronUp = null,
        )
        val hideId = "control:${KeyboardControl.HIDE_KEYBOARD.name}"
        drawStripButton(
            out = out,
            rect = layout.hideButton,
            label = "收起键盘",
            theme = theme,
            hovered = hoveredId == hideId,
            pressed = pressedId == hideId,
            chevronUp = null,
        )
    }

    private fun drawStripButton(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        label: String,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        chevronUp: Boolean?,
    ) {
        val colors = theme.colors
        val style = theme.style
        val fill = when {
            pressed -> colors.accentSoft
            hovered -> colors.accentSoft.withAlpha(0.7f)
            else -> colors.surface.withAlpha(0.6f)
        }
        val border = if (hovered || pressed) colors.accent else colors.outline.withAlpha(0.5f)
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = 10f,
            fill = fill,
            border = border,
            borderWidth = 1f,
        )
        val fs = 13f
        val weight = style.weightMedium
        val labelWidth = UiTextMetrics.lineWidth(label, fs, weight)
        val chevronWidth = if (chevronUp != null) 12f else 0f
        val startX = rect.centerX - (labelWidth + chevronWidth) / 2f
        out += DrawCommand.Text(
            x = startX,
            y = rect.centerY - fs * 1.45f / 2f,
            text = label,
            fontSize = fs,
            color = colors.textPrimary,
            weight = weight,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        if (chevronUp != null) {
            val cx = startX + labelWidth + 9f
            val cy = rect.centerY
            val color = colors.textSecondary
            val dy = if (chevronUp) -2f else 2f
            out += DrawCommand.Line(cx - 4f, cy - dy, cx, cy + dy, color, 1.5f)
            out += DrawCommand.Line(cx, cy + dy, cx + 4f, cy - dy, color, 1.5f)
        }
    }

    private fun drawKeys(
        out: MutableList<DrawCommand>,
        layout: VirtualKeyboardGeometry.Layout,
        theme: VrcTheme,
        state: VirtualKeyboardState,
        chineseMode: Boolean,
        focused: Boolean,
        hoveredId: String?,
        pressedId: String?,
    ) {
        val m = VirtualKeyboardMetrics
        val colors = theme.colors
        val style = theme.style
        val variant = state.variant
        val keyRadius = m.keyRadius(variant)
        val keyFontSize = m.keyFontSize(variant)
        val functionFontSize = m.functionFontSize(variant)
        val hintFontSize = m.hintFontSize(variant)
        for (keyRect in layout.keys) {
            val key = keyRect.key
            val rect = keyRect.rect
            val hovered = hoveredId == key.id
            val pressed = pressedId == key.id
            val accentKey = key.action == VirtualKeyboardAction.SWITCH_LANGUAGE ||
                key.action == VirtualKeyboardAction.SWITCH_INPUT_METHOD

            val baseFill = when (key.action) {
                VirtualKeyboardAction.CHARACTER, VirtualKeyboardAction.SPACE -> colors.surface
                VirtualKeyboardAction.ENTER -> colors.accent
                VirtualKeyboardAction.SHIFT -> if (state.shifted) colors.accent else colors.surfaceAlt
                VirtualKeyboardAction.SWITCH_LANGUAGE, VirtualKeyboardAction.SWITCH_INPUT_METHOD ->
                    colors.accentSoft.withAlpha(0.55f)
                else -> colors.surfaceAlt
            }
            val fill = when {
                key.action == VirtualKeyboardAction.ENTER -> when {
                    pressed -> colors.accent.mix(colors.inkStrong, 0.12f)
                    hovered -> colors.accent.mix(colors.accentSecondary, 0.35f)
                    else -> colors.accent
                }
                pressed -> colors.accentSoft
                hovered -> colors.accentSoft.withAlpha(0.65f)
                else -> baseFill
            }
            val border = when {
                key.action == VirtualKeyboardAction.ENTER -> UiColor.Transparent
                hovered || pressed -> colors.accent
                accentKey -> colors.accent.withAlpha(0.35f)
                else -> colors.outline.withAlpha(0.55f)
            }
            val contentColor = when {
                key.action == VirtualKeyboardAction.ENTER -> colors.onAccent
                key.action == VirtualKeyboardAction.SHIFT && state.shifted -> colors.onAccent
                else -> colors.textPrimary
            }
            val hintColor = if (key.action == VirtualKeyboardAction.SHIFT && state.shifted) {
                colors.onAccent.withAlpha(0.82f)
            } else {
                colors.textSecondary
            }
            out += DrawCommand.RoundRect(
                x = rect.x,
                y = rect.y,
                width = rect.width,
                height = rect.height,
                radius = keyRadius,
                fill = fill,
                border = border,
                borderWidth = if (hovered || pressed) 1.4f else 1f,
            )
            if (key.hint.isNotEmpty()) {
                drawKeyHint(out, key, rect, hintFontSize, hintColor, style.weightMedium)
            }
            when {
                key.icon != VirtualKeyIcon.NONE -> drawKeyIcon(out, key.icon, rect, contentColor)
                key.action == VirtualKeyboardAction.SPACE -> Unit
                else -> {
                    val isFunction = key.action != VirtualKeyboardAction.CHARACTER
                    val fs = if (isFunction) functionFontSize else keyFontSize
                    val weight = if (isFunction || accentKey) style.weightMedium else style.weightMedium
                    val label = UiTextMetrics.ellipsize(key.label, fs, weight, max(0f, rect.width - 8f))
                    val labelWidth = UiTextMetrics.lineWidth(label, fs, weight)
                    val lineHeight = fs * 1.45f
                    val hasTopHint = key.hint.isNotEmpty() && !key.hintCorner
                    val y = if (hasTopHint) {
                        rect.y + rect.height * 0.63f - lineHeight / 2f
                    } else {
                        rect.centerY - lineHeight / 2f
                    }
                    out += DrawCommand.Text(
                        x = rect.centerX - labelWidth / 2f,
                        y = y,
                        text = label,
                        fontSize = fs,
                        color = contentColor,
                        weight = weight,
                        maxWidth = 0f,
                        maxHeight = 0f,
                    )
                }
            }
        }
    }

    private fun drawKeyHint(
        out: MutableList<DrawCommand>,
        key: VirtualKey,
        rect: VirtualKeyboardGeometry.Rect,
        fontSize: Float,
        color: UiColor,
        weight: Int,
    ) {
        val fs = if (key.hintCorner) fontSize * 0.9f else fontSize
        val label = UiTextMetrics.ellipsize(key.hint, fs, weight, max(0f, rect.width - 8f))
        val width = UiTextMetrics.lineWidth(label, fs, weight)
        val lineHeight = fs * 1.45f
        val x = if (key.hintCorner) rect.x + 6f else rect.centerX - width / 2f
        val y = if (key.hintCorner) rect.y + 4f else rect.y + rect.height * 0.30f - lineHeight / 2f
        out += DrawCommand.Text(
            x = x,
            y = y,
            text = label,
            fontSize = fs,
            color = color,
            weight = weight,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun drawKeyIcon(
        out: MutableList<DrawCommand>,
        icon: VirtualKeyIcon,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
    ) {
        when (icon) {
            VirtualKeyIcon.SHIFT -> drawShiftIcon(out, rect, color)
            VirtualKeyIcon.BACKSPACE -> drawBackspaceIcon(out, rect, color)
            VirtualKeyIcon.ENTER -> drawEnterIcon(out, rect, color)
            VirtualKeyIcon.MIC -> drawMicIcon(out, rect, color)
            VirtualKeyIcon.ARROW_LEFT -> drawArrowChevron(out, rect, color, -1f, 0f)
            VirtualKeyIcon.ARROW_RIGHT -> drawArrowChevron(out, rect, color, 1f, 0f)
            VirtualKeyIcon.ARROW_UP -> drawArrowChevron(out, rect, color, 0f, -1f)
            VirtualKeyIcon.ARROW_DOWN -> drawArrowChevron(out, rect, color, 0f, 1f)
            VirtualKeyIcon.NONE -> Unit
        }
    }

    private fun drawShiftIcon(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        out += DrawCommand.Line(cx, cy - 7f, cx - 7f, cy + 1f, color, 2f)
        out += DrawCommand.Line(cx, cy - 7f, cx + 7f, cy + 1f, color, 2f)
        out += DrawCommand.Line(cx, cy - 2f, cx, cy + 7f, color, 2f)
    }

    private fun drawBackspaceIcon(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        out += DrawCommand.Line(cx - 3f, cy - 5f, cx - 9f, cy, color, 1.8f)
        out += DrawCommand.Line(cx - 9f, cy, cx - 3f, cy + 5f, color, 1.8f)
        out += DrawCommand.Line(cx - 3f, cy - 5f, cx + 10f, cy - 5f, color, 1.8f)
        out += DrawCommand.Line(cx + 10f, cy - 5f, cx + 10f, cy + 5f, color, 1.8f)
        out += DrawCommand.Line(cx + 10f, cy + 5f, cx - 3f, cy + 5f, color, 1.8f)
        out += DrawCommand.Line(cx + 1f, cy - 2.5f, cx + 6f, cy + 2.5f, color, 1.6f)
        out += DrawCommand.Line(cx + 6f, cy - 2.5f, cx + 1f, cy + 2.5f, color, 1.6f)
    }

    private fun drawEnterIcon(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        out += DrawCommand.Line(cx + 7f, cy - 6f, cx + 7f, cy + 2f, color, 2f)
        out += DrawCommand.Line(cx + 7f, cy + 2f, cx - 7f, cy + 2f, color, 2f)
        out += DrawCommand.Line(cx - 3f, cy - 2f, cx - 7f, cy + 2f, color, 2f)
        out += DrawCommand.Line(cx - 7f, cy + 2f, cx - 3f, cy + 6f, color, 2f)
    }

    private fun drawMicIcon(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        out += DrawCommand.RoundRect(
            x = cx - 3f,
            y = cy - 9f,
            width = 6f,
            height = 12f,
            radius = 3f,
            border = color,
            borderWidth = 1.6f,
        )
        out += DrawCommand.Line(cx, cy + 3f, cx, cy + 7f, color, 1.6f)
        out += DrawCommand.Line(cx - 5f, cy + 7f, cx + 5f, cy + 7f, color, 1.6f)
    }

    private fun drawArrowChevron(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        color: UiColor,
        dx: Float,
        dy: Float,
    ) {
        val cx = rect.centerX
        val cy = rect.centerY
        val size = 5f
        if (dx != 0f) {
            out += DrawCommand.Line(cx - dx * size, cy - size, cx + dx * size, cy, color, 1.8f)
            out += DrawCommand.Line(cx + dx * size, cy, cx - dx * size, cy + size, color, 1.8f)
        } else {
            out += DrawCommand.Line(cx - size, cy - dy * size, cx, cy + dy * size, color, 1.8f)
            out += DrawCommand.Line(cx, cy + dy * size, cx + size, cy - dy * size, color, 1.8f)
        }
    }

    private fun drawExpandedPanel(
        out: MutableList<DrawCommand>,
        layout: VirtualKeyboardGeometry.Layout,
        theme: VrcTheme,
        state: VirtualKeyboardState,
        candidates: List<String>,
        hoveredId: String?,
        pressedId: String?,
    ) {
        val m = VirtualKeyboardMetrics
        val colors = theme.colors
        val style = theme.style
        val panel = layout.expandedPanel ?: return
        out += DrawCommand.RoundRect(
            x = panel.x,
            y = panel.y,
            width = panel.width,
            height = panel.height,
            radius = m.EXPANDED_PANEL_RADIUS,
            fill = colors.surface.withAlpha(0.98f),
            border = colors.outline.withAlpha(0.7f),
            borderWidth = 1.2f,
            shadowColor = colors.shadow,
            shadowBlur = 20f,
            shadowOffsetY = 6f,
        )
        val headerY = panel.y + m.EXPANDED_PADDING
        val titleSize = 14f
        out += DrawCommand.Text(
            x = panel.x + m.EXPANDED_PADDING + 2f,
            y = headerY + (m.EXPANDED_HEADER_HEIGHT - titleSize * 1.45f) / 2f,
            text = "候选词",
            fontSize = titleSize,
            color = colors.textPrimary,
            weight = style.weightSemiBold,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val prev = layout.pagerPrev
        val next = layout.pagerNext
        if (prev != null && next != null) {
            val pageText = "${layout.expandedPage + 1} / ${layout.expandedPageCount}"
            val pageSize = 12f
            val pageWidth = UiTextMetrics.lineWidth(pageText, pageSize, style.weightMedium)
            out += DrawCommand.Text(
                x = prev.x - 16f - pageWidth,
                y = headerY + (m.EXPANDED_HEADER_HEIGHT - pageSize * 1.45f) / 2f,
                text = pageText,
                fontSize = pageSize,
                color = colors.textSecondary,
                weight = style.weightMedium,
                maxWidth = 0f,
                maxHeight = 0f,
            )
            drawPagerButton(
                out = out,
                rect = prev,
                label = "上一页",
                theme = theme,
                hovered = hoveredId == "control:${KeyboardControl.CANDIDATE_PREV.name}",
                pressed = pressedId == "control:${KeyboardControl.CANDIDATE_PREV.name}",
                enabled = layout.expandedPage > 0,
            )
            drawPagerButton(
                out = out,
                rect = next,
                label = "下一页",
                theme = theme,
                hovered = hoveredId == "control:${KeyboardControl.CANDIDATE_NEXT.name}",
                pressed = pressedId == "control:${KeyboardControl.CANDIDATE_NEXT.name}",
                enabled = layout.expandedPage < layout.expandedPageCount - 1,
            )
        }
        for (slot in layout.expandedCandidates) {
            val text = candidates.getOrElse(slot.index) { "" }
            val id = "cand:${slot.index}"
            val selected = state.selectedIndex == slot.index
            val hovered = hoveredId == id
            val pressed = pressedId == id
            val fill = when {
                pressed -> colors.accentSoft
                selected -> colors.accentSoft
                hovered -> colors.accentSoft.withAlpha(0.55f)
                else -> colors.surfaceAlt.withAlpha(0.65f)
            }
            val border = when {
                selected -> colors.accent
                hovered || pressed -> colors.accent.withAlpha(0.7f)
                else -> colors.outline.withAlpha(0.35f)
            }
            out += DrawCommand.RoundRect(
                x = slot.rect.x,
                y = slot.rect.y,
                width = slot.rect.width,
                height = slot.rect.height,
                radius = 10f,
                fill = fill,
                border = border,
                borderWidth = if (selected) 1.4f else 1f,
            )
            val weight = if (selected) style.weightSemiBold else style.weightRegular
            val fs = m.EXPANDED_FONT_SIZE
            val label = UiTextMetrics.ellipsize(text, fs, weight, max(0f, slot.rect.width - 16f))
            val labelWidth = UiTextMetrics.lineWidth(label, fs, weight)
            out += DrawCommand.Text(
                x = slot.rect.x + (slot.rect.width - labelWidth) / 2f,
                y = slot.rect.y + (slot.rect.height - fs * 1.45f) / 2f,
                text = label,
                fontSize = fs,
                color = if (selected) colors.accent else colors.textPrimary,
                weight = weight,
                maxWidth = 0f,
                maxHeight = 0f,
            )
        }
    }

    private fun drawPagerButton(
        out: MutableList<DrawCommand>,
        rect: VirtualKeyboardGeometry.Rect,
        label: String,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        enabled: Boolean,
    ) {
        val colors = theme.colors
        val style = theme.style
        val fill = when {
            !enabled -> colors.surfaceAlt.withAlpha(0.35f)
            pressed -> colors.accentSoft
            hovered -> colors.accentSoft.withAlpha(0.7f)
            else -> colors.surfaceAlt.withAlpha(0.65f)
        }
        val border = when {
            !enabled -> colors.outline.withAlpha(0.25f)
            hovered || pressed -> colors.accent
            else -> colors.outline.withAlpha(0.45f)
        }
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = 8f,
            fill = fill,
            border = border,
            borderWidth = 1f,
        )
        val fs = 12f
        val weight = style.weightMedium
        val color = if (enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.45f)
        val labelWidth = UiTextMetrics.lineWidth(label, fs, weight)
        out += DrawCommand.Text(
            x = rect.centerX - labelWidth / 2f,
            y = rect.centerY - fs * 1.45f / 2f,
            text = label,
            fontSize = fs,
            color = color,
            weight = weight,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }
}
