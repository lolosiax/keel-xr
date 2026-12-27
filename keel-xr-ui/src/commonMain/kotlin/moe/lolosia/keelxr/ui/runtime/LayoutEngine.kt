package moe.lolosia.keelxr.ui.runtime

import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.theme.VrcTheme

/** 约束驱动的布局引擎：measure 产生相对尺寸，place 转成绝对坐标与裁剪区。 */
object LayoutEngine {

    private data class Clip(val x: Float, val y: Float, val width: Float, val height: Float)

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
            is UiNode.Column -> measureColumn(node, node.children, node.spacing, 0f, constraints, theme, runtime)
            is UiNode.Card -> measureColumn(node, node.children, node.spacing, style.space16, constraints, theme, runtime)
            is UiNode.Row -> measureRow(node, constraints, theme, runtime)
            is UiNode.Box -> measureBox(node, constraints, theme, runtime)
            is UiNode.FlowRow -> measureFlowRow(node, constraints, theme, runtime)
            is UiNode.Scroll -> measureScroll(node, constraints, theme, runtime)
            is UiNode.Spacer -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 0f, constraints)
                    height = resolveHeight(m, 0f)
                }
            }
            is UiNode.Text -> measureText(node, constraints, theme)
            is UiNode.Button -> measureButton(node, constraints, theme)
            is UiNode.IconButton -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    val size = style.iconButtonSize
                    width = m.widthDp ?: if (m.fillMaxWidth) constraints.maxWidth else size
                    height = resolveHeight(m, size)
                }
            }
            is UiNode.TextField -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 260f, constraints)
                    height = resolveHeight(m, style.fieldHeight)
                }
            }
            is UiNode.Checkbox -> measureToggleRow(node.modifier, node.label, constraints, theme, style.checkboxSize) { LayoutBox(node) }
            is UiNode.Switch -> measureToggleRow(node.modifier, node.label, constraints, theme, style.switchWidth) { LayoutBox(node) }
            is UiNode.Slider -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 200f, constraints)
                    height = resolveHeight(m, style.sliderHeight)
                }
            }
            is UiNode.Chip -> {
                val m = node.modifier
                val textSize = style.fontSizeBody
                val labelWidth = UiTextMetrics.measure(node.label, textSize, style.weightMedium, 0f).width
                LayoutBox(node).apply {
                    width = resolveWidth(m, labelWidth + style.space24 + m.paddingStart + m.paddingEnd, constraints)
                    height = resolveHeight(m, style.chipHeight)
                }
            }
            is UiNode.Badge -> {
                val m = node.modifier
                val labelWidth = UiTextMetrics.measure(node.label, style.fontSizeCaption, style.weightMedium, 0f).width
                LayoutBox(node).apply {
                    width = resolveWidth(m, labelWidth + style.space20 + m.paddingStart + m.paddingEnd, constraints)
                    height = resolveHeight(m, style.badgeHeight)
                }
            }
            is UiNode.ListItem -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(if (m.widthDp == null) m.copy(fillMaxWidth = true) else m, constraints.maxWidth, constraints)
                    height = resolveHeight(m, style.listItemHeight)
                }
            }
            is UiNode.Progress -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m, 200f, constraints)
                    height = resolveHeight(m, style.progressHeight)
                }
            }
            is UiNode.Divider -> {
                val m = node.modifier
                LayoutBox(node).apply {
                    width = resolveWidth(m.copy(fillMaxWidth = m.widthDp == null), constraints.maxWidth, constraints)
                    height = resolveHeight(m, 1f)
                }
            }
        }
    }

    private fun resolveWidth(modifier: Modifier, wrapWidth: Float, constraints: LayoutConstraints): Float {
        val fixed = modifier.widthDp
        return when {
            fixed != null -> min(fixed, constraints.maxWidth)
            modifier.fillMaxWidth -> constraints.maxWidth
            else -> max(wrapWidth, constraints.minWidth).coerceAtMost(constraints.maxWidth)
        }
    }

    private fun resolveHeight(modifier: Modifier, wrapHeight: Float): Float {
        val fixed = modifier.heightDp
        var h = fixed ?: wrapHeight
        val minHeight = modifier.minHeight
        if (minHeight != null && h < minHeight) h = minHeight
        return h
    }

    private fun measureColumn(
        node: UiNode,
        children: List<UiNode>,
        spacing: Float,
        innerPadding: Float,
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
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        var y = padTop
        var maxChildW = 0f
        for ((index, child) in children.withIndex()) {
            val cb = measure(child, LayoutConstraints(childMaxW, Float.MAX_VALUE), theme, runtime)
            cb.x = padStart
            cb.y = y
            box.children += cb
            y += cb.height
            if (index != children.lastIndex) y += spacing
            maxChildW = max(maxChildW, cb.width)
        }
        box.width = resolveWidth(modifier, maxChildW + padH, constraints)
        box.height = resolveHeight(modifier, y + padBottom)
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
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val spacingTotal = node.spacing * max(0, node.children.size - 1)
        val weightSum = node.children.sumOf { it.modifier.weight.toDouble().takeIf { w -> w > 0.0 } ?: 0.0 }.toFloat()
        val measured = arrayOfNulls<LayoutBox>(node.children.size)
        var fixedWidth = 0f
        for ((i, child) in node.children.withIndex()) {
            if (child.modifier.weight <= 0f) {
                val cb = measure(child, LayoutConstraints(childMaxW, Float.MAX_VALUE), theme, runtime)
                measured[i] = cb
                fixedWidth += cb.width
            }
        }
        val remaining = max(0f, childMaxW - fixedWidth - spacingTotal)
        for ((i, child) in node.children.withIndex()) {
            if (child.modifier.weight > 0f) {
                val share = if (weightSum > 0f) remaining * (child.modifier.weight / weightSum) else 0f
                val cb = measure(child, LayoutConstraints(share, Float.MAX_VALUE, minWidth = share), theme, runtime)
                if (cb.width < share) cb.width = share
                measured[i] = cb
            }
        }
        var x = padStart
        var maxH = 0f
        for ((i, _) in node.children.withIndex()) {
            val cb = measured[i] ?: continue
            cb.x = x
            x += cb.width
            if (i != node.children.lastIndex) x += node.spacing
            maxH = max(maxH, cb.height)
        }
        for (i in node.children.indices) {
            val cb = measured[i] ?: continue
            cb.y = if (node.verticalCenter) padTop + (maxH - cb.height) / 2f else padTop
            box.children += cb
        }
        box.width = resolveWidth(modifier, x + padEnd, constraints)
        box.height = resolveHeight(modifier, maxH + padTop + padBottom)
        return box
    }

    private fun measureBox(node: UiNode.Box, constraints: LayoutConstraints, theme: VrcTheme, runtime: UiRuntime): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val childMaxW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        var maxChildW = 0f
        var maxChildH = 0f
        for (child in node.children) {
            val cb = measure(child, LayoutConstraints(childMaxW, Float.MAX_VALUE), theme, runtime)
            cb.x = modifier.paddingStart
            cb.y = modifier.paddingTop
            box.children += cb
            maxChildW = max(maxChildW, cb.width)
            maxChildH = max(maxChildH, cb.height)
        }
        box.width = resolveWidth(modifier, maxChildW + padH, constraints)
        box.height = resolveHeight(modifier, maxChildH + padV)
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
        box.height = resolveHeight(modifier, wrapH)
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
        val outerH = resolveHeight(modifier, min(contentH + padV, constraints.maxHeight).let { max(it, 0f) })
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
        box.width = resolveWidth(modifier, maxChildW + padH, constraints)
        box.height = outerH
        return box
    }

    private fun measureText(node: UiNode.Text, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val box = LayoutBox(node)
        val padH = modifier.paddingStart + modifier.paddingEnd
        val padV = modifier.paddingTop + modifier.paddingBottom
        val outerW = modifier.widthDp ?: if (modifier.fillMaxWidth) constraints.maxWidth else null
        val availW = max(0f, (outerW ?: constraints.maxWidth) - padH)
        val fontSize = node.fontSize ?: theme.style.fontSizeBody
        val result = UiTextMetrics.measure(node.text, fontSize, node.weight, if (node.singleLine) 0f else availW)
        box.textMaxWidth = if (node.singleLine) 0f else availW
        box.width = resolveWidth(modifier, result.width + padH, constraints)
        box.height = resolveHeight(modifier, result.height + padV)
        return box
    }

    private fun measureButton(node: UiNode.Button, constraints: LayoutConstraints, theme: VrcTheme): LayoutBox {
        val modifier = node.modifier
        val style = theme.style
        val labelWidth = UiTextMetrics.measure(node.label, style.fontSizeLabel, style.weightMedium, 0f).width
        val box = LayoutBox(node)
        val padH = style.space24 + modifier.paddingStart + modifier.paddingEnd
        box.width = resolveWidth(modifier, labelWidth + padH, constraints)
        box.height = resolveHeight(modifier, style.buttonHeight)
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
        box.height = resolveHeight(modifier, maxOf(32f, style.minRayTarget))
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
