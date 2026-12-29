package moe.lolosia.keelxr.ui.runtime

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.ImageResource
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcTheme

/** 把布局盒子翻译成 DisplayList；所有颜色来自主题，交互状态统一由 runtime 提供。 */
object UiPainter {

    fun paint(root: LayoutBox, theme: VrcTheme, runtime: UiRuntime): DisplayList {
        val out = mutableListOf<DrawCommand>()
        val images = LinkedHashMap<String, ImageResource>()
        paintBox(root, theme, runtime, out, images)
        return DisplayList(runtime.viewportWidth, runtime.viewportHeight, runtime.effectiveBackground(), out, images)
    }

    private fun paintBox(
        box: LayoutBox,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
        images: MutableMap<String, ImageResource>,
    ) {
        val node = box.node
        val colors = theme.colors
        val style = theme.style
        val stateId = UiInteraction.interactiveId(node)
        val hovered = stateId != null && runtime.hoveredId == stateId
        val pressed = stateId != null && runtime.pressedId == stateId
        val focused = stateId != null && runtime.focusedId == stateId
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
            is UiNode.Text -> paintText(box, node, theme, hovered, pressed, focused, out)
            is UiNode.Icon -> paintIcon(box, node, theme, out)
            is UiNode.Image -> paintImage(box, node, theme, runtime, out, images)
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
            is UiNode.TextField -> paintTextField(box, node, theme, runtime, hovered, focused, out)
            is UiNode.Checkbox -> paintCheckbox(box, node, theme, hovered, out)
            is UiNode.Switch -> paintSwitch(box, node, theme, hovered, out)
            is UiNode.Slider -> paintSlider(box, node, theme, hovered, out)
            is UiNode.Chip -> paintChip(box, node, theme, hovered, pressed, focused, out)
            is UiNode.Badge -> paintBadge(box, node, theme, out)
            is UiNode.ListItem -> paintListItem(box, node, theme, hovered, out)
            is UiNode.Progress -> paintProgress(box, node, theme, runtime, out)
            is UiNode.Spinner -> paintSpinner(box, node, theme, runtime, out)
            is UiNode.Tabs -> paintTabs(box, node, theme, runtime, out)
            is UiNode.SegmentedControl -> paintSegmentedControl(box, node, theme, runtime, out)
            is UiNode.NavigationRail -> paintNavigationRail(box, node, theme, runtime, out)
            is UiNode.Rating -> paintRating(box, node, theme, runtime, out)
            is UiNode.Snackbar -> paintSnackbar(box, node, theme, runtime, out)
            is UiNode.AlertDialog -> paintAlertDialog(box, node, theme, runtime, out)
            is UiNode.Dropdown -> paintSelectorField(
                box = box,
                label = node.label,
                value = node.value,
                placeholder = node.placeholder,
                errorText = node.errorText,
                enabled = node.enabled,
                open = runtime.openDropdownId == node.id,
                hovered = hovered,
                theme = theme,
                out = out,
            )
            is UiNode.DatePicker -> paintSelectorField(
                box = box,
                label = node.label,
                value = node.value,
                placeholder = node.placeholder,
                errorText = "",
                enabled = node.enabled,
                open = runtime.openDatePickerId == node.id,
                hovered = hovered,
                theme = theme,
                out = out,
            )
            is UiNode.Table -> paintTable(box, node, theme, out)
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

        if (!isBuiltinWidget(node) && node !is UiNode.Text) {
            paintClickableOverlay(box, modifier, theme, hovered, pressed, focused, out)
        }

        val scroll = node is UiNode.Scroll
        if (scroll) {
            out += DrawCommand.PushClip(box.x, box.y, box.width, box.height)
        }
        for (child in box.children) paintBox(child, theme, runtime, out, images)
        if (scroll) {
            out += DrawCommand.PopClip
            paintScrollbar(box, theme, runtime, out)
        }

        val tooltip = UiInteraction.tooltip(node)
        if (tooltip != null && hovered) {
            paintTooltip(tooltip, box, theme, runtime, out)
        }
    }

    private fun isBuiltinWidget(node: UiNode): Boolean = when (node) {
        is UiNode.Button, is UiNode.IconButton, is UiNode.TextField, is UiNode.Checkbox,
        is UiNode.Switch, is UiNode.Slider, is UiNode.Chip, is UiNode.ListItem -> true
        else -> false
    }

    private fun toneColor(colors: VrcColorScheme, tone: UiTone): UiColor = when (tone) {
        UiTone.Neutral -> colors.textSecondary
        UiTone.Accent -> colors.accent
        UiTone.Success -> colors.success
        UiTone.Warning -> colors.warning
        UiTone.Danger -> colors.danger
        UiTone.Info -> colors.info
    }

    private fun paintClickableOverlay(
        box: LayoutBox,
        modifier: Modifier,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        focused: Boolean,
        out: MutableList<DrawCommand>,
    ) {
        if (modifier.clickableId == null || !modifier.clickableEnabled) return
        if (!(hovered || pressed || focused)) return
        val colors = theme.colors
        val radius = if (modifier.backgroundRadius > 0f) modifier.backgroundRadius else 8f
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = radius,
            fill = colors.accentSoft.withAlpha(if (pressed) 0.55f else 0.32f),
            border = if (focused) colors.accent else UiColor.Transparent,
            borderWidth = if (focused) 1.5f else 0f,
        )
    }

    private fun paintText(
        box: LayoutBox,
        node: UiNode.Text,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        focused: Boolean,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val fontSize = node.fontSize ?: style.fontSizeBody
        val padStart = modifier.paddingStart
        val padEnd = modifier.paddingEnd
        val padTop = modifier.paddingTop
        val padBottom = modifier.paddingBottom
        val contentW = max(0f, box.width - padStart - padEnd)
        val lines = if (box.textLines.isNotEmpty()) box.textLines else listOf(node.text)
        val lineHeight = if (box.lineHeight > 0f) box.lineHeight else fontSize * 1.45f
        val isLink = node.onClick != null
        val color = when {
            node.color != null -> node.color
            isLink && pressed -> colors.accent.mix(colors.inkStrong, 0.25f)
            isLink && hovered -> colors.accent.mix(colors.accentSecondary, 0.35f)
            isLink -> colors.accent
            else -> colors.textPrimary
        }
        val availableH = if (box.height > 0f) box.height - padTop - padBottom else Float.MAX_VALUE
        val maxDrawable = if (box.height > 0f && availableH < lines.size * lineHeight - 0.5f && lineHeight > 0f) {
            max(0, floor((availableH + 0.5f) / lineHeight).toInt())
        } else {
            lines.size
        }
        val underline = isLink && (hovered || pressed || focused)
        val clipW = max(0f, box.width - padStart - padEnd)
        val clipH = max(0f, box.height - padTop - padBottom)
        out += DrawCommand.PushClip(box.x + padStart, box.y + padTop, clipW, clipH)
        for ((index, line) in lines.withIndex()) {
            if (index >= maxDrawable) break
            if (line.isEmpty()) continue
            val lineW = UiTextMetrics.lineWidth(line, fontSize, node.weight, node.monospace)
            val offset = when (node.textAlign) {
                TextAlign.Left -> 0f
                TextAlign.Center -> (contentW - lineW) / 2f
                TextAlign.Right -> contentW - lineW
            }.coerceAtLeast(0f)
            val x = box.x + padStart + offset
            val y = box.y + padTop + index * lineHeight
            out += DrawCommand.Text(
                x = x,
                y = y,
                text = line,
                fontSize = fontSize,
                color = color,
                weight = node.weight,
                maxWidth = 0f,
                maxHeight = 0f,
                monospace = node.monospace,
            )
            if (underline) {
                out += DrawCommand.RoundRect(
                    x = x,
                    y = y + lineHeight - 2.5f,
                    width = max(4f, lineW),
                    height = 1.2f,
                    radius = 0.6f,
                    fill = color.withAlpha(if (focused) 0.9f else 0.72f),
                )
            }
        }
        out += DrawCommand.PopClip
    }

    private fun paintIcon(box: LayoutBox, node: UiNode.Icon, theme: VrcTheme, out: MutableList<DrawCommand>) {
        val colors = theme.colors
        val modifier = node.modifier
        val size = min(
            max(1f, box.width - modifier.paddingStart - modifier.paddingEnd),
            max(1f, box.height - modifier.paddingTop - modifier.paddingBottom),
        )
        val cx = box.x + modifier.paddingStart + max(0f, box.width - modifier.paddingStart - modifier.paddingEnd) / 2f
        val cy = box.y + modifier.paddingTop + max(0f, box.height - modifier.paddingTop - modifier.paddingBottom) / 2f
        val color = node.color ?: colors.textPrimary
        IconRegistry.drawGlyphOrIcon(
            out = out,
            glyphOrName = node.name,
            cx = cx,
            cy = cy,
            size = size,
            color = color,
            fallbackFontSize = size * 0.82f,
        )
    }

    private fun paintImage(
        box: LayoutBox,
        node: UiNode.Image,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
        images: MutableMap<String, ImageResource>,
    ) {
        if (box.width <= 0f || box.height <= 0f) return
        val colors = theme.colors
        val style = theme.style
        val radius = if (node.cornerRadius > 0f) node.cornerRadius else 0f
        // 目标像素按逻辑尺寸 2 倍采样（覆盖常见 DPI/LOD），并归一到分桶复用解码缓存
        val edge = runtime.imageCache.bucketEdge(max(1f, max(box.width, box.height) * 2f))
        val decoded = runtime.imageCache.resolve(node.source, edge)
        if (decoded == null) {
            val background = node.placeholderBackground ?: colors.surfaceAlt
            out += DrawCommand.RoundRect(
                x = box.x,
                y = box.y,
                width = box.width,
                height = box.height,
                radius = if (radius > 0f) radius else style.radiusControl,
                fill = background,
            )
            val iconSize = min(box.width, box.height) * 0.45f
            if (iconSize >= 8f) {
                IconRegistry.drawGlyphOrIcon(
                    out = out,
                    glyphOrName = node.placeholderIcon.ifEmpty { "image" },
                    cx = box.x + box.width / 2f,
                    cy = box.y + box.height / 2f,
                    size = iconSize,
                    color = colors.textSecondary.withAlpha(0.75f),
                    fallbackFontSize = iconSize * 0.8f,
                )
            }
            return
        }
        val id = runtime.imageCache.imageId(node.source) ?: return
        if (images[id] == null) {
            images[id] = ImageResource(id = id, width = decoded.width, height = decoded.height, pixels = decoded.pixels)
        }
        val opacity = node.opacity.coerceIn(0f, 1f)
        if (opacity <= 0.001f) return
        out += DrawCommand.Image(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            imageId = id,
            fit = node.contentScale,
            cornerRadius = radius,
            opacity = opacity,
        )
    }

    private fun paintButton(
        box: LayoutBox,
        node: UiNode.Button,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        focused: Boolean,
        out: MutableList<DrawCommand>,
    ) {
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
        val glyph = node.leadingGlyph
        val glyphW = if (glyph.isNotEmpty()) {
            if (IconRegistry.has(glyph)) 18f else UiTextMetrics.measure(glyph, 18f, style.weightMedium, 0f).width
        } else {
            0f
        }
        val glyphBlock = if (glyph.isNotEmpty()) glyphW + 6f else 0f
        val totalW = glyphBlock + measured.width
        val startX = box.x + (box.width - totalW) / 2f
        if (glyph.isNotEmpty()) {
            IconRegistry.drawGlyphOrIcon(
                out = out,
                glyphOrName = glyph,
                cx = startX + glyphW / 2f,
                cy = box.y + box.height / 2f,
                size = 18f,
                color = textColor,
                fallbackFontSize = 16f,
                weight = style.weightMedium,
            )
        }
        out += DrawCommand.Text(
            x = startX + glyphBlock,
            y = box.y + (box.height - measured.height) / 2f,
            text = node.label,
            fontSize = fontSize,
            color = textColor,
            weight = style.weightSemiBold,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun paintIconButton(
        box: LayoutBox,
        node: UiNode.IconButton,
        theme: VrcTheme,
        hovered: Boolean,
        pressed: Boolean,
        focused: Boolean,
        out: MutableList<DrawCommand>,
    ) {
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
        val color = if (node.enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.5f)
        IconRegistry.drawGlyphOrIcon(
            out = out,
            glyphOrName = node.glyph,
            cx = box.x + box.width / 2f,
            cy = box.y + box.height / 2f,
            size = 18f,
            color = color,
            fallbackFontSize = 18f,
            weight = style.weightMedium,
        )
    }

    private fun paintTextField(
        box: LayoutBox,
        node: UiNode.TextField,
        theme: VrcTheme,
        runtime: UiRuntime,
        hovered: Boolean,
        focused: Boolean,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val enabled = node.enabled
        val captionSize = style.fontSizeCaption
        val captionLine = captionSize * 1.45f
        val hasError = node.errorText.isNotEmpty()

        if (node.label.isNotEmpty()) {
            val labelColor = when {
                !enabled -> colors.textSecondary.withAlpha(0.5f)
                hasError -> colors.danger
                focused -> colors.accent
                else -> colors.textSecondary
            }
            out += DrawCommand.Text(
                x = box.x + modifier.paddingStart + 2f,
                y = box.y + modifier.paddingTop,
                text = node.label,
                fontSize = captionSize,
                color = labelColor,
                weight = style.weightMedium,
                maxWidth = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd - 4f),
                maxHeight = captionLine + 2f,
            )
        }

        val fieldX = box.x + modifier.paddingStart
        val fieldW = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd)
        val fieldY = box.y + box.fieldOffsetY
        val fieldH = if (box.fieldHeight > 0f) box.fieldHeight else style.fieldHeight
        val borderColor = when {
            !enabled -> colors.outline.withAlpha(0.4f)
            hasError -> colors.danger
            focused -> colors.accent
            hovered -> colors.accent.withAlpha(0.5f)
            else -> colors.outline
        }
        val borderWidth = when {
            focused -> 2f
            hasError -> 1.6f
            else -> 1f
        }
        out += DrawCommand.RoundRect(
            x = fieldX,
            y = fieldY,
            width = fieldW,
            height = fieldH,
            radius = style.radiusControl,
            fill = colors.surface.withAlpha(if (enabled) 0.92f else 0.55f),
            border = borderColor,
            borderWidth = borderWidth,
        )

        val padX = style.space16
        val padY = 8f
        val passwordToggle = node.password && node.showPasswordToggle
        val rightReserve = if (passwordToggle) 34f else 0f
        val innerW = max(0f, fieldW - padX * 2f - rightReserve)
        val fontSize = style.fontSizeInput
        val lineHeight = fontSize * 1.45f
        val masked = node.password && !(node.showPassword || runtime.isPasswordRevealed(node.id))
        val focusedEditing = focused && enabled && runtime.focusedId == node.id
        val preedit = if (focusedEditing) runtime.compositionText else ""
        val preeditCursor = runtime.compositionCursor.coerceIn(0, preedit.length)
        val caret = runtime.caretIndex.coerceIn(0, node.value.length)
        val isPlaceholder = node.value.isEmpty() && preedit.isEmpty()
        val shownValue = when {
            node.value.isEmpty() -> node.placeholder
            masked -> "•".repeat(node.value.length)
            else -> node.value
        }
        val textColor = when {
            !enabled -> colors.textSecondary.withAlpha(0.5f)
            isPlaceholder -> colors.textSecondary.withAlpha(0.65f)
            else -> colors.textPrimary
        }

        out += DrawCommand.PushClip(fieldX + 1f, fieldY + 1f, max(0f, fieldW - 2f), max(0f, fieldH - 2f))
        if (node.multiline) {
            val baseText = if (node.value.isEmpty()) "" else if (masked) "•".repeat(node.value.length) else node.value
            val composed = if (preedit.isNotEmpty()) baseText + preedit else baseText
            val composedCaret = (caret + preeditCursor).coerceIn(0, composed.length)
            val slices = if (isPlaceholder) {
                listOf(UiTextMetrics.Slice(0, 0))
            } else {
                UiTextMetrics.layoutSlices(composed, fontSize, style.weightRegular, innerW)
            }
            val maxLines = max(1, floor((fieldH - padY * 2f + 0.5f) / lineHeight).toInt())
            val maxTop = max(0, slices.size - maxLines)
            val caretLineIndex = if (isPlaceholder) 0 else UiTextMetrics.sliceIndexOfCaret(slices, composedCaret)
            var top = runtime.multilineTopLines[node.id] ?: maxTop
            if (focusedEditing) {
                if (caretLineIndex < top) top = caretLineIndex
                if (caretLineIndex >= top + maxLines) top = caretLineIndex - maxLines + 1
            } else {
                top = maxTop
            }
            top = top.coerceIn(0, maxTop)
            runtime.multilineTopLines[node.id] = top
            val visibleCount = min(maxLines, slices.size - top)
            for (vis in 0 until visibleCount) {
                val slice = slices[top + vis]
                if (slice.end <= slice.start) continue
                val line = composed.substring(slice.start, slice.end)
                out += DrawCommand.Text(
                    x = fieldX + padX,
                    y = fieldY + padY + vis * lineHeight,
                    text = line,
                    fontSize = fontSize,
                    color = textColor,
                    maxWidth = 0f,
                    maxHeight = 0f,
                )
            }
            if (focusedEditing) {
                val caretVis = caretLineIndex - top
                if (caretVis in 0 until maxLines) {
                    val slice = slices.getOrNull(caretLineIndex)
                    val prefix = if (isPlaceholder || slice == null) {
                        ""
                    } else {
                        composed.substring(slice.start, composedCaret.coerceIn(slice.start, slice.end))
                    }
                    val caretX = (fieldX + padX + UiTextMetrics.lineWidth(prefix, fontSize, style.weightRegular) + 1f)
                        .coerceAtMost(fieldX + fieldW - padX - rightReserve - 1f)
                    val caretY = fieldY + padY + caretVis * lineHeight
                    out += DrawCommand.Line(caretX, caretY + 3f, caretX, caretY + lineHeight - 3f, colors.accent, 1.6f)
                }
            }
        } else if (focusedEditing) {
            // 聚焦单行输入框：组合串按光标插入显示，并在过宽时横向滚动保持光标可见
            val beforeRaw = node.value.substring(0, caret)
            val afterRaw = node.value.substring(caret)
            val before = if (masked) "•".repeat(beforeRaw.length) else beforeRaw.replace('\n', ' ')
            val after = if (masked) "•".repeat(afterRaw.length) else afterRaw.replace('\n', ' ')
            val preeditShown = if (masked) "•".repeat(preedit.length) else preedit
            val preeditCursorShown = preeditCursor.coerceIn(0, preeditShown.length)
            val wBefore = UiTextMetrics.lineWidth(before, fontSize, style.weightRegular)
            val wPreedit = UiTextMetrics.lineWidth(preeditShown, fontSize, style.weightRegular)
            val cursorPreeditW = UiTextMetrics.lineWidth(preeditShown.substring(0, preeditCursorShown), fontSize, style.weightRegular)
            val caretLogical = wBefore + cursorPreeditW
            val scroll = if (caretLogical > innerW - 2f) caretLogical - innerW + 2f else 0f
            val originX = fieldX + padX - scroll
            val textTop = fieldY + (fieldH - lineHeight) / 2f
            val shownSingle = when {
                isPlaceholder -> node.placeholder
                masked -> "•".repeat(node.value.length)
                else -> node.value.replace('\n', ' ')
            }
            if (preeditShown.isEmpty()) {
                // 无组合串时整行一次绘制，避免按测量宽度拆分 before/after 与实际字形不一致导致文字间出现缝隙
                if (shownSingle.isNotEmpty()) {
                    out += DrawCommand.Text(
                        x = originX,
                        y = textTop,
                        text = shownSingle,
                        fontSize = fontSize,
                        color = textColor,
                        maxWidth = 0f,
                        maxHeight = 0f,
                    )
                }
            } else {
                if (before.isNotEmpty()) {
                    out += DrawCommand.Text(
                        x = originX,
                        y = textTop,
                        text = before,
                        fontSize = fontSize,
                        color = textColor,
                        maxWidth = 0f,
                        maxHeight = 0f,
                    )
                }
                if (preeditShown.isNotEmpty()) {
                    val preeditX = originX + wBefore
                    out += DrawCommand.RoundRect(
                        x = preeditX - 1f,
                        y = fieldY + 6f,
                        width = max(2f, wPreedit + 2f),
                        height = max(1f, fieldH - 12f),
                        radius = 6f,
                        fill = colors.accentSoft.withAlpha(0.65f),
                    )
                    out += DrawCommand.Text(
                        x = preeditX,
                        y = textTop,
                        text = preeditShown,
                        fontSize = fontSize,
                        color = colors.textPrimary,
                        maxWidth = 0f,
                        maxHeight = 0f,
                    )
                    out += DrawCommand.RoundRect(
                        x = preeditX,
                        y = textTop + lineHeight - 2.5f,
                        width = max(2f, wPreedit),
                        height = 1.6f,
                        radius = 0.8f,
                        fill = colors.accent,
                    )
                }
                if (after.isNotEmpty()) {
                    out += DrawCommand.Text(
                        x = originX + wBefore + wPreedit,
                        y = textTop,
                        text = after,
                        fontSize = fontSize,
                        color = textColor,
                        maxWidth = 0f,
                        maxHeight = 0f,
                    )
                }
            }
            val caretX = (fieldX + padX - scroll + caretLogical + 1f)
                .coerceIn(fieldX + padX, fieldX + fieldW - padX - rightReserve - 1f)
            out += DrawCommand.Line(caretX, fieldY + 11f, caretX, fieldY + fieldH - 11f, colors.accent, 1.6f)
        } else {
            if (shownValue.isNotEmpty()) {
                val single = shownValue.replace('\n', ' ')
                val text = UiTextMetrics.ellipsize(single, fontSize, style.weightRegular, innerW)
                out += DrawCommand.Text(
                    x = fieldX + padX,
                    y = fieldY + (fieldH - lineHeight) / 2f,
                    text = text,
                    fontSize = fontSize,
                    color = textColor,
                    maxWidth = 0f,
                    maxHeight = 0f,
                )
            }
        }
        out += DrawCommand.PopClip

        if (passwordToggle) {
            val revealSlot = box.slots.firstOrNull { it.id == UiInteraction.revealSlotId(node) }
            val iconCx = if (revealSlot != null) box.x + revealSlot.x + revealSlot.width / 2f else fieldX + fieldW - style.space8 - 16f
            val iconCy = fieldY + fieldH / 2f
            val slotHovered = revealSlot != null && runtime.hoveredId == revealSlot.id
            val slotPressed = revealSlot != null && runtime.pressedId == revealSlot.id
            val iconColor = when {
                !enabled -> colors.textSecondary.withAlpha(0.45f)
                slotPressed || slotHovered -> colors.accent
                else -> colors.textSecondary
            }
            if (revealSlot != null && (slotHovered || slotPressed)) {
                out += DrawCommand.RoundRect(
                    x = box.x + revealSlot.x,
                    y = box.y + revealSlot.y,
                    width = revealSlot.width,
                    height = revealSlot.height,
                    radius = 8f,
                    fill = colors.accentSoft.withAlpha(if (slotPressed) 0.7f else 0.45f),
                )
            }
            IconRegistry.draw(out, if (masked) "eye" else "eyeOff", iconCx, iconCy, 18f, iconColor)
        }

        if (hasError) {
            out += DrawCommand.Text(
                x = box.x + modifier.paddingStart + 2f,
                y = fieldY + fieldH + 4f,
                text = node.errorText,
                fontSize = captionSize,
                color = if (enabled) colors.danger else colors.danger.withAlpha(0.5f),
                weight = style.weightMedium,
                maxWidth = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd - 4f),
            )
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
            UiTone.Info -> colors.info.withAlpha(0.15f) to colors.info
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
        val enabled = node.enabled
        var fill = colors.glassRegular
        if (node.selected) fill = fill.mix(colors.accentSoft, 0.55f)
        if (hovered && enabled) fill = fill.mix(colors.accentSoft, 0.4f)
        if (!enabled) fill = colors.surfaceAlt.withAlpha(0.45f)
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
        var leftX = box.x + pad
        if (node.leadingGlyph.isNotEmpty()) {
            val glyphColor = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                node.selected -> colors.accent
                else -> colors.textSecondary
            }
            IconRegistry.drawGlyphOrIcon(
                out = out,
                glyphOrName = node.leadingGlyph,
                cx = box.x + pad + 12f,
                cy = box.y + box.height / 2f,
                size = 20f,
                color = glyphColor,
                fallbackFontSize = 18f,
                weight = style.weightMedium,
            )
            leftX += 32f
        }
        var rightX = box.x + box.width - pad
        if (node.trailing.isNotEmpty()) {
            val measured = UiTextMetrics.measure(node.trailing, style.fontSizeCaption, style.weightMedium, 0f)
            val color = when {
                !enabled -> colors.textSecondary.withAlpha(0.45f)
                node.selected -> colors.accent
                else -> colors.textSecondary
            }
            out += DrawCommand.Text(
                x = rightX - measured.width,
                y = box.y + (box.height - measured.height) / 2f,
                text = node.trailing,
                fontSize = style.fontSizeCaption,
                color = color,
                weight = style.weightMedium,
            )
            rightX -= measured.width + style.space8
        }
        if (node.trailingGlyph.isNotEmpty()) {
            val glyphColor = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                node.selected -> colors.accent
                else -> colors.textSecondary
            }
            IconRegistry.drawGlyphOrIcon(
                out = out,
                glyphOrName = node.trailingGlyph,
                cx = rightX - 10f,
                cy = box.y + box.height / 2f,
                size = 18f,
                color = glyphColor,
                fallbackFontSize = 16f,
                weight = style.weightMedium,
            )
            rightX -= 26f
        }
        val textMaxW = max(0f, rightX - leftX)
        val titleFont = style.fontSizeLabel
        val titleLineH = titleFont * 1.45f
        val titleText = UiTextMetrics.ellipsize(node.title, titleFont, style.weightMedium, textMaxW)
        val titleColor = if (enabled) colors.textPrimary else colors.textSecondary.withAlpha(0.55f)
        val titleY = if (node.subtitle.isEmpty()) box.y + (box.height - titleLineH) / 2f else box.y + 11f
        out += DrawCommand.Text(
            x = leftX,
            y = titleY,
            text = titleText,
            fontSize = titleFont,
            color = titleColor,
            weight = style.weightMedium,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        if (node.subtitle.isNotEmpty()) {
            val subFont = style.fontSizeCaption
            val subText = UiTextMetrics.ellipsize(node.subtitle, subFont, style.weightRegular, textMaxW)
            out += DrawCommand.Text(
                x = leftX,
                y = titleY + titleLineH + 1f,
                text = subText,
                fontSize = subFont,
                color = if (enabled) colors.textSecondary else colors.textSecondary.withAlpha(0.4f),
                maxWidth = 0f,
                maxHeight = 0f,
            )
        }
    }

    private fun paintProgress(
        box: LayoutBox,
        node: UiNode.Progress,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val labelBlock = if (node.label.isNotEmpty()) style.fontSizeCaption * 1.45f + 6f else 0f
        val barY = box.y + labelBlock
        val barH = style.progressHeight
        val barX = box.x
        val barW = box.width
        val radius = barH / 2f
        if (node.label.isNotEmpty()) {
            out += DrawCommand.Text(
                x = barX,
                y = box.y,
                text = node.label,
                fontSize = style.fontSizeCaption,
                color = colors.textSecondary,
                weight = style.weightMedium,
            )
            if (!node.indeterminate) {
                val percent = "${(min(max(node.value, 0f), 1f) * 100f).toInt()}%"
                val pw = UiTextMetrics.lineWidth(percent, style.fontSizeCaption, style.weightMedium)
                out += DrawCommand.Text(
                    x = barX + barW - pw,
                    y = box.y,
                    text = percent,
                    fontSize = style.fontSizeCaption,
                    color = colors.textSecondary,
                    weight = style.weightMedium,
                )
            }
        }
        out += DrawCommand.RoundRect(
            x = barX,
            y = barY,
            width = barW,
            height = barH,
            radius = radius,
            fill = colors.surfaceAlt,
            border = colors.outline.withAlpha(0.4f),
            borderWidth = 0.5f,
        )
        val tone = toneColor(colors, node.tone)
        if (node.indeterminate) {
            val phase = ((runtime.animationPhase % 1f) + 1f) % 1f
            val segW = max(24f, barW * 0.32f).coerceAtMost(barW)
            val travel = max(0f, barW - segW)
            val segX = barX + travel * phase
            out += DrawCommand.RoundRect(
                x = segX,
                y = barY,
                width = segW,
                height = barH,
                radius = radius,
                fill = tone,
                fillGradientEnd = if (node.tone == UiTone.Accent) colors.accentSecondary else tone,
            )
        } else {
            val value = min(max(node.value, 0f), 1f)
            val fillW = barW * value
            if (fillW > 0.5f) {
                out += DrawCommand.RoundRect(
                    x = barX,
                    y = barY,
                    width = fillW,
                    height = barH,
                    radius = radius,
                    fill = tone,
                    fillGradientEnd = if (node.tone == UiTone.Accent) colors.accentSecondary else tone,
                )
            }
        }
    }

    private fun paintSpinner(
        box: LayoutBox,
        node: UiNode.Spinner,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val size = node.size ?: style.spinnerSize
        val cx = box.x + modifier.paddingStart + size / 2f
        val innerH = max(0f, box.height - modifier.paddingTop - modifier.paddingBottom)
        val cy = box.y + modifier.paddingTop + innerH / 2f
        val radius = size / 2f
        val strokeW = max(2f, size * 0.11f)
        val tone = toneColor(colors, node.tone)
        out += DrawCommand.Circle(
            cx = cx,
            cy = cy,
            radius = max(0.5f, radius - strokeW / 2f),
            border = colors.outline.withAlpha(0.35f),
            borderWidth = strokeW,
        )
        val phase = ((runtime.animationPhase % 1f) + 1f) % 1f
        val sweep = 250f
        val startDeg = -90f + phase * 360f
        val segments = 18
        val arcRadius = max(0.5f, radius - strokeW / 2f)
        var prevX = 0f
        var prevY = 0f
        for (i in 0 until segments) {
            val angle = (startDeg + sweep * i / segments) * PI / 180.0
            val x = cx + (arcRadius * cos(angle)).toFloat()
            val y = cy + (arcRadius * sin(angle)).toFloat()
            if (i > 0) {
                val alpha = 0.25f + 0.75f * i / segments
                out += DrawCommand.Line(prevX, prevY, x, y, tone.withAlpha(alpha), strokeW)
            }
            prevX = x
            prevY = y
        }
        if (node.label.isNotEmpty()) {
            val font = style.fontSizeCaption
            val x = box.x + modifier.paddingStart + size + style.space8
            val maxW = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd - size - style.space8)
            val label = UiTextMetrics.ellipsize(node.label, font, style.weightRegular, maxW)
            val lh = font * 1.45f
            out += DrawCommand.Text(
                x = x,
                y = box.y + modifier.paddingTop + (innerH - lh) / 2f,
                text = label,
                fontSize = font,
                color = colors.textSecondary,
            )
        }
    }

    private fun paintTabs(
        box: LayoutBox,
        node: UiNode.Tabs,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val enabled = node.enabled
        val font = style.fontSizeBody
        val caption = style.fontSizeCaption
        val padH = modifier.paddingStart + modifier.paddingEnd
        out += DrawCommand.RoundRect(
            x = box.x + modifier.paddingStart,
            y = box.y + box.height - 1f,
            width = max(0f, box.width - padH),
            height = 1f,
            radius = 0f,
            fill = colors.outline.withAlpha(0.45f),
        )
        for (item in node.items) {
            val slot = box.slots.firstOrNull { it.id == UiInteraction.tabSlotId(node.id, item.id) } ?: continue
            val sx = box.x + slot.x
            val sy = box.y + slot.y
            val sw = slot.width
            val sh = slot.height
            val selected = item.id == node.selected
            val slotHovered = enabled && runtime.hoveredId == slot.id
            val slotPressed = enabled && runtime.pressedId == slot.id
            val slotFocused = enabled && runtime.focusedId == slot.id
            if (slotHovered || slotPressed) {
                out += DrawCommand.RoundRect(
                    x = sx + 4f,
                    y = sy + 4f,
                    width = max(0f, sw - 8f),
                    height = max(0f, sh - 8f),
                    radius = style.radiusControl,
                    fill = colors.accentSoft.withAlpha(if (slotPressed) 0.9f else 0.55f),
                )
            }
            val glyphBlock = if (item.glyph.isNotEmpty()) {
                val gw = if (IconRegistry.has(item.glyph)) 18f else UiTextMetrics.lineWidth(item.glyph, font, style.weightMedium)
                gw + 6f
            } else {
                0f
            }
            val badgeTextW = if (item.badge.isNotEmpty()) UiTextMetrics.lineWidth(item.badge, caption, style.weightMedium) else 0f
            val badgeBlock = if (item.badge.isNotEmpty()) badgeTextW + 14f + 6f else 0f
            val labelMaxW = max(0f, sw - style.space16 * 2f - glyphBlock - badgeBlock)
            val weight = if (selected) style.weightSemiBold else style.weightMedium
            val label = UiTextMetrics.ellipsize(item.label, font, weight, labelMaxW)
            val labelW = UiTextMetrics.lineWidth(label, font, weight)
            val total = glyphBlock + labelW + badgeBlock
            var cx = sx + max(0f, (sw - total) / 2f)
            val centerY = sy + sh / 2f - 2f
            val textColor = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                selected -> colors.accent
                slotHovered -> colors.textPrimary
                else -> colors.textSecondary
            }
            if (item.glyph.isNotEmpty()) {
                IconRegistry.drawGlyphOrIcon(
                    out = out,
                    glyphOrName = item.glyph,
                    cx = cx + 9f,
                    cy = centerY,
                    size = 18f,
                    color = textColor,
                    fallbackFontSize = 16f,
                    weight = weight,
                )
                cx += glyphBlock
            }
            out += DrawCommand.Text(
                x = cx,
                y = centerY - font * 1.45f / 2f,
                text = label,
                fontSize = font,
                color = textColor,
                weight = weight,
            )
            cx += labelW
            if (item.badge.isNotEmpty()) {
                val bx = cx + 6f
                val bw = badgeTextW + 14f
                val bh = caption + 6f
                val badgeFill = if (selected) colors.accent else colors.textSecondary.withAlpha(0.28f)
                out += DrawCommand.RoundRect(
                    x = bx,
                    y = centerY - bh / 2f,
                    width = bw,
                    height = bh,
                    radius = bh / 2f,
                    fill = badgeFill,
                )
                out += DrawCommand.Text(
                    x = bx + (bw - badgeTextW) / 2f,
                    y = centerY - caption * 1.45f / 2f,
                    text = item.badge,
                    fontSize = caption,
                    color = if (selected) colors.onAccent else colors.textPrimary,
                    weight = style.weightMedium,
                )
            }
            if (selected) {
                val indicatorW = min(max(0f, sw - style.space16 * 2f), max(24f, labelW + glyphBlock + 12f))
                out += DrawCommand.RoundRect(
                    x = sx + (sw - indicatorW) / 2f,
                    y = sy + sh - 3f,
                    width = indicatorW,
                    height = 3f,
                    radius = 1.5f,
                    fill = colors.accent,
                )
            }
            if (slotFocused) {
                out += DrawCommand.RoundRect(
                    x = sx + 3f,
                    y = sy + 3f,
                    width = max(0f, sw - 6f),
                    height = max(0f, sh - 6f),
                    radius = style.radiusControl,
                    border = colors.accent,
                    borderWidth = 1.5f,
                )
            }
        }
    }

    private fun paintSegmentedControl(
        box: LayoutBox,
        node: UiNode.SegmentedControl,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val enabled = node.enabled
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusControl,
            fill = colors.surfaceAlt.withAlpha(if (enabled) 0.9f else 0.45f),
            border = colors.outline.withAlpha(0.8f),
            borderWidth = 1f,
        )
        val font = style.fontSizeBody
        for (option in node.options) {
            val slot = box.slots.firstOrNull { it.id == UiInteraction.segmentSlotId(node.id, option.id) } ?: continue
            val sx = box.x + slot.x + 2f
            val sy = box.y + slot.y + 2f
            val sw = max(0f, slot.width - 4f)
            val sh = max(0f, slot.height - 4f)
            val selected = option.id == node.selected
            val slotHovered = enabled && runtime.hoveredId == slot.id
            val slotPressed = enabled && runtime.pressedId == slot.id
            val slotFocused = enabled && runtime.focusedId == slot.id
            when {
                selected -> out += DrawCommand.RoundRect(
                    x = sx,
                    y = sy,
                    width = sw,
                    height = sh,
                    radius = max(0f, style.radiusControl - 1f),
                    fill = if (enabled) colors.accentSoft else colors.surfaceAlt.withAlpha(0.5f),
                    border = if (enabled) colors.accent.withAlpha(0.65f) else colors.outline,
                    borderWidth = 1.2f,
                )
                slotHovered || slotPressed -> out += DrawCommand.RoundRect(
                    x = sx,
                    y = sy,
                    width = sw,
                    height = sh,
                    radius = max(0f, style.radiusControl - 1f),
                    fill = colors.accentSoft.withAlpha(if (slotPressed) 0.6f else 0.3f),
                )
            }
            val glyphBlock = if (option.glyph.isNotEmpty()) {
                val gw = if (IconRegistry.has(option.glyph)) 16f else UiTextMetrics.lineWidth(option.glyph, font, style.weightMedium)
                gw + 5f
            } else {
                0f
            }
            val weight = if (selected) style.weightSemiBold else style.weightMedium
            val label = UiTextMetrics.ellipsize(option.label, font, weight, max(0f, sw - style.space12 * 2f - glyphBlock))
            val labelW = UiTextMetrics.lineWidth(label, font, weight)
            val total = glyphBlock + labelW
            var cx = sx + max(0f, (sw - total) / 2f)
            val cy = sy + sh / 2f
            val color = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                selected -> colors.accent
                slotHovered -> colors.textPrimary
                else -> colors.textSecondary
            }
            if (option.glyph.isNotEmpty()) {
                IconRegistry.drawGlyphOrIcon(
                    out = out,
                    glyphOrName = option.glyph,
                    cx = cx + 8f,
                    cy = cy,
                    size = 16f,
                    color = color,
                    fallbackFontSize = 14f,
                    weight = weight,
                )
                cx += glyphBlock
            }
            out += DrawCommand.Text(
                x = cx,
                y = cy - font * 1.45f / 2f,
                text = label,
                fontSize = font,
                color = color,
                weight = weight,
            )
            if (slotFocused) {
                out += DrawCommand.RoundRect(
                    x = sx,
                    y = sy,
                    width = sw,
                    height = sh,
                    radius = max(0f, style.radiusControl - 1f),
                    border = colors.accent,
                    borderWidth = 1.4f,
                )
            }
        }
    }

    private fun paintNavigationRail(
        box: LayoutBox,
        node: UiNode.NavigationRail,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val enabled = node.enabled
        for (item in node.items) {
            val slot = box.slots.firstOrNull { it.id == UiInteraction.navSlotId(node.id, item.id) } ?: continue
            val sx = box.x + slot.x
            val sy = box.y + slot.y
            val sw = slot.width
            val sh = slot.height
            val selected = item.id == node.selected
            val slotHovered = enabled && runtime.hoveredId == slot.id
            val slotPressed = enabled && runtime.pressedId == slot.id
            val slotFocused = enabled && runtime.focusedId == slot.id
            val fill = when {
                !enabled -> colors.surfaceAlt.withAlpha(0.35f)
                selected -> colors.accentSoft
                slotPressed -> colors.accentSoft.withAlpha(0.9f)
                slotHovered -> colors.accentSoft.withAlpha(0.45f)
                else -> UiColor.Transparent
            }
            if (fill.alpha > 0.01f) {
                out += DrawCommand.RoundRect(
                    x = sx + 4f,
                    y = sy + 2f,
                    width = max(0f, sw - 8f),
                    height = max(0f, sh - 4f),
                    radius = 14f,
                    fill = fill,
                    border = if (selected) colors.accent.withAlpha(0.35f) else UiColor.Transparent,
                    borderWidth = if (selected) 1f else 0f,
                )
            }
            if (slotFocused) {
                out += DrawCommand.RoundRect(
                    x = sx + 4f,
                    y = sy + 2f,
                    width = max(0f, sw - 8f),
                    height = max(0f, sh - 4f),
                    radius = 14f,
                    border = colors.accent,
                    borderWidth = 1.4f,
                )
            }
            val color = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                selected -> colors.accent
                slotHovered -> colors.textPrimary
                else -> colors.textSecondary
            }
            val caption = style.fontSizeCaption
            if (item.glyph.isNotEmpty()) {
                IconRegistry.drawGlyphOrIcon(
                    out = out,
                    glyphOrName = item.glyph,
                    cx = sx + sw / 2f,
                    cy = sy + sh * 0.36f,
                    size = 22f,
                    color = color,
                    fallbackFontSize = 20f,
                    weight = style.weightMedium,
                )
                if (item.label.isNotEmpty()) {
                    val label = UiTextMetrics.ellipsize(item.label, caption, style.weightMedium, max(0f, sw - 8f))
                    val lw = UiTextMetrics.lineWidth(label, caption, style.weightMedium)
                    out += DrawCommand.Text(
                        x = sx + (sw - lw) / 2f,
                        y = sy + sh * 0.64f,
                        text = label,
                        fontSize = caption,
                        color = color,
                        weight = style.weightMedium,
                    )
                }
            } else if (item.label.isNotEmpty()) {
                val label = UiTextMetrics.ellipsize(item.label, style.fontSizeBody, style.weightMedium, max(0f, sw - 8f))
                val lw = UiTextMetrics.lineWidth(label, style.fontSizeBody, style.weightMedium)
                out += DrawCommand.Text(
                    x = sx + (sw - lw) / 2f,
                    y = sy + (sh - style.fontSizeBody * 1.45f) / 2f,
                    text = label,
                    fontSize = style.fontSizeBody,
                    color = color,
                    weight = style.weightMedium,
                )
            }
            if (item.badge.isNotEmpty()) {
                val badgeFont = 10.5f
                val bw = max(16f, UiTextMetrics.lineWidth(item.badge, badgeFont, style.weightSemiBold) + 10f)
                val bh = 16f
                val bx = (sx + sw / 2f + 8f).coerceAtMost(sx + sw - bw - 4f)
                val by = sy + 8f
                out += DrawCommand.RoundRect(
                    x = bx,
                    y = by,
                    width = bw,
                    height = bh,
                    radius = bh / 2f,
                    fill = if (selected) colors.accent else colors.danger,
                )
                val textW = UiTextMetrics.lineWidth(item.badge, badgeFont, style.weightSemiBold)
                out += DrawCommand.Text(
                    x = bx + (bw - textW) / 2f,
                    y = by + (bh - badgeFont * 1.45f) / 2f,
                    text = item.badge,
                    fontSize = badgeFont,
                    color = colors.onAccent,
                    weight = style.weightSemiBold,
                )
            }
            if (selected) {
                out += DrawCommand.RoundRect(
                    x = sx + 2f,
                    y = sy + 14f,
                    width = 3f,
                    height = max(0f, sh - 28f),
                    radius = 1.5f,
                    fill = colors.accent,
                )
            }
        }
    }

    private fun paintRating(
        box: LayoutBox,
        node: UiNode.Rating,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val count = node.max.coerceIn(1, 10)
        val size = style.ratingSize
        val gap = style.ratingGap
        val interactive = !node.readOnly && node.enabled && node.onChange != null
        var preview = node.value
        if (interactive) {
            for (i in 0 until count) {
                val slotId = UiInteraction.ratingSlotId(node.id, i)
                if (runtime.hoveredId == slotId || runtime.pressedId == slotId) {
                    preview = i + 1
                    break
                }
            }
        }
        val activeColor = colors.warning
        val inactiveColor = colors.outline.mix(colors.textSecondary, 0.35f)
        for (i in 0 until count) {
            val cx = box.x + modifier.paddingStart + i * (size + gap) + size / 2f
            val cy = box.y + modifier.paddingTop + size / 2f
            val adjacent = i < preview
            val color = if (!node.enabled) inactiveColor else if (adjacent) activeColor else inactiveColor
            IconRegistry.draw(out, "star", cx, cy, size, color, filled = adjacent && node.enabled)
        }
    }

    private fun paintSnackbar(
        box: LayoutBox,
        node: UiNode.Snackbar,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = node.modifier
        val tone = toneColor(colors, node.tone)
        val innerH = max(0f, box.height - modifier.paddingTop - modifier.paddingBottom)
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = style.radiusControl,
            fill = colors.glassThickest,
            border = tone.withAlpha(if (node.tone == UiTone.Neutral) 0.35f else 0.5f),
            borderWidth = 1f,
            shadowColor = colors.shadow,
            shadowBlur = 12f,
            shadowOffsetY = 4f,
        )
        out += DrawCommand.RoundRect(
            x = box.x + modifier.paddingStart + 2f,
            y = box.y + modifier.paddingTop + 8f,
            width = 3f,
            height = max(0f, innerH - 16f),
            radius = 1.5f,
            fill = tone,
        )
        val iconName = when (node.tone) {
            UiTone.Success -> "check"
            UiTone.Warning, UiTone.Danger -> "warning"
            else -> "info"
        }
        IconRegistry.draw(out, iconName, box.x + modifier.paddingStart + 20f, box.y + modifier.paddingTop + innerH / 2f, 18f, tone)
        val actionSlot = box.slots.firstOrNull { it.id == UiInteraction.snackbarActionSlotId(node) }
        val actionBlock = if (node.actionText.isNotEmpty()) (actionSlot?.width ?: 0f) + style.space8 else 0f
        val textX = box.x + modifier.paddingStart + 38f
        val textMaxW = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd - 38f - actionBlock - style.space8)
        val font = style.fontSizeBody
        val lineH = font * 1.45f
        val message = UiTextMetrics.ellipsize(node.message, font, style.weightRegular, textMaxW)
        out += DrawCommand.Text(
            x = textX,
            y = box.y + modifier.paddingTop + (innerH - lineH) / 2f,
            text = message,
            fontSize = font,
            color = colors.textPrimary,
        )
        if (node.actionText.isNotEmpty()) {
            val ax = if (actionSlot != null) box.x + actionSlot.x else box.x + box.width - modifier.paddingEnd - 16f
            val ay = if (actionSlot != null) box.y + actionSlot.y else box.y + modifier.paddingTop
            val aw = actionSlot?.width ?: UiTextMetrics.lineWidth(node.actionText, style.fontSizeLabel, style.weightSemiBold)
            val ah = actionSlot?.height ?: innerH
            val clickable = node.onAction != null
            val slotHovered = clickable && actionSlot != null && runtime.hoveredId == actionSlot.id
            val slotPressed = clickable && actionSlot != null && runtime.pressedId == actionSlot.id
            val slotFocused = clickable && actionSlot != null && runtime.focusedId == actionSlot.id
            if (slotHovered || slotPressed) {
                out += DrawCommand.RoundRect(
                    x = ax,
                    y = ay + 4f,
                    width = aw,
                    height = max(0f, ah - 8f),
                    radius = 8f,
                    fill = colors.accentSoft.withAlpha(if (slotPressed) 0.9f else 0.5f),
                )
            }
            if (slotFocused) {
                out += DrawCommand.RoundRect(
                    x = ax,
                    y = ay + 2f,
                    width = aw,
                    height = max(0f, ah - 4f),
                    radius = 8f,
                    border = colors.accent,
                    borderWidth = 1.2f,
                )
            }
            val labelW = UiTextMetrics.lineWidth(node.actionText, style.fontSizeLabel, style.weightSemiBold)
            out += DrawCommand.Text(
                x = ax + (aw - labelW) / 2f,
                y = ay + (ah - style.fontSizeLabel * 1.45f) / 2f,
                text = node.actionText,
                fontSize = style.fontSizeLabel,
                color = if (clickable) colors.accent else colors.textSecondary,
                weight = style.weightSemiBold,
            )
        }
    }

    /** 下拉框 / 日期框的收起态：沿用 TextField 的标题、输入框与错误行排版，右侧显示下拉箭头。 */
    private fun paintSelectorField(
        box: LayoutBox,
        label: String,
        value: String,
        placeholder: String,
        errorText: String,
        enabled: Boolean,
        open: Boolean,
        hovered: Boolean,
        theme: VrcTheme,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = box.node.modifier
        val captionSize = style.fontSizeCaption
        val captionLine = captionSize * 1.45f
        if (label.isNotEmpty()) {
            out += DrawCommand.Text(
                x = box.x + modifier.paddingStart + 2f,
                y = box.y + modifier.paddingTop,
                text = label,
                fontSize = captionSize,
                color = when {
                    !enabled -> colors.textSecondary.withAlpha(0.5f)
                    errorText.isNotEmpty() -> colors.danger
                    open -> colors.accent
                    else -> colors.textSecondary
                },
                weight = style.weightMedium,
                maxWidth = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd - 4f),
                maxHeight = captionLine + 2f,
            )
        }
        val fieldX = box.x + modifier.paddingStart
        val fieldW = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd)
        val fieldY = box.y + box.fieldOffsetY
        val fieldH = if (box.fieldHeight > 0f) box.fieldHeight else style.fieldHeight
        val borderColor = when {
            !enabled -> colors.outline.withAlpha(0.4f)
            errorText.isNotEmpty() -> colors.danger
            open -> colors.accent
            hovered -> colors.accent.withAlpha(0.5f)
            else -> colors.outline
        }
        val borderWidth = when {
            open -> 2f
            errorText.isNotEmpty() -> 1.6f
            else -> 1f
        }
        out += DrawCommand.RoundRect(
            x = fieldX,
            y = fieldY,
            width = fieldW,
            height = fieldH,
            radius = style.radiusControl,
            fill = colors.surface.withAlpha(if (enabled) 0.92f else 0.55f),
            border = borderColor,
            borderWidth = borderWidth,
        )
        val padX = style.space16
        val arrowReserve = 30f
        val innerW = max(0f, fieldW - padX * 2f - arrowReserve)
        val fontSize = style.fontSizeInput
        val lineHeight = fontSize * 1.45f
        val textColor = when {
            !enabled -> colors.textSecondary.withAlpha(0.5f)
            value.isEmpty() -> colors.textSecondary.withAlpha(0.65f)
            else -> colors.textPrimary
        }
        val shown = UiTextMetrics.ellipsize(
            (value.ifEmpty { placeholder }).replace('\n', ' '),
            fontSize,
            style.weightRegular,
            innerW,
        )
        if (shown.isNotEmpty()) {
            out += DrawCommand.Text(
                x = fieldX + padX,
                y = fieldY + (fieldH - lineHeight) / 2f,
                text = shown,
                fontSize = fontSize,
                color = textColor,
                maxWidth = innerW,
                maxHeight = lineHeight + 1f,
            )
        }
        IconRegistry.draw(
            out = out,
            name = "chevronDown",
            cx = fieldX + fieldW - padX - 8f,
            cy = fieldY + fieldH / 2f,
            size = 16f,
            color = when {
                !enabled -> colors.textSecondary.withAlpha(0.4f)
                open -> colors.accent
                else -> colors.textSecondary
            },
        )
        if (errorText.isNotEmpty()) {
            out += DrawCommand.Text(
                x = fieldX + 2f,
                y = box.y + box.height - captionLine,
                text = errorText,
                fontSize = captionSize,
                color = colors.danger,
                maxWidth = fieldW,
                maxHeight = captionLine + 2f,
            )
        }
    }

    private fun paintTable(
        box: LayoutBox,
        node: UiNode.Table,
        theme: VrcTheme,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val modifier = box.node.modifier
        val x0 = box.x + modifier.paddingStart
        val y0 = box.y + modifier.paddingTop
        val totalW = max(0f, box.width - modifier.paddingStart - modifier.paddingEnd)
        if (node.columns.isEmpty() || totalW <= 1f) return
        val weightSum = node.columns.sumOf { it.weight.coerceAtLeast(0.01f).toDouble() }.toFloat()
        val widths = node.columns.map { totalW * it.weight.coerceAtLeast(0.01f) / weightSum }
        val headerH = style.tableHeaderHeight
        out += DrawCommand.RoundRect(
            x = x0,
            y = y0,
            width = totalW,
            height = headerH,
            radius = style.radiusControl,
            fill = colors.accentSoft.withAlpha(if (colors.isDark) 0.5f else 0.75f),
        )
        val headerFont = style.fontSizeCaption
        var colX = x0
        for ((i, column) in node.columns.withIndex()) {
            val cw = widths.getOrElse(i) { 0f }
            val maxW = max(0f, cw - 20f)
            val text = UiTextMetrics.ellipsize(column.label, headerFont, style.weightSemiBold, maxW)
            val tw = UiTextMetrics.lineWidth(text, headerFont, style.weightSemiBold)
            val tx = when (column.align) {
                TextAlign.Center -> colX + (cw - tw) / 2f
                TextAlign.Right -> colX + cw - 10f - tw
                else -> colX + 10f
            }
            out += DrawCommand.Text(
                x = tx,
                y = y0 + (headerH - headerFont * 1.45f) / 2f,
                text = text,
                fontSize = headerFont,
                color = colors.textSecondary,
                weight = style.weightSemiBold,
                maxWidth = maxW,
                maxHeight = headerFont * 1.45f + 1f,
            )
            colX += cw
        }
        val rowH = style.tableRowHeight
        if (node.rows.isEmpty()) {
            val emptyFont = style.fontSizeBody
            val emptyY = y0 + headerH + max(0f, (rowH - emptyFont * 1.45f) / 2f)
            out += DrawCommand.Text(
                x = x0 + 10f,
                y = emptyY,
                text = UiTextMetrics.ellipsize(node.emptyText.ifEmpty { "暂无数据" }, emptyFont, style.weightRegular, max(0f, totalW - 20f)),
                fontSize = emptyFont,
                color = colors.textSecondary,
                maxWidth = max(0f, totalW - 20f),
                maxHeight = emptyFont * 1.45f + 1f,
            )
            return
        }
        val cellFont = style.fontSizeBody
        val cellLine = cellFont * 1.45f
        for ((rowIndex, row) in node.rows.withIndex()) {
            val rowY = y0 + headerH + rowIndex * rowH
            if (rowIndex % 2 == 1) {
                out += DrawCommand.RoundRect(
                    x = x0,
                    y = rowY,
                    width = totalW,
                    height = rowH,
                    radius = 0f,
                    fill = colors.surfaceAlt.withAlpha(if (colors.isDark) 0.28f else 0.45f),
                )
            }
            var cellX = x0
            for (i in node.columns.indices) {
                val cw = widths.getOrElse(i) { 0f }
                val column = node.columns[i]
                val maxW = max(0f, cw - 20f)
                val raw = row.getOrNull(i).orEmpty()
                val text = UiTextMetrics.ellipsize(raw, cellFont, style.weightRegular, maxW)
                val tw = UiTextMetrics.lineWidth(text, cellFont, style.weightRegular)
                val tx = when (column.align) {
                    TextAlign.Center -> cellX + (cw - tw) / 2f
                    TextAlign.Right -> cellX + cw - 10f - tw
                    else -> cellX + 10f
                }
                if (text.isNotEmpty()) {
                    out += DrawCommand.Text(
                        x = tx,
                        y = rowY + (rowH - cellLine) / 2f,
                        text = text,
                        fontSize = cellFont,
                        color = colors.textPrimary,
                        weight = style.weightRegular,
                        maxWidth = maxW,
                        maxHeight = cellLine + 1f,
                    )
                }
                cellX += cw
            }
            out += DrawCommand.Line(
                x1 = x0,
                y1 = rowY + rowH,
                x2 = x0 + totalW,
                y2 = rowY + rowH,
                width = 1f,
                color = colors.outline.withAlpha(0.45f),
            )
        }
    }

    private fun paintAlertDialog(
        box: LayoutBox,
        node: UiNode.AlertDialog,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val geometry = AlertDialogLayout.compute(node, box.width, box.height, theme)
        out += DrawCommand.RoundRect(
            x = box.x,
            y = box.y,
            width = box.width,
            height = box.height,
            radius = 0f,
            fill = UiColor.opaque(0x0A0D14).withAlpha(0.38f),
        )
        val cardX = box.x + geometry.cardX
        val cardY = box.y + geometry.cardY
        out += DrawCommand.RoundRect(
            x = cardX,
            y = cardY,
            width = geometry.cardWidth,
            height = geometry.cardHeight,
            radius = style.radiusCard,
            fill = colors.surface.withAlpha(if (colors.isDark) 0.96f else 0.98f),
            border = colors.outline,
            borderWidth = 1f,
            shadowColor = colors.shadow,
            shadowBlur = 26f,
            shadowOffsetY = 10f,
        )
        val titleX = box.x + geometry.contentX
        val titleY = box.y + geometry.titleTop
        for ((i, line) in geometry.titleLines.withIndex()) {
            out += DrawCommand.Text(
                x = titleX,
                y = titleY + i * geometry.titleLineHeight,
                text = line,
                fontSize = geometry.titleFontSize,
                color = colors.textPrimary,
                weight = style.weightSemiBold,
            )
        }
        val messageY = box.y + geometry.messageTop
        for ((i, line) in geometry.messageLines.withIndex()) {
            out += DrawCommand.Text(
                x = titleX,
                y = messageY + i * geometry.messageLineHeight,
                text = line,
                fontSize = geometry.messageFontSize,
                color = colors.textSecondary,
            )
        }
        paintDialogButton(box, geometry.confirm, node.confirmText, primary = true, tone = node.tone, theme, runtime, out)
        val cancel = geometry.cancel
        if (cancel != null) {
            paintDialogButton(box, cancel, node.cancelText, primary = false, tone = node.tone, theme, runtime, out)
        }
    }

    private fun paintDialogButton(
        box: LayoutBox,
        slot: LayoutSlot,
        label: String,
        primary: Boolean,
        tone: UiTone,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val colors = theme.colors
        val style = theme.style
        val x = box.x + slot.x
        val y = box.y + slot.y
        val hovered = runtime.hoveredId == slot.id
        val pressed = runtime.pressedId == slot.id
        val focused = runtime.focusedId == slot.id
        var fill: UiColor
        var gradientEnd: UiColor
        var textColor: UiColor
        var border = UiColor.Transparent
        var borderWidth = 0f
        if (primary) {
            val toneColor = when (tone) {
                UiTone.Neutral -> colors.accent
                UiTone.Accent -> colors.accent
                UiTone.Success -> colors.success
                UiTone.Warning -> colors.warning
                UiTone.Danger -> colors.danger
                UiTone.Info -> colors.info
            }
            fill = toneColor
            gradientEnd = if (tone == UiTone.Accent || tone == UiTone.Neutral) colors.accentSecondary else toneColor
            textColor = colors.onAccent
            if (hovered) fill = fill.mix(colors.accentSoft.withAlpha(0.5f), 0.28f)
            if (pressed) {
                fill = fill.mix(colors.inkStrong, 0.12f)
                gradientEnd = gradientEnd.mix(colors.inkStrong, 0.12f)
            }
        } else {
            fill = colors.surface.withAlpha(0.9f)
            gradientEnd = fill
            textColor = colors.textPrimary
            border = colors.outline
            borderWidth = 1f
            if (hovered) {
                fill = fill.mix(colors.accentSoft, 0.45f)
                gradientEnd = fill
            }
            if (pressed) {
                fill = fill.mix(colors.inkStrong, 0.08f)
                gradientEnd = fill
            }
        }
        if (focused) {
            border = colors.accent
            borderWidth = 2f
        }
        out += DrawCommand.RoundRect(
            x = x,
            y = y,
            width = slot.width,
            height = slot.height,
            radius = style.radiusControl,
            fill = fill,
            fillGradientEnd = gradientEnd,
            border = border,
            borderWidth = borderWidth,
        )
        val font = style.fontSizeLabel
        val weight = style.weightMedium
        val label = UiTextMetrics.ellipsize(label, font, weight, max(0f, slot.width - 16f))
        val measured = UiTextMetrics.measure(label, font, weight, 0f)
        out += DrawCommand.Text(
            x = x + (slot.width - measured.width) / 2f,
            y = y + (slot.height - measured.height) / 2f,
            text = label,
            fontSize = font,
            color = textColor,
            weight = weight,
        )
    }

    private fun paintScrollbar(box: LayoutBox, theme: VrcTheme, runtime: UiRuntime, out: MutableList<DrawCommand>) {
        if (box.maxScroll <= 0.5f) return
        val colors = theme.colors
        val modifier = box.node.modifier
        val padV = modifier.paddingTop + modifier.paddingBottom
        val visible = max(1f, box.height - padV)
        val contentTotal = max(visible, box.contentHeight)
        val trackW = 6f
        val trackRight = box.x + box.width - 4f
        val trackTop = box.y + 4f
        val trackH = max(0f, box.height - 8f)
        if (trackH <= 1f) return
        val ratio = (visible / contentTotal).coerceIn(0.08f, 1f)
        val thumbH = max(24f, trackH * ratio).coerceAtMost(trackH)
        val progress = (box.scrollOffset / box.maxScroll).coerceIn(0f, 1f)
        val thumbY = trackTop + (trackH - thumbH) * progress
        val hovered = runtime.hoveredScrollKey == box.node.key && box.node.key.isNotEmpty()
        out += DrawCommand.RoundRect(
            x = trackRight,
            y = trackTop,
            width = trackW,
            height = trackH,
            radius = trackW / 2f,
            fill = colors.surfaceAlt.withAlpha(if (hovered) 0.75f else 0.35f),
        )
        out += DrawCommand.RoundRect(
            x = trackRight,
            y = thumbY,
            width = trackW,
            height = thumbH,
            radius = trackW / 2f,
            fill = colors.textSecondary.withAlpha(if (hovered) 0.75f else 0.45f),
        )
    }

    private fun paintTooltip(
        text: String,
        anchor: LayoutBox,
        theme: VrcTheme,
        runtime: UiRuntime,
        out: MutableList<DrawCommand>,
    ) {
        val font = 11.5f
        val weight = 500
        val measured = UiTextMetrics.measure(text, font, weight, 0f)
        val w = measured.width + 20f
        val h = 26f
        val maxX = max(4f, runtime.viewportWidth - w - 4f)
        val x = (anchor.x + anchor.width / 2f - w / 2f).coerceIn(4f, maxX)
        var y = anchor.y - h - 6f
        if (y < 4f) y = anchor.y + anchor.height + 6f
        out += DrawCommand.RoundRect(
            x = x,
            y = y,
            width = w,
            height = h,
            radius = 8f,
            fill = UiColor.opaque(0x0E1624).withAlpha(0.94f),
            border = UiColor.opaque(0x8CB0EA).withAlpha(0.24f),
            borderWidth = 1f,
            shadowColor = UiColor.opaque(0x000000).withAlpha(0.38f),
            shadowBlur = 14f,
            shadowOffsetY = 6f,
        )
        out += DrawCommand.Text(
            x = x + 10f,
            y = y + (h - measured.height) / 2f,
            text = text,
            fontSize = font,
            color = UiColor.opaque(0xF2F7FF),
            weight = weight,
        )
    }
}
