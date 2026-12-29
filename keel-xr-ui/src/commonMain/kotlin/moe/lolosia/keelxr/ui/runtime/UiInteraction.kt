package moe.lolosia.keelxr.ui.runtime

/** 交互节点判定与内部子命中区域 id 约定；运行时、绘制器与 lint 共用同一套规则。 */
object UiInteraction {

    /** 节点级交互 id；返回 null 表示不作为整块命中目标（可能通过 [LayoutBox.slots] 命中子项）。 */
    fun interactiveId(node: UiNode): String? {
        val widgetId = when (node) {
            is UiNode.Button -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.IconButton -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.TextField -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.Checkbox -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.Switch -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.Slider -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.Chip -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.ListItem -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.Dropdown -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            is UiNode.DatePicker -> node.id.takeIf { it.isNotEmpty() && node.enabled }
            else -> null
        }
        if (widgetId != null) return widgetId
        val modifier = node.modifier
        if (modifier.clickableId != null && modifier.clickableEnabled) return modifier.clickableId
        if (node is UiNode.Text && (node.onClick != null || node.tooltip.isNotEmpty()) && node.key.isNotEmpty()) {
            return node.key
        }
        return null
    }

    /** 节点点击回调；悬停/按下/焦点状态由 id 驱动。 */
    fun clickHandler(node: UiNode): (() -> Unit)? = when (node) {
        is UiNode.Button -> node.onClick
        is UiNode.IconButton -> node.onClick
        is UiNode.Chip -> node.onClick
        is UiNode.ListItem -> node.onClick
        is UiNode.Text -> if (node.modifier.clickableId != null) node.modifier.onClick else node.onClick
        else -> node.modifier.onClick
    }

    fun tooltip(node: UiNode): String? = (node as? UiNode.Text)?.tooltip?.takeIf { it.isNotEmpty() }

    fun partSlotId(nodeId: String, part: String): String = "$nodeId#$part"

    fun tabSlotId(nodeId: String, itemId: String): String = partSlotId(nodeId, "tab.$itemId")

    fun segmentSlotId(nodeId: String, itemId: String): String = partSlotId(nodeId, "seg.$itemId")

    fun navSlotId(nodeId: String, itemId: String): String = partSlotId(nodeId, "nav.$itemId")

    fun ratingSlotId(nodeId: String, starIndex: Int): String = partSlotId(nodeId, "star.$starIndex")

    fun revealSlotId(node: UiNode.TextField): String = partSlotId(node.id, "reveal")

    fun snackbarActionSlotId(node: UiNode.Snackbar): String =
        partSlotId(node.key.ifEmpty { "snackbar" }, "action")

    fun dialogConfirmSlotId(node: UiNode.AlertDialog): String = partSlotId(node.id, "confirm")

    fun dialogCancelSlotId(node: UiNode.AlertDialog): String = partSlotId(node.id, "cancel")

    fun dialogScrimSlotId(node: UiNode.AlertDialog): String = partSlotId(node.id, "scrim")

    /** lint 用：节点是否具备交互目标（含内部子槽）。 */
    fun isInteractive(node: UiNode): Boolean = when (node) {
        is UiNode.Tabs -> node.enabled && node.items.isNotEmpty()
        is UiNode.SegmentedControl -> node.enabled && node.options.isNotEmpty()
        is UiNode.NavigationRail -> node.enabled && node.items.isNotEmpty()
        is UiNode.Rating -> !node.readOnly && node.enabled && node.max > 0
        is UiNode.Snackbar -> node.actionText.isNotEmpty() && node.onAction != null
        is UiNode.AlertDialog -> true
        is UiNode.Dropdown -> node.enabled && node.options.isNotEmpty()
        is UiNode.DatePicker -> node.enabled && node.onChange != null
        else -> interactiveId(node) != null
    }
}
