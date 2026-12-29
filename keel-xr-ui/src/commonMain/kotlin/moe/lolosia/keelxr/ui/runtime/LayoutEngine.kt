package moe.lolosia.keelxr.ui.runtime

import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.theme.VrcTheme

/** 约束驱动的布局引擎：measure 产生相对尺寸，place 转成绝对坐标与裁剪区。 */
object LayoutEngine {

    private data class Clip(val x: Float, val y: Float, val width: Float, val height: Float)

    private fun unbounded(value: Float): Boolean = value >= 1_000_000f

    fun layout(
        root: UiNode,
        viewportWidth: Float,
        viewportHeight: Float,
        theme: VrcTheme,
        runtime: UiRuntime,
    ): LayoutBox {
        val w = max(viewportWidth, 1f)
        val h = max(viewportHeight, 1f)
        val box = measure(root, LayoutConstraints(w, h), theme, runtime)
        place(box, 0f, 0f, Clip(0f, 0f, w, h))
        return box
    }

    fun measure(node: UiNode, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val style = theme.style
        return when (node) {
            is UiNode.Column -> measureColumn(
                node = node,
                children = node.children,
                spacing = node.spacing,
                innerPadding = 0f,
                horizontalAlignment = node.horizontalAlignment,
                constraints = constraints,
                theme = theme,
                runtime = runtime,
            )
            is UiNode.Card -> measureColumn(
                node = node,
                children = node.children,
                spacing = node.spacing,
                innerPadding = style.space16,
                horizontalAlignment = node.horizontalAlignment,
                constraints = constraints,
                theme = theme,
                runtime = runtime,
            )
            is UiNode.Row -> measureRow(node, constraints, theme, runtime)
            is UiNode.Box -> measureBox(node, constraints, theme, runtime)
            is UiNode.FlowRow -> measureFlowRow(node, constraints, theme, runtime)
            is UiNode.Scroll -> measureScroll(node, constraints, theme, runtime)
            is UiNode.Spacer -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 0f, constraints)
                    height = resolveHeight(m, 0f, constraints)
                }
            }
            is UiNode.Text -> measureText(node, constraints, theme)
            is UiNode.Button -> measureButton(node, constraints, theme)
            is UiNode.IconButton -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    val size = style.iconButtonSize
                    width = resolveWidth(m, size, constraints)
                    height = resolveHeight(m, size, constraints)
                }
            }
            is UiNode.TextField -> measureTextField(node, constraints, theme)
            is UiNode.Checkbox -> measureToggleRow(node.modifier, node.label, constraints, theme, style.checkboxSize) { LayoutBox(node) }
            is UiNode.Switch -> measureToggleRow(node.modifier, node.label, constraints, theme, style.switchWidth) { LayoutBox(node) }
            is UiNode.Slider -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 200f, constraints)
                    height = resolveHeight(m, style.sliderHeight, constraints)
                }
            }
            is UiNode.Chip -> {
                val m = node.modifier
                val textSize = style.fontSizeBody
                val labelWidth = UiTextMetrics.measure(node.label, textSize, style.weightMedium, 0f).width
                LayoutBox(node).apply {
                    width = resolveWidth(m, labelWidth + style.space24 + m.paddingStart + m.paddingEnd, constraints)
                    height = resolveHeight(m, style.chipHeight, constraints)
                }
            }
            is UiNode.Badge -> {
                val m = node.modifier
                val labelWidth = UiTextMetrics.measure(node.label, style.fontSizeCaption, style.weightMedium, 0f).width
                LayoutBox(node).apply {
                    width = resolveWidth(m, labelWidth + style.space20 + m.paddingStart + m.paddingEnd, constraints)
                    height = resolveHeight(m, style.badgeHeight, constraints)
                }
            }
            is UiNode.ListItem -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(if (m.widthDp == null) m.copy(fillMaxWidth = true) else m, constraints.maxWidth, constraints)
                    height = resolveHeight(m, style.listItemHeight, constraints)
                }
            }
            is UiNode.Progress -> {
                val m = node.modifier
                val labelH = if (node.label.isNotEmpty()) style.fontSizeCaption * 1.45f + 6f else 0f
                LayoutBox(node).apply {
                    width = resolveWidth(m, 200f, constraints)
                    height = resolveHeight(m, labelH + style.progressHeight, constraints)
                }
            }
            is UiNode.Divider -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m.copy(fillMaxWidth = m.widthDp == null), constraints.maxWidth, constraints)
                    height = resolveHeight(m, 1f, constraints)
                }
            }
            is UiNode.Icon -> {
                val m = node.modifier
                val size = node.size ?: 20f
                LayoutBox(node).apply {
                    width = resolveWidth(m, size, constraints)
                    height = resolveHeight(m, size, constraints)
                }
            }
            is UiNode.Image -> measureImage(node, constraints, runtime)
            is UiNode.Tabs -> measureTabs(node, constraints, theme)
            is UiNode.SegmentedControl -> measureSegmentedControl(node, constraints, theme)
            is UiNode.NavigationRail -> measureNavigationRail(node, constraints, theme)
            is UiNode.Rating -> measureRating(node, constraints, theme)
            is UiNode.Spinner -> measureSpinner(node, constraints, theme)
            is UiNode.Snackbar -> measureSnackbar(node, constraints, theme)
            is UiNode.AlertDialog -> measureAlertDialog(node, constraints, theme)
            is UiNode.Dropdown -> measureDropdown(node, constraints, theme)
            is UiNode.Table -> measureTable(node, constraints, theme)
            is UiNode.DatePicker -> measureDatePicker(node, constraints, theme)
        }
    }

    private fun measureImage(node: UiNode.Image, constraints: LayoutConstraints, runtime: UiRuntime): LayoutBox {
        val m = node.modifier
        val intrinsic = runtime.imageCache.probe(node.source)
        val aspect: Float? = intrinsic?.let { pair ->
            val value = pair.second.toFloat() / max(1, pair.first)
            value.takeIf { it.isFinite() && it > 0f }
        }
        var natW = intrinsic?.first?.toFloat() ?: 64f
        var natH = intrinsic?.second?.toFloat() ?: 64f
        val maxNat = max(natW, natH)
        if (maxNat > 256f) {
            val scale = 256f / maxNat
            natW *= scale
            natH *= scale
        }
        val fixedW = m.widthDp
        val fixedH = m.heightDp
        val box = LayoutBox(node)
        box.width = when {
            fixedW != null -> resolveWidth(m, fixedW, constraints)
            m.fillMaxWidth -> constraints.maxWidth
            fixedH != null && aspect != null -> resolveWidth(m, fixedH / aspect, constraints)
            else -> resolveWidth(m, natW, constraints)
        }
        val wrapHeight = when {
            fixedH != null -> fixedH
            (fixedW != null || m.fillMaxWidth) && aspect != null -> box.width * aspect
            m.fillMaxHeight && !unbounded(constraints.maxHeight) -> constraints.maxHeight
            else -> natH
        }
        box.height = resolveHeight(m, wrapHeight, constraints)
        return box
    }

    private fun resolveWidth(modifier: Modifier, wrapWidth: Float, constraints: LayoutConstraints): Float {
        val fixed = modifier.widthDp
        return when {
            fixed != null -> min(fixed, constraints.maxWidth)
            modifier.fillMaxWidth -> constraints.maxWidth
            else -> max(wrapWidth, constraints.minWidth).coerceAtMost(constraints.maxWidth)
        }
    }

    private fun resolveHeight(modifier: Modifier, wrapHeight: Float, constraints: LayoutConstraints): Float {
        val fixed = modifier.heightDp
        var h = when {
            fixed != null -> fixed
            modifier.fillMaxHeight && !unbounded(constraints.maxHeight) -> constraints.maxHeight
            else -> wrapHeight
        }
        val minHeight = modifier.minHeight
        if (minHeight != null && h < minHeight) h = minHeight
        return h
    }

    private fun horizontalOffset(alignment: HorizontalAlignment, containerWidth: Float, childWidth: Float): Float = when (alignment) {
        HorizontalAlignment.Start -> 0f
        HorizontalAlignment.Center -> (containerWidth - childWidth) / 2f
        HorizontalAlignment.End -> containerWidth - childWidth
    }.coerceAtLeast(0f)

    private fun verticalOffset(alignment: VerticalAlignment, containerHeight: Float, childHeight: Float): Float = when (alignment) {
        VerticalAlignment.Top -> 0f
        VerticalAlignment.Center -> (containerHeight - childHeight) / 2f
        VerticalAlignment.Bottom -> containerHeight - childHeight
    }.coerceAtLeast(0f)

    private fun weightSum(children: List<UiNode>): Float =
        children.sumOf { child ->
            val w = child.modifier.weight.toDouble()
            if (w > 0.0) w else 0.0
        }.toFloat()

    private fun measureColumn(
        node: UiNode,
        children: List<UiNode>,
        spacing: Float,
        innerPadding: Float,
        horizontalAlignment: HorizontalAlignment,
        constraints: LayoutConstraints,
        theme: VrcTheme,
        runtime: UiRuntime,
    ): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padStart = modifier.paddingStart + innerPadding
        val padEnd = modifier.paddingEnd + innerPadding
        val padTop = modifier.paddingTop + innerPadding
        val padBottom = modifier.paddingBottom + innerPadding
        val padH = padStart + padEnd
        val padV = padTop + padBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val outerH = modifier.heightDp ?: if (modifier.fillMaxHeight && !unbounded(constraints.maxHeight)) constraints.maxHeight else null
        val innerMaxH = when {
            outerH != null -> max(0f, outerH - padV)
            !unbounded(constraints.maxHeight) -> max(0f, constraints.maxHeight - padV)
            else -> Float.MAX_VALUE
        }
        val n = children.size
        val spacingTotal = spacing * max(0, n - 1)
        val weightTotal = weightSum(children)
        val allowWeights = weightTotal > 0f && !unbounded(innerMaxH)
        val measured = arrayOfNulls<LayoutBox>(n)
        var fixedHeight = 0f
        var usedY = 0f
        for ((i, child) in children.withIndex()) {
            if (allowWeights && child.modifier.weight > 0f) continue
            val remainingH = if (!unbounded(innerMaxH)) max(0f, innerMaxH - usedY) else Float.MAX_VALUE
            val cb = measure(child, LayoutConstraints(childMaxW, remainingH), theme, runtime)
            measured[i] = cb
            usedY += cb.height
            if (i != children.lastIndex) usedY += spacing
            fixedHeight += cb.height
        }
        if (allowWeights) {
            val remaining = max(0f, innerMaxH - fixedHeight - spacingTotal)
            for ((i, child) in children.withIndex()) {
                if (child.modifier.weight <= 0f) continue
                val share = remaining * (child.modifier.weight / weightTotal)
                val cb = measure(child, LayoutConstraints(childMaxW, share), theme, runtime)
                if (cb.height < share) cb.height = share
                measured[i] = cb
            }
        }
        var maxChildW = 0f
        for (cb in measured) if (cb != null) maxChildW = max(maxChildW, cb.width)
        val boxWidth = resolveWidth(modifier, maxChildW + padH, constraints)
        box.width = boxWidth
        val innerWidth = max(0f, boxWidth - padH)
        var cursorY = padTop
        for ((i, cb) in measured.withIndex()) {
            if (cb == null) continue
            val alignment = children[i].modifier.horizontalAlign ?: horizontalAlignment
            cb.x = padStart + horizontalOffset(alignment, innerWidth, cb.width)
            cb.y = cursorY
            box.children += cb
            cursorY += cb.height
            if (i != children.lastIndex) cursorY += spacing
        }
        box.height = resolveHeight(modifier, cursorY + padBottom, constraints)
        return box
    }

    private fun measureRow(node: UiNode.Row, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padStart = modifier.paddingStart
        val padEnd = modifier.paddingEnd
        val padTop = modifier.paddingTop
        val padBottom = modifier.paddingBottom
        val padH = padStart + padEnd
        val padV = padTop + padBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val outerH = modifier.heightDp ?: if (modifier.fillMaxHeight && !unbounded(constraints.maxHeight)) constraints.maxHeight else null
        val childMaxH = outerH?.let { max(0f, it - padV) } ?: constraints.maxHeight
        val n = node.children.size
        val spacingTotal = node.spacing * max(0, n - 1)
        val weightTotal = weightSum(node.children)
        val measured = arrayOfNulls<LayoutBox>(n)
        var fixedWidth = 0f
        for ((i, child) in node.children.withIndex()) {
            if (child.modifier.weight <= 0f) {
                val cb = measure(child, LayoutConstraints(childMaxW, childMaxH), theme, runtime)
                measured[i] = cb
                fixedWidth += cb.width
            }
        }
        if (weightTotal > 0f) {
            val remaining = max(0f, childMaxW - fixedWidth - spacingTotal)
            for ((i, child) in node.children.withIndex()) {
                if (child.modifier.weight <= 0f) continue
                val share = remaining * (child.modifier.weight / weightTotal)
                val cb = measure(child, LayoutConstraints(share, childMaxH, minWidth = share), theme, runtime)
                if (cb.width < share) cb.width = share
                measured[i] = cb
            }
        }
        var contentW = 0f
        var maxH = 0f
        for (cb in measured) {
            if (cb == null) continue
            contentW += cb.width
            maxH = max(maxH, cb.height)
        }
        contentW += spacingTotal
        val boxWidth = resolveWidth(modifier, contentW + padH, constraints)
        box.width = boxWidth
        val innerW = max(0f, boxWidth - padH)
        val leftover = max(0f, innerW - contentW)
        var gap = node.spacing
        var startOffset = 0f
        when (node.horizontalArrangement) {
            HorizontalArrangement.Start -> Unit
            HorizontalArrangement.Center -> startOffset = leftover / 2f
            HorizontalArrangement.End -> startOffset = leftover
            HorizontalArrangement.SpaceBetween -> if (n > 1) gap += leftover / (n - 1)
            HorizontalArrangement.SpaceAround -> if (n > 0) {
                val extra = leftover / n
                gap += extra
                startOffset = extra / 2f
            }
        }
        box.height = resolveHeight(modifier, maxH + padV, constraints)
        val innerH = max(0f, box.height - padV)
        var x = padStart + startOffset
        for ((i, cb) in measured.withIndex()) {
            if (cb == null) continue
            cb.x = x
            cb.y = if (node.verticalCenter) padTop + max(0f, (innerH - cb.height) / 2f) else padTop
            box.children += cb
            x += cb.width
            if (i != node.children.lastIndex) x += gap
        }
        return box
    }

    private fun measureBox(node: UiNode.Box, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padStart = modifier.paddingStart
        val padEnd = modifier.paddingEnd
        val padTop = modifier.paddingTop
        val padBottom = modifier.paddingBottom
        val padH = padStart + padEnd
        val padV = padTop + padBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val outerH = modifier.heightDp ?: if (modifier.fillMaxHeight && !unbounded(constraints.maxHeight)) constraints.maxHeight else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val childMaxH = outerH?.let { max(0f, it - padV) } ?: constraints.maxHeight
        var maxChildW = 0f
        var maxChildH = 0f
        for (child in node.children) {
            val limitH = if (child is UiNode.AlertDialog && unbounded(childMaxH)) 480f else childMaxH
            val cb = measure(child, LayoutConstraints(childMaxW, limitH), theme, runtime)
            box.children += cb
            maxChildW = max(maxChildW, cb.width)
            maxChildH = max(maxChildH, cb.height)
        }
        box.width = resolveWidth(modifier, maxChildW + padH, constraints)
        box.height = resolveHeight(modifier, maxChildH + padV, constraints)
        val innerW = max(0f, box.width - padH)
        val innerH = max(0f, box.height - padV)
        for (cb in box.children) {
            if (cb.node is UiNode.AlertDialog) {
                cb.x = padStart
                cb.y = padTop
                continue
            }
            val alignment = cb.node.modifier.align ?: node.contentAlignment
            cb.x = padStart + horizontalOffset(alignment.horizontal, innerW, cb.width)
            cb.y = padTop + verticalOffset(alignment.vertical, innerH, cb.height)
        }
        return box
    }

    private fun measureFlowRow(node: UiNode.FlowRow, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padStart = modifier.paddingStart
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val availW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        var x = padStart
        var y = modifier.paddingTop
        var lineHeight = 0f
        var widest = 0f
        for ((index, child) in node.children.withIndex()) {
            val cb = measure(child, LayoutConstraints(availW, Float.MAX_VALUE), theme, runtime)
            if (x > padStart && x + cb.width > padStart + availW) {
                x = padStart
                y += lineHeight + node.runSpacing
                lineHeight = 0f
            }
            cb.x = x
            cb.y = y
            x += cb.width
            if (index != node.children.lastIndex) x += node.spacing
            widest = max(widest, x - padStart)
            lineHeight = max(lineHeight, cb.height)
            box.children += cb
        }
        val wrapW = widest + padH
        val wrapH = if (node.children.isEmpty()) modifier.paddingTop + modifier.paddingBottom else y + lineHeight + modifier.paddingBottom
        box.width = resolveWidth(modifier, wrapW, constraints)
        box.height = resolveHeight(modifier, wrapH, constraints)
        return box
    }

    private fun measureScroll(node: UiNode.Scroll, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val measured = mutableListOf<LayoutBox>()
        var contentH = 0f
        var maxChildW = 0f
        for (child in node.children) {
            val cb = measure(child, LayoutConstraints(childMaxW, Float.MAX_VALUE), theme, runtime)
            measured += cb
            contentH += cb.height
            maxChildW = max(maxChildW, cb.width)
        }
        val contentTotal = contentH + padV
        val capped = if (unbounded(constraints.maxHeight)) contentTotal else min(contentTotal, constraints.maxHeight)
        val outerH = resolveHeight(modifier, max(0f, capped), constraints)
        val visibleContentH = max(0f, outerH - padV)
        val maxScroll = max(0f, contentH - visibleContentH)
        val offset = (runtime.scrollOffsets[node.key] ?: 0f).coerceIn(0f, maxScroll)
        runtime.scrollOffsets[node.key] = offset
        var y = modifier.paddingTop - offset
        for (cb in measured) {
            cb.x = modifier.paddingStart
            cb.y = y
            y += cb.height
            box.children += cb
        }
        box.contentHeight = contentH
        box.scrollOffset = offset
        box.maxScroll = maxScroll
        box.width = resolveWidth(modifier, maxChildW + padH, constraints)
        box.height = outerH
        return box
    }

    private fun measureText(node: UiNode.Text, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val fontSize = node.fontSize ?: theme.style.fontSizeBody
        val lineHeight = if (node.lineHeight > 0f) node.lineHeight else fontSize * 1.45f
        val effectiveMaxLines = when {
            node.maxLines > 0 -> node.maxLines
            node.singleLine -> 1
            else -> 0
        }
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val availW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val single = effectiveMaxLines == 1
        val displayText = if (single) node.text.replace('\n', ' ') else node.text
        val wrapWidth = if (single) 0f else availW
        val rawLines = UiTextMetrics.wrapLines(displayText, fontSize, node.weight, wrapWidth, node.monospace)
        var naturalW = 0f
        for (line in rawLines) naturalW = max(naturalW, UiTextMetrics.lineWidth(line, fontSize, node.weight, node.monospace))
        if (wrapWidth > 0f) naturalW = min(naturalW, wrapWidth)
        val boxW = resolveWidth(modifier, naturalW + padH, constraints)
        val contentW = max(0f, boxW - padH)
        var lines = rawLines
        var truncated = false
        if (effectiveMaxLines > 0 && lines.size > effectiveMaxLines) {
            lines = lines.take(effectiveMaxLines)
            truncated = true
        }
        val finalLines = lines.toMutableList()
        if (finalLines.isNotEmpty()) {
            val lastIndex = finalLines.lastIndex
            val lastWidth = UiTextMetrics.lineWidth(finalLines[lastIndex], fontSize, node.weight, node.monospace)
            if (node.overflow == TextOverflow.Ellipsis && (truncated || lastWidth > contentW + 0.5f)) {
                finalLines[lastIndex] = UiTextMetrics.ellipsize(
                    text = finalLines[lastIndex],
                    fontSize = fontSize,
                    weight = node.weight,
                    maxWidth = contentW,
                    monospace = node.monospace,
                    force = truncated,
                )
            }
        }
        box.textLines = finalLines
        box.lineHeight = lineHeight
        box.textMaxWidth = if (single) 0f else availW
        box.width = boxW
        box.height = resolveHeight(modifier, finalLines.size * lineHeight + padV, constraints)
        return box
    }

    private fun measureButton(node: UiNode.Button, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val labelWidth = UiTextMetrics.measure(node.label, style.fontSizeLabel, style.weightMedium, 0f).width
        val glyphBlock = if (node.leadingGlyph.isNotEmpty()) {
            val glyphW = if (IconRegistry.has(node.leadingGlyph)) 18f else UiTextMetrics.measure(node.leadingGlyph, 18f, style.weightMedium, 0f).width
            glyphW + 6f
        } else {
            0f
        }
        val box = LayoutBox(node)
        val padH = style.space24 + modifier.paddingStart + modifier.paddingEnd
        box.width = resolveWidth(modifier, glyphBlock + labelWidth + padH, constraints)
        box.height = resolveHeight(modifier, style.buttonHeight, constraints)
        return box
    }

    private fun measureTextField(node: UiNode.TextField, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val captionLine = style.fontSizeCaption * 1.45f
        val labelHeight = if (node.label.isNotEmpty()) captionLine + style.fieldLabelGap else 0f
        val errorHeight = if (node.errorText.isNotEmpty()) captionLine + 2f else 0f
        val fieldBase = if (node.multiline) style.fieldHeight * 2.6f else style.fieldHeight
        val wrapW = if (node.multiline) 360f else 260f
        box.width = resolveWidth(modifier, wrapW + padH, constraints)
        val overall = resolveHeight(modifier, labelHeight + fieldBase + errorHeight + padV, constraints)
        val fieldH = max(0f, overall - padV - labelHeight - errorHeight)
        box.fieldOffsetY = modifier.paddingTop + labelHeight
        box.fieldHeight = fieldH
        box.height = overall
        val reveal = node.password && node.showPasswordToggle && node.enabled
        box.slots = if (reveal) {
            val hit = min(32f, max(0f, fieldH))
            val slotX = max(0f, box.width - modifier.paddingEnd - style.space8 - 32f)
            val slotY = box.fieldOffsetY + max(0f, (fieldH - hit) / 2f)
            listOf(LayoutSlot(UiInteraction.revealSlotId(node), slotX, slotY, 32f, hit))
        } else {
            emptyList()
        }
        return box
    }

    private fun measureToggleRow(
        modifier: Modifier,
        label: String,
        constraints: LayoutConstraints,
        theme: VrcTheme,
        controlWidth: Float,
        create: () -> LayoutBox,
    ): LayoutBox {
        val style = theme.style
        val labelWidth = UiTextMetrics.measure(label, style.fontSizeBody, style.weightRegular, 0f).width
        val padH = modifier.paddingStart + modifier.paddingEnd + style.space8
        val box = create()
        box.width = resolveWidth(modifier, controlWidth + padH + labelWidth, constraints)
        box.height = resolveHeight(modifier, maxOf(32f, style.minRayTarget), constraints)
        return box
    }

    private fun measureTabs(node: UiNode.Tabs, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val availW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val labelFont = style.fontSizeBody
        val naturalWidths = node.items.map { item ->
            val glyphW = if (item.glyph.isNotEmpty()) {
                (if (IconRegistry.has(item.glyph)) 18f else UiTextMetrics.lineWidth(item.glyph, labelFont, style.weightMedium)) + 6f
            } else {
                0f
            }
            val badgeW = if (item.badge.isNotEmpty()) UiTextMetrics.lineWidth(item.badge, style.fontSizeCaption, style.weightMedium) + 14f else 0f
            val labelW = UiTextMetrics.lineWidth(item.label, labelFont, style.weightMedium)
            max(64f, style.space16 * 2f + glyphW + labelW + badgeW)
        }
        val totalNatural = naturalWidths.sum()
        val even = node.even || totalNatural > availW || node.items.isEmpty()
        val widths: List<Float> = if (node.items.isEmpty()) {
            emptyList()
        } else if (even) {
            val share = availW / node.items.size
            node.items.map { share }
        } else {
            naturalWidths
        }
        val usedW = widths.sum()
        box.width = resolveWidth(modifier, usedW + padH, constraints)
        box.height = resolveHeight(modifier, style.tabHeight + padV, constraints)
        val slotH = max(0f, box.height - padV)
        val slots = mutableListOf<LayoutSlot>()
        var x = modifier.paddingStart
        for ((i, item) in node.items.withIndex()) {
            val w = widths.getOrElse(i) { 0f }
            slots += LayoutSlot(UiInteraction.tabSlotId(node.id, item.id), x, modifier.paddingTop, w, slotH)
            x += w
        }
        box.slots = if (node.enabled) slots else emptyList()
        return box
    }

    private fun measureSegmentedControl(node: UiNode.SegmentedControl, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val availW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val labelFont = style.fontSizeBody
        val naturalWidths = node.options.map { option ->
            val glyphW = if (option.glyph.isNotEmpty()) {
                (if (IconRegistry.has(option.glyph)) 16f else UiTextMetrics.lineWidth(option.glyph, labelFont, style.weightMedium)) + 5f
            } else {
                0f
            }
            val labelW = UiTextMetrics.lineWidth(option.label, labelFont, style.weightMedium)
            max(56f, style.space12 * 2f + glyphW + labelW)
        }
        val totalNatural = naturalWidths.sum()
        val equal = outerW != null || totalNatural > availW
        val widths: List<Float> = when {
            node.options.isEmpty() -> emptyList()
            equal -> {
                val share = availW / node.options.size
                node.options.map { share }
            }
            else -> naturalWidths
        }
        val usedW = widths.sum()
        box.width = resolveWidth(modifier, usedW + padH, constraints)
        box.height = resolveHeight(modifier, style.segmentHeight + padV, constraints)
        val slotH = max(0f, box.height - padV)
        val slots = mutableListOf<LayoutSlot>()
        var x = modifier.paddingStart
        for ((i, option) in node.options.withIndex()) {
            val w = widths.getOrElse(i) { 0f }
            slots += LayoutSlot(UiInteraction.segmentSlotId(node.id, option.id), x, modifier.paddingTop, w, slotH)
            x += w
        }
        box.slots = if (node.enabled) slots else emptyList()
        return box
    }

    private fun measureNavigationRail(node: UiNode.NavigationRail, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val itemGap = style.space4
        val count = node.items.size
        val contentH = if (count == 0) 0f else count * style.navItemHeight + (count - 1) * itemGap
        box.width = resolveWidth(modifier, style.navigationRailWidth, constraints)
        box.height = resolveHeight(modifier, contentH + padV, constraints)
        val itemW = max(0f, box.width - padH)
        val slots = mutableListOf<LayoutSlot>()
        for ((i, item) in node.items.withIndex()) {
            slots += LayoutSlot(
                id = UiInteraction.navSlotId(node.id, item.id),
                x = modifier.paddingStart,
                y = modifier.paddingTop + i * (style.navItemHeight + itemGap),
                width = itemW,
                height = style.navItemHeight,
            )
        }
        box.slots = if (node.enabled) slots else emptyList()
        return box
    }

    private fun measureRating(node: UiNode.Rating, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val count = node.max.coerceIn(1, 10)
        val size = style.ratingSize
        val gap = style.ratingGap
        val totalW = count * size + (count - 1) * gap
        box.width = resolveWidth(modifier, totalW, constraints)
        box.height = resolveHeight(modifier, size, constraints)
        val interactive = !node.readOnly && node.enabled && node.onChange != null
        box.slots = if (interactive) {
            (0 until count).map { i ->
                LayoutSlot(
                    id = UiInteraction.ratingSlotId(node.id, i),
                    x = modifier.paddingStart + i * (size + gap),
                    y = modifier.paddingTop,
                    width = size,
                    height = size,
                )
            }
        } else {
            emptyList()
        }
        return box
    }

    private fun measureSpinner(node: UiNode.Spinner, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val size = node.size ?: style.spinnerSize
        val labelW = if (node.label.isNotEmpty()) style.space8 + UiTextMetrics.lineWidth(node.label, style.fontSizeCaption, style.weightRegular) else 0f
        val labelH = if (node.label.isNotEmpty()) style.fontSizeCaption * 1.45f else 0f
        box.width = resolveWidth(modifier, size + labelW + modifier.paddingStart + modifier.paddingEnd, constraints)
        box.height = resolveHeight(modifier, max(size, labelH) + modifier.paddingTop + modifier.paddingBottom, constraints)
        return box
    }

    private fun measureSnackbar(node: UiNode.Snackbar, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val fillModifier = if (modifier.widthDp == null && !modifier.fillMaxWidth) modifier.copy(fillMaxWidth = true) else modifier
        box.width = resolveWidth(fillModifier, constraints.maxWidth, constraints)
        box.height = resolveHeight(modifier, style.snackbarHeight + padV, constraints)
        val slots = mutableListOf<LayoutSlot>()
        if (node.actionText.isNotEmpty()) {
            val actionW = UiTextMetrics.lineWidth(node.actionText, style.fontSizeLabel, style.weightSemiBold) + style.space24
            val h = max(0f, box.height - padV)
            slots += LayoutSlot(
                id = UiInteraction.snackbarActionSlotId(node),
                x = max(0f, box.width - modifier.paddingEnd - actionW - style.space8),
                y = modifier.paddingTop,
                width = actionW,
                height = h,
            )
        }
        box.slots = slots
        return box
    }

    private data class FieldShell(
        val width: Float,
        val height: Float,
        val fieldOffsetY: Float,
        val fieldHeight: Float,
    )

    /** 单选字段（Dropdown / DatePicker）与 TextField 单行形态一致：标题 + 输入框 + 错误行。 */
    private fun measureFieldShell(
        modifier: Modifier,
        label: String,
        errorText: String,
        constraints: LayoutConstraints,
        theme: VrcTheme,
    ): FieldShell {
        val style = theme.style
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val captionLine = style.fontSizeCaption * 1.45f
        val labelHeight = if (label.isNotEmpty()) captionLine + style.fieldLabelGap else 0f
        val errorHeight = if (errorText.isNotEmpty()) captionLine + 2f else 0f
        val fieldBase = style.fieldHeight
        val width = resolveWidth(modifier, 260f + padH, constraints)
        val overall = resolveHeight(modifier, labelHeight + fieldBase + errorHeight + padV, constraints)
        val fieldH = max(0f, overall - padV - labelHeight - errorHeight)
        return FieldShell(width, overall, modifier.paddingTop + labelHeight, fieldH)
    }

    private fun measureDropdown(node: UiNode.Dropdown, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val shell = measureFieldShell(node.modifier, node.label, node.errorText, constraints, theme)
        return LayoutBox(node).apply {
            width = shell.width
            height = shell.height
            fieldOffsetY = shell.fieldOffsetY
            fieldHeight = shell.fieldHeight
        }
    }

    private fun measureDatePicker(node: UiNode.DatePicker, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val shell = measureFieldShell(node.modifier, node.label, "", constraints, theme)
        return LayoutBox(node).apply {
            width = shell.width
            height = shell.height
            fieldOffsetY = shell.fieldOffsetY
            fieldHeight = shell.fieldHeight
        }
    }

    private fun measureTable(node: UiNode.Table, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val fill = if (modifier.widthDp == null && !modifier.fillMaxWidth) modifier.copy(fillMaxWidth = true) else modifier
        box.width = resolveWidth(fill, constraints.maxWidth, constraints).let { max(0f, it) }
        if (box.width < 1f) box.width = max(0f, constraints.maxWidth - padH)
        val headerH = if (node.columns.isEmpty()) 0f else style.tableHeaderHeight
        val bodyH = if (node.rows.isEmpty()) style.tableRowHeight else node.rows.size * style.tableRowHeight
        box.height = resolveHeight(modifier, headerH + bodyH + padV, constraints)
        return box
    }

    private fun measureAlertDialog(node: UiNode.AlertDialog, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val viewportW = if (unbounded(constraints.maxWidth)) 720f else constraints.maxWidth
        val viewportH = if (unbounded(constraints.maxHeight)) 480f else constraints.maxHeight
        box.width = if (modifier.widthDp != null) resolveWidth(modifier, viewportW, constraints) else viewportW
        box.height = resolveHeight(modifier, viewportH, constraints)
        val geometry = AlertDialogLayout.compute(node, box.width, box.height, theme)
        box.slots = listOfNotNull(geometry.confirm, geometry.cancel, geometry.scrim)
        return box
    }

    private fun place(box: LayoutBox, originX: Float, originY: Float, clip: Clip) {
        box.x += originX
        box.y += originY
        box.clipX = clip.x
        box.clipY = clip.y
        box.clipWidth = clip.width
        box.clipHeight = clip.height
        val childClip = if (box.node is UiNode.Scroll) {
            val left = max(clip.x, box.x)
            val top = max(clip.y, box.y)
            val right = min(clip.x + clip.width, box.x + box.width)
            val bottom = min(clip.y + clip.height, box.y + box.height)
            Clip(left, top, max(0f, right - left), max(0f, bottom - top))
        } else {
            clip
        }
        for (child in box.children) place(child, box.x, box.y, childClip)
    }
}
