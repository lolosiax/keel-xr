package moe.lolosia.keelxr.ui.runtime

import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.theme.VrcTheme

/** 把布局盒子翻译成 DisplayList；所有颜色来自主题，交互状态统一由 runtime 提供。 */
object UiPainter {

    fun paint(root: LayoutBox, theme: VrcTheme, runtime: UiRuntime): DisplayList {
        val out = mutableListOf<DrawCommand>()
        paintBox(root, theme, runtime, out)
        return DisplayList(runtime.viewportWidth, runtime.viewportHeight, runtime.effectiveBackground(), out)
    }

    private fun paintBox(box: LayoutBox, theme: VrcTheme, runtime: UiRuntime, out: MutableList<DrawCommand>) {
        val node = box.node
        val colors = theme.colors
        val style = theme.style
        val hovered = node.key.isNotEmpty() && runtime.hoveredId == node.key
        val pressed = node.key.isNotEmpty() && runtime.pressedId == node.key
        val focused = node.key.isNotEmpty() && runtime.focusedId == node.key
        val modifier = node.modifier

        // 通用背景/描边
        val commonBackground = modifier.background
        if (commonBackground != null) {
            out += DrawCommand.RoundRect(
                x = box.x,
                y = box.y,
                width = box.width,
                height = box.height,
                radius = modifier.backgroundRadius,
                fill = commonBackground,
                border = modifier.border ?: UiColor.Transparent,
                borderWidth = modifier.borderWidth,
            )
        } else if (modifier.border != null) {
            out += DrawCommand.RoundRect(
                x = box.x,
                y = box.y,
                width = box.width,
                height = box.height,
                radius = modifier.backgroundRadius,
                fill = UiColor.Transparent,
                border = modifier.border,
                borderWidth = modifier.borderWidth,
            )
        }

        when (node) {
            is UiNode.Text -> {
                val padH = modifier.paddingStart + modifier.paddingEnd
                val padV = modifier.paddingTop + modifier.paddingBottom
                out += DrawCommand.Text(
                    x = box.x + modifier.paddingStart,
                    y = box.y + modifier.paddingTop,
                    text = node.text,
                    fontSize = node.fontSize ?: style.fontSizeBody,
                    color = node.color ?: colors.textPrimary,
                    weight = node.weight,
                    maxWidth = box.textMaxWidth,
                    maxHeight = max(0f, box.height - padV) + 4f,
                )
            }
            is UiNode.Card -> {
                out += DrawCommand.RoundRect(
                    x = box.x,
                    y = box.y,
                    width = box.width,
                    height = box.height,
                    radius = style.radiusCard,
                    fill = colors.glassRegular,
                    border = if (colors.isDark) colors.outline else UiColor.opaque(0xFFFFFF).withAlpha(0.9f),
                    borderWidth = 1.5f,
                    shadowColor = colors.shadow,
                    shadowBlur = 16f,
                    shadowOffsetY = 6f,
                )
            }
            is UiNode.Button -> paintButton(box, node, theme, hovered, pressed, focused, out)
            is UiNode.IconButton -> paintIconButton(box, node, theme, hovered, pressed, focused, out)
            is UiNode.TextField -> paintTextField(box, node, theme, hovered, focused, out)
            is UiNode.Checkbox -> paintCheckbox(box, node, theme, hovered, out)
            is UiNode.Switch -> paintSwitch(box, node, theme, hovered, out)
            is UiNode.Slider -> paintSlider(box, node, theme, hovered, out)
            is UiNode.Chip -> paintChip(box, node, theme, hovered, pressed, focused, out)
            is UiNode.Badge -> paintBadge(box, node, theme, out)
            is UiNode.ListItem -> paintListItem(box, node, theme, hovered, out)
            is UiNode.Progress -> paintProgress(box, node, theme, out)
            is UiNode.Divider -> {
                out += DrawCommand.RoundRect(
                    x = box.x,
                    y = box.y,
                    width = box.width,
                    height = 1f,
                    radius = 0f,
                    fill = colors.outline.withAlpha(0.55f),
                )
            }
            else -> Unit
        }

        val scroll = node is UiNode.Scroll
        if (scroll) {
            out += DrawCommand.PushClip(box.x, box.y, box.width, box.height)
        }
        for (child in box.children) paintBox(child, theme, runtime, out)
        if (scroll) out += DrawCommand.PopClip
    }

    private fun paintButton(box: LayoutBox, node: UiNode.Button, theme: VrcTheme, hovered: Boolean, pressed: Boolean, focused: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val radius = style.radiusControl
        val enabled = node.enabled
        var fill: UiColor
        var gradientEnd: UiColor
        var textColor: UiColor
        var border = UiColor.Transparent
        var borderWidth = 0f
        var shadowColor = UiColor.Transparent
        var shadowBlur = 0f
        var shadowOffsetY = 0f
        when (node.kind) {
            ButtonKind.Primary -> {
                val base = colors.accent
                val end = colors.accentSecondary
                fill = if (enabled) base else colors.textSecondary.withAlpha(0.35f)
                gradientEnd = if (enabled) end else fill
                textColor = if (enabled) colors.onAccent else colors.textSecondary
                if (enabled) {
                    shadowColor = base.withAlpha(0.35f)
                    shadowBlur = 12f
                    shadowOffsetY = 4f
                }
            }
            ButtonKind.Secondary -> {
                fill = if (enabled) colors.surface.withAlpha(0.86f) else colors.surfaceAlt.withAlpha(0.5f)
                gradientEnd = fill
                textColor = if (enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.55f)
                border = colors.outline
                borderWidth = 1f
            }
            ButtonKind.Ghost -> {
                fill = UiColor.Transparent
                gradientEnd = UiColor.Transparent
                textColor = if (enabled) colors.accent else colors.textSecondary.withAlpha(0.5f)
            }
        }
        if (enabled && hovered) {
            fill = fill.mix(colors.accentSoft.withAlpha(0.5f), 0.35f)
            if (node.kind != ButtonKind.Primary) gradientEnd = fill
            if (node.kind == ButtonKind.Ghost) {
                fill = colors.accentSoft
                gradientEnd = fill
            }
        }
        if (enabled && pressed) {
            fill = fill.mix(colors.inkStrong, 0.10f)
            if (node.kind == ButtonKind.Primary) gradientEnd = gradientEnd.mix(colors.inkStrong, 0.10f)
        }
        if (focused) {
            border = if (node.kind == ButtonKind.Primary) colors.onAccent.withAlpha(0.85f) else colors.accent
            borderWidth = 2f
        }
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = radius,
            fill = fill,
            fillGradientEnd = gradientEnd,
            border = border,
            borderWidth = borderWidth,
            shadowColor = if (enabled && !pressed) shadowColor else UiColor.Transparent,
            shadowBlur = shadowBlur,
            shadowOffsetY = shadowOffsetY,
        )
        val fontSize = style.fontSizeLabel
        val measured = UiTextMetrics.measure(node.label, fontSize, style.weightSemiBold, 0f)
        out += DrawCommand.Text(
            x = box.x + (box.width - measured.width) / 2f,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = textColor,
            weight = style.weightSemiBold,
        )
    }

    private fun paintIconButton(box: LayoutBox, node: UiNode.IconButton, theme: VrcTheme, hovered: Boolean, pressed: Boolean, focused: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val fill = when {
            !node.enabled -> colors.surfaceAlt.withAlpha(0.5f)
            pressed -> colors.accentSoft
            hovered -> colors.accentSoft.withAlpha(0.8f)
            else -> colors.surface.withAlpha(0.8f)
        }
        val border = if (focused) colors.accent else colors.outline
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusControl,
            fill = fill,
            border = border,
            borderWidth = if (focused) 2f else 1f,
        )
        val fontSize = 18f
        val measured = UiTextMetrics.measure(node.glyph, fontSize, style.weightMedium, 0f)
        out += DrawCommand.Text(
            x = box.x + (box.width - measured.width) / 2f,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.glyph,
            fontSize = fontSize,
            color = if (node.enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.5f),
            weight = style.weightMedium,
        )
    }

    private fun paintTextField(box: LayoutBox, node: UiNode.TextField, theme: VrcTheme, hovered: Boolean, focused: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val enabled = node.enabled
        val borderColor = when {
            !enabled -> colors.outline.withAlpha(0.4f)
            focused -> colors.accent
            hovered -> colors.accent.withAlpha(0.5f)
            else -> colors.outline
        }
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusControl,
            fill = colors.surface.withAlpha(if (enabled) 0.92f else 0.55f),
            border = borderColor,
            borderWidth = if (focused) 2f else 1f,
        )
        val fontSize = style.fontSizeInput
        val pad = style.space16
        val isPlaceholder = node.value.isEmpty()
        val shown = if (isPlaceholder) node.placeholder else node.value
        val textColor = when {
            !enabled -> colors.textSecondary.withAlpha(0.5f)
            isPlaceholder -> colors.textSecondary.withAlpha(0.65f)
            else -> colors.textPrimary
        }
        val measured = UiTextMetrics.measure(shown, fontSize, style.weightRegular, 0f)
        val textY = box.y + (box.height - measured.height) / 2f
        if (shown.isNotEmpty()) {
            out += DrawCommand.Text(
                x = box.x + pad,
                y = textY,
                text = shown,
                fontSize = fontSize,
                color = textColor,
                maxWidth = max(0f, box.width - pad * 2f),
            )
        }
        if (focused && enabled) {
            val caretX = box.x + pad + UiTextMetrics.measure(node.value, fontSize, style.weightRegular, 0f).width + 1f
            out += DrawCommand.Line(caretX, box.y + 11f, caretX, box.y + box.height - 11f, colors.accent, 1.6f)
        }
    }

    private fun paintCheckbox(box: LayoutBox, node: UiNode.Checkbox, theme: VrcTheme, hovered: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val size = style.checkboxSize
        val cx = box.x
        val cy = box.y + (box.height - size) / 2f
        val checked = node.checked
        val enabled = node.enabled
        val fill = when {
            !enabled -> colors.surfaceAlt.withAlpha(0.5f)
            checked -> colors.accent
            hovered -> colors.accentSoft
            else -> colors.surface.withAlpha(0.9f)
        }
        out += DrawCommand.RoundRect(
            x = cx,
            y = cy,
            width = size,
            height = size,
            radius = 6f,
            fill = fill,
            border = if (checked) colors.accent else colors.outline,
            borderWidth = 1.5f,
        )
        if (checked && enabled) {
            val check = colors.onAccent
            val midY = cy + size / 2f
            out += DrawCommand.Line(cx + 5f, midY, cx + 8.5f, midY + 3.5f, check, 2f)
            out += DrawCommand.Line(cx + 8.5f, midY + 3.5f, cx + 15f, midY - 4f, check, 2f)
        }
        val fontSize = style.fontSizeBody
        val measured = UiTextMetrics.measure(node.label, fontSize, style.weightRegular, 0f)
        out += DrawCommand.Text(
            x = cx + size + style.space8,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = if (enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.55f),
        )
    }

    private fun paintSwitch(box: LayoutBox, node: UiNode.Switch, theme: VrcTheme, hovered: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val trackW = style.switchWidth
        val trackH = style.switchHeight
        val tx = box.x
        val ty = box.y + (box.height - trackH) / 2f
        val checked = node.checked
        val enabled = node.enabled
        out += DrawCommand.RoundRect(
            x = tx,
            y = ty,
            width = trackW,
            height = trackH,
            radius = trackH / 2f,
            fill = when {
                !enabled -> colors.surfaceAlt.withAlpha(0.5f)
                checked -> colors.accent
                hovered -> colors.accentSoft
                else -> colors.surfaceAlt
            },
            border = if (checked) colors.accent else colors.outline,
            borderWidth = 1f,
        )
        val thumbR = trackH / 2f - 3f
        val thumbCx = if (checked) tx + trackW - trackH / 2f else tx + trackH / 2f
        out += DrawCommand.Circle(
            cx = thumbCx,
            cy = ty + trackH / 2f,
            radius = thumbR,
            fill = if (enabled) UiColor.opaque(0xFFFFFF) else colors.surface,
            border = if (checked) colors.onAccent.withAlpha(0.05f) else colors.outline,
            borderWidth = 1f,
        )
        val fontSize = style.fontSizeBody
        val measured = UiTextMetrics.measure(node.label, fontSize, style.weightRegular, 0f)
        out += DrawCommand.Text(
            x = tx + trackW + style.space8,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = if (enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.55f),
        )
    }

    private fun paintSlider(box: LayoutBox, node: UiNode.Slider, theme: VrcTheme, hovered: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val enabled = node.enabled
        val value = node.value.coerceIn(0f, 1f)
        val trackH = 4f
        val cy = box.y + box.height / 2f
        val trackY = cy - trackH / 2f
        out += DrawCommand.RoundRect(
            x = box.x,
            y = trackY,
            width = box.width,
            height = trackH,
            radius = trackH / 2f,
            fill = if (enabled) colors.surfaceAlt else colors.surfaceAlt.withAlpha(0.5f),
            border = colors.outline,
            borderWidth = 0.5f,
        )
        val fillW = box.width * value
        if (fillW > 0.5f) {
            out += DrawCommand.RoundRect(
                x = box.x,
                y = trackY,
                width = fillW,
                height = trackH,
                radius = trackH / 2f,
                fill = if (enabled) colors.accent else colors.textSecondary.withAlpha(0.4f),
                fillGradientEnd = if (enabled) colors.accentSecondary else colors.textSecondary.withAlpha(0.4f),
            )
        }
        val thumbR = if (hovered && enabled) 10f else 9f
        out += DrawCommand.Circle(
            cx = box.x + fillW,
            cy = cy,
            radius = thumbR,
            fill = UiColor.opaque(0xFFFFFF),
            border = if (enabled) colors.accent else colors.outline,
            borderWidth = 2f,
        )
    }

    private fun paintChip(box: LayoutBox, node: UiNode.Chip, theme: VrcTheme, hovered: Boolean, pressed: Boolean, focused: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val enabled = node.enabled
        val selected = node.selected
        var fill = if (selected) colors.accentSoft else colors.surface.withAlpha(0.8f)
        if (enabled && hovered) fill = fill.mix(colors.accentSoft, 0.5f)
        if (enabled && pressed) fill = fill.mix(colors.inkStrong, 0.08f)
        if (!enabled) fill = colors.surfaceAlt.withAlpha(0.5f)
        var textColor = if (selected) colors.accent else colors.textSecondary
        if (!enabled) textColor = colors.textSecondary.withAlpha(0.5f)
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusPill,
            fill = fill,
            border = when {
                focused -> colors.accent
                selected -> colors.accent
                else -> colors.outline
            },
            borderWidth = if (focused) 2f else if (selected) 1.5f else 1f,
        )
        val fontSize = style.fontSizeBody
        val measured = UiTextMetrics.measure(node.label, fontSize, style.weightMedium, 0f)
        out += DrawCommand.Text(
            x = box.x + (box.width - measured.width) / 2f,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = textColor,
            weight = style.weightMedium,
        )
    }

    private fun paintBadge(box: LayoutBox, node: UiNode.Badge, theme: VrcTheme, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        val (fill, textColor) = when (node.tone) {
            UiTone.Neutral -> colors.surfaceAlt to colors.textSecondary
            UiTone.Accent -> colors.accentSoft to colors.accent
            UiTone.Success -> colors.success.withAlpha(0.15f) to colors.success
            UiTone.Warning -> colors.warning.withAlpha(0.18f) to colors.warning
            UiTone.Danger -> colors.danger.withAlpha(0.15f) to colors.danger
        }
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusPill,
            fill = fill,
            border = colors.outline.withAlpha(0.35f),
            borderWidth = 0.5f,
        )
        val fontSize = style.fontSizeCaption
        val measured = UiTextMetrics.measure(node.label, fontSize, style.weightMedium, 0f)
        out += DrawCommand.Text(
            x = box.x + (box.width - measured.width) / 2f,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = textColor,
            weight = style.weightMedium,
        )
    }

    private fun paintListItem(box: LayoutBox, node: UiNode.ListItem, theme: VrcTheme, hovered: Boolean, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val style = theme.style
        var fill = colors.glassRegular
        if (node.selected) fill = fill.mix(colors.accentSoft, 0.55f)
        if (hovered) fill = fill.mix(colors.accentSoft, 0.4f)
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusControl + 2f,
            fill = fill,
            border = if (node.selected) colors.accent else colors.outline.withAlpha(0.55f),
            borderWidth = if (node.selected) 1.5f else 1f,
        )
        val pad = style.space16
        val titleY = if (node.subtitle.isEmpty()) box.y + (box.height - style.fontSizeLabel * 1.45f) / 2f else box.y + 11f
        out += DrawCommand.Text(
            x = box.x + pad,
            y = titleY,
            text = node.title,
            fontSize = style.fontSizeLabel,
            color = colors.textPrimary,
            weight = style.weightMedium,
            maxWidth = max(0f, box.width - pad * 2f - 60f),
        )
        if (node.subtitle.isNotEmpty()) {
            out += DrawCommand.Text(
                x = box.x + pad,
                y = titleY + style.fontSizeLabel * 1.45f + 1f,
                text = node.subtitle,
                fontSize = style.fontSizeCaption,
                color = colors.textSecondary,
                maxWidth = max(0f, box.width - pad * 2f - 60f),
            )
        }
        if (node.trailing.isNotEmpty()) {
            val measured = UiTextMetrics.measure(node.trailing, style.fontSizeCaption, style.weightMedium, 0f)
            out += DrawCommand.Text(
                x = box.x + box.width - pad - measured.width,
                y = box.y + (box.height - measured.height) / 2f,
                text = node.trailing,
                fontSize = style.fontSizeCaption,
                color = if (node.selected) colors.accent else colors.textSecondary,
                weight = style.weightMedium,
            )
        }
    }

    private fun paintProgress(box: LayoutBox, node: UiNode.Progress, theme: VrcTheme, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val value = min(max(node.value, 0f), 1f)
        val radius = box.height / 2f
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = radius,
            fill = colors.surfaceAlt,
            border = colors.outline.withAlpha(0.4f),
            borderWidth = 0.5f,
        )
        val fillW = box.width * value
        if (fillW > 0.5f) {
            out += DrawCommand.RoundRect(
                x = box.x,
                y = box.y,
                width = fillW,
                height = box.height,
                radius = radius,
                fill = colors.accent,
                fillGradientEnd = colors.accentSecondary,
            )
        }
    }
}
