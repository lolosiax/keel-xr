package moe.lolosia.keelxr.ui.runtime

import moe.lolosia.keelxr.ui.theme.VrcTheme

/** 最小布局 lint：视口溢出、零尺寸、交互目标过小、单行文本按启发式超宽。 */
object UiLint {

    fun check(root: LayoutBox, viewportWidth: Float, viewportHeight: Float, theme: VrcTheme): List<String> {
        val issues = mutableListOf<String>()
        val minTarget = theme.style.minRayTarget
        fun walk(box: LayoutBox, scrollDepth: Int) {
            val node = box.node
            val label = describe(node)
            val insideScroll = scrollDepth > 0
            if (!insideScroll && (box.x + box.width > viewportWidth + 1f || box.y + box.height > viewportHeight + 1f)) {
                issues += "超出视口：$label (${box.x.toInt()},${box.y.toInt()},${box.width.toInt()},${box.height.toInt()})"
            }
            if (box.width <= 0f || box.height <= 0f) {
                if (node !is UiNode.Spacer && node !is UiNode.Divider) {
                    issues += "零尺寸节点：$label"
                }
            }
            if (isInteractive(node) && (box.width < minTarget || box.height < minTarget)) {
                issues += "交互目标过小：$label (${box.width.toInt()}x${box.height.toInt()} < $minTarget)"
            }
            if (node is UiNode.Text && node.text.isNotEmpty() && node.singleLine) {
                val fontSize = node.fontSize ?: theme.style.fontSizeBody
                val available = box.width - node.modifier.paddingStart - node.modifier.paddingEnd
                val ideal = UiTextMetrics.measure(node.text, fontSize, node.weight, 0f).width
                if (available > 0f && ideal > available + 2f) {
                    issues += "单行文本超宽：$label"
                }
            }
            val nextDepth = if (node is UiNode.Scroll) scrollDepth + 1 else scrollDepth
            for (child in box.children) walk(child, nextDepth)
        }
        walk(root, 0)
        return issues.distinct()
    }

    private fun isInteractive(node: UiNode): Boolean = when (node) {
        is UiNode.Button, is UiNode.IconButton, is UiNode.TextField, is UiNode.Checkbox,
        is UiNode.Switch, is UiNode.Slider, is UiNode.Chip, is UiNode.ListItem -> node.key.isNotEmpty()
        else -> false
    }

    private fun describe(node: UiNode): String {
        val kind = when (node) {
            is UiNode.Column -> "Column"
            is UiNode.Row -> "Row"
            is UiNode.Box -> "Box"
            is UiNode.FlowRow -> "FlowRow"
            is UiNode.Scroll -> "Scroll"
            is UiNode.Spacer -> "Spacer"
            is UiNode.Text -> "Text"
            is UiNode.Button -> "Button"
            is UiNode.IconButton -> "IconButton"
            is UiNode.TextField -> "TextField"
            is UiNode.Checkbox -> "Checkbox"
            is UiNode.Switch -> "Switch"
            is UiNode.Slider -> "Slider"
            is UiNode.Chip -> "Chip"
            is UiNode.Badge -> "Badge"
            is UiNode.Card -> "Card"
            is UiNode.ListItem -> "ListItem"
            is UiNode.Progress -> "Progress"
            is UiNode.Divider -> "Divider"
        }
        val extra = when (node) {
            is UiNode.Text -> ":${node.text.take(16)}"
            is UiNode.Button -> ":${node.label}"
            is UiNode.Chip -> ":${node.label}"
            is UiNode.ListItem -> ":${node.title}"
            is UiNode.TextField -> ":${node.placeholder}"
            is UiNode.Badge -> ":${node.label}"
            else -> ""
        }
        return kind + (if (node.key.isNotEmpty()) "[${node.key}]" else "") + extra
    }
}
