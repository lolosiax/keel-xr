package moe.lolosia.keelxr.ui.runtime

import kotlin.math.max
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * UI 运行时：持有状态与交互焦点，按需重建节点树/布局/DisplayList。
 *
 * 线程约定：只在单一线程（插件 IO 协程或预览主线程）使用；与原生渲染线程通过提交字节交互。
 */
class UiRuntime(initialTheme: VrcTheme, initialScreen: UiScreen) {

    var theme: VrcTheme = initialTheme
        private set
    var screen: UiScreen = initialScreen
        private set

    val state: UiStateHolder = UiStateHolder()
    val scrollOffsets: MutableMap<String, Float> = mutableMapOf()
    internal val imageCache: UiImageCache = UiImageCache()

    /** 清空图片解码缓存并请求重绘（页面切换大图集或外部图片源变更后可调用）。 */
    fun clearImageCache() {
        imageCache.clear()
        invalidate()
    }

    // 默认 16:9 逻辑窗口（1280×720dp）；窗口系统与预览统一按 16:9 默认
    var viewportWidth: Float = 1280f
        private set
    var viewportHeight: Float = 720f
        private set

    var hoveredId: String? = null
    var pressedId: String? = null
    var focusedId: String? = null

    /** 不确定进度/Spinner 的动画相位 [0,1)；宿主可按帧调用 [tick]。 */
    var animationPhase: Float = 0f
        private set

    /** 当前指针悬停的 Scroll key，用于滚动条高亮。 */
    var hoveredScrollKey: String? = null

    var revision: Int = 0
        private set

    /** 覆盖整个 surface 的底色；null 跟随主题 canvas，透明色用于透出 VR 场景。 */
    private var backgroundOverride: UiColor? = null
    private var activeSliderId: String? = null
    private val revealedPasswords = mutableSetOf<String>()
    private var draggingScrollKey: String? = null
    private var dragStartY: Float = 0f
    private var dragStartOffset: Float = 0f
    private var activeDialogs: List<UiNode.AlertDialog> = emptyList()
    private var builtRoot: LayoutBox? = null
    private var builtList: DisplayList? = null
    private var dirty: Boolean = true

    val sizeClass: SizeClass
        get() = when {
            viewportWidth < 600f -> SizeClass.Compact
            viewportWidth < 900f -> SizeClass.Medium
            else -> SizeClass.Expanded
        }

    fun resize(width: Float, height: Float) {
        if (width == viewportWidth && height == viewportHeight) return
        viewportWidth = width
        viewportHeight = height
        dirty = true
    }

    fun setTheme(colors: VrcColorScheme) {
        theme = VrcTheme(colors, theme.style)
        dirty = true
    }

    fun setBackgroundOverride(color: UiColor?) {
        if (backgroundOverride == color) return
        backgroundOverride = color
        dirty = true
    }

    fun effectiveBackground(): UiColor = backgroundOverride ?: theme.colors.canvas

    fun setScreen(value: UiScreen) {
        screen = value
        dirty = true
    }

    fun invalidate() {
        dirty = true
    }

    /** 推进不确定进度/Spinner 的相位并请求重绘；返回是否发生变化。 */
    fun tick(deltaMs: Long): Boolean {
        if (deltaMs <= 0L) return false
        animationPhase = ((animationPhase + deltaMs * 0.001f) % 1f + 1f) % 1f
        invalidate()
        return true
    }

    fun setAnimationPhase(phase: Float) {
        val normalized = ((phase % 1f) + 1f) % 1f
        if (normalized == animationPhase) return
        animationPhase = normalized
        invalidate()
    }

    fun isPasswordRevealed(id: String): Boolean = id in revealedPasswords

    fun togglePasswordReveal(id: String) {
        if (!revealedPasswords.add(id)) revealedPasswords.remove(id)
        invalidate()
    }

    fun layoutRoot(): LayoutBox {
        if (dirty || builtRoot == null) rebuild()
        return builtRoot as LayoutBox
    }

    fun displayList(): DisplayList {
        if (dirty || builtList == null) rebuild()
        return builtList as DisplayList
    }

    fun hitTest(x: Float, y: Float): HitTarget? {
        val root = layoutRoot()
        var best: HitTarget? = null
        fun walk(box: LayoutBox): Boolean {
            if (!box.containsPoint(x, y)) return false
            val node = box.node
            val slot = box.slots.firstOrNull { it.contains(x - box.x, y - box.y) }
            if (slot != null) {
                best = HitTarget(slot.id, node, box.x + slot.x, box.y + slot.y, slot.width, slot.height)
                return true
            }
            val id = UiInteraction.interactiveId(node)
            if (id != null) {
                best = HitTarget(id, node, box.x, box.y, box.width, box.height)
            }
            for (child in box.children.asReversed()) {
                if (walk(child)) return true
            }
            return false
        }
        walk(root)
        return best
    }

    fun onPointerMove(x: Float, y: Float): Boolean {
        var changed = false
        val hit = hitTest(x, y)
        val nextHover = hit?.id
        if (nextHover != hoveredId) {
            hoveredId = nextHover
            changed = true
        }
        val hoverScroll = findScrollAt(x, y)?.node?.key
        if (hoverScroll != hoveredScrollKey) {
            hoveredScrollKey = hoverScroll
            changed = true
        }
        val dragKey = draggingScrollKey
        if (dragKey != null) {
            val scrollBox = findScrollByKey(dragKey)
            if (scrollBox != null) {
                val next = (dragStartOffset + (dragStartY - y)).coerceIn(0f, scrollBox.maxScroll)
                if (next != (scrollOffsets[dragKey] ?: 0f)) {
                    scrollOffsets[dragKey] = next
                    changed = true
                }
            }
        }
        val sliderId = activeSliderId
        if (sliderId != null) {
            val target = findInteractive(sliderId)
            val node = target?.node
            if (target != null && node is UiNode.Slider) {
                val value = ((x - target.x) / max(1f, target.width)).coerceIn(0f, 1f)
                node.onChange?.invoke(value)
                changed = true
            }
        }
        if (changed) invalidate()
        return changed
    }

    fun onPointerDown(x: Float, y: Float, button: Int = 0): Boolean {
        val hit = hitTest(x, y)
        if (hit == null) {
            val scroll = findScrollAt(x, y)
            if (scroll != null && scroll.maxScroll > 0.5f) {
                draggingScrollKey = scroll.node.key
                dragStartY = y
                dragStartOffset = scroll.scrollOffset
                hoveredScrollKey = scroll.node.key
                if (focusedId != null) focusedId = null
                invalidate()
                return true
            }
            if (focusedId != null) {
                focusedId = null
                invalidate()
                return true
            }
            return false
        }
        hoveredId = hit.id
        when (val node = hit.node) {
            is UiNode.Slider -> {
                activeSliderId = hit.id
                val value = ((x - hit.x) / max(1f, hit.width)).coerceIn(0f, 1f)
                node.onChange?.invoke(value)
                invalidate()
                return true
            }
            is UiNode.TextField -> {
                if (hit.id == UiInteraction.revealSlotId(node)) {
                    pressedId = hit.id
                    invalidate()
                    return true
                }
                focusedId = hit.id
                invalidate()
                return true
            }
            is UiNode.AlertDialog, is UiNode.Tabs, is UiNode.SegmentedControl,
            is UiNode.NavigationRail, is UiNode.Rating, is UiNode.Snackbar -> {
                pressedId = hit.id
                invalidate()
                return true
            }
            is UiNode.Button, is UiNode.IconButton, is UiNode.Chip,
            is UiNode.Checkbox, is UiNode.Switch, is UiNode.ListItem -> {
                pressedId = hit.id
                invalidate()
                return true
            }
            else -> {
                val stateId = UiInteraction.interactiveId(node)
                if (stateId == null) return false
                pressedId = hit.id
                if (UiInteraction.clickHandler(node) != null) focusedId = hit.id
                invalidate()
                return true
            }
        }
    }

    fun onPointerUp(x: Float, y: Float, button: Int = 0): Boolean {
        if (activeSliderId != null) {
            activeSliderId = null
            return false
        }
        if (draggingScrollKey != null) {
            draggingScrollKey = null
            return true
        }
        val pressed = pressedId ?: return false
        val hit = hitTest(x, y)
        pressedId = null
        if (hit != null && hit.id == pressed) {
            when (val node = hit.node) {
                is UiNode.Button -> node.onClick?.invoke()
                is UiNode.IconButton -> node.onClick?.invoke()
                is UiNode.Chip -> node.onClick?.invoke()
                is UiNode.Checkbox -> node.onChange?.invoke(!node.checked)
                is UiNode.Switch -> node.onChange?.invoke(!node.checked)
                is UiNode.ListItem -> node.onClick?.invoke()
                is UiNode.Text -> UiInteraction.clickHandler(node)?.invoke()
                is UiNode.TextField -> {
                    if (hit.id == UiInteraction.revealSlotId(node)) {
                        togglePasswordReveal(node.id)
                    }
                }
                is UiNode.Tabs -> {
                    node.items.firstOrNull { UiInteraction.tabSlotId(node.id, it.id) == hit.id }
                        ?.let { node.onSelect?.invoke(it.id) }
                }
                is UiNode.SegmentedControl -> {
                    node.options.firstOrNull { UiInteraction.segmentSlotId(node.id, it.id) == hit.id }
                        ?.let { node.onSelect?.invoke(it.id) }
                }
                is UiNode.NavigationRail -> {
                    node.items.firstOrNull { UiInteraction.navSlotId(node.id, it.id) == hit.id }
                        ?.let { node.onSelect?.invoke(it.id) }
                }
                is UiNode.Rating -> {
                    val count = node.max.coerceIn(1, 10)
                    val index = (count - 1 downTo 0).firstOrNull { UiInteraction.ratingSlotId(node.id, it) == hit.id }
                    if (index != null) node.onChange?.invoke(index + 1)
                }
                is UiNode.Snackbar -> {
                    if (hit.id == UiInteraction.snackbarActionSlotId(node)) node.onAction?.invoke()
                }
                is UiNode.AlertDialog -> {
                    when (hit.id) {
                        UiInteraction.dialogConfirmSlotId(node) -> node.onConfirm?.invoke()
                        UiInteraction.dialogCancelSlotId(node) -> node.onCancel?.invoke()
                        UiInteraction.dialogScrimSlotId(node) -> if (node.dismissOnScrim) node.onCancel?.invoke()
                    }
                }
                else -> UiInteraction.clickHandler(node)?.invoke()
            }
        }
        invalidate()
        return true
    }

    fun onWheel(x: Float, y: Float, delta: Float): Boolean {
        if (hasActiveDialog()) return false
        val scroll = findScrollAt(x, y) ?: return false
        val maxScroll = scroll.maxScroll
        val current = scrollOffsets[scroll.node.key] ?: scroll.scrollOffset
        val next = (current + delta * 48f).coerceIn(0f, maxScroll)
        if (next == current) return false
        scrollOffsets[scroll.node.key] = next
        hoveredScrollKey = scroll.node.key
        invalidate()
        return true
    }

    /** 当前是否有可编辑输入框持有焦点（供插件按需显示/隐藏系统虚拟键盘）。 */
    fun isTextInputFocused(): Boolean {
        if (hasActiveDialog()) return false
        val id = focusedId ?: return false
        val node = findInteractive(id)?.node as? UiNode.TextField ?: return false
        return node.enabled
    }

    fun onKeyChar(codePoint: Int): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || codePoint <= 0) return false
        val text = if (codePoint in 1..0xFFFF) codePoint.toChar().toString() else return false
        if (text == "\n" || text == "\r") {
            if (!node.multiline) return false
            return appendFieldText(node, "\n")
        }
        if (!acceptsFieldChar(node, text[0])) return false
        return appendFieldText(node, text)
    }

    fun onKeyBackspace(): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || node.value.isEmpty()) return false
        node.onChange?.invoke(node.value.dropLast(1))
        invalidate()
        return true
    }

    /** Enter：单行输入框提交并释放焦点；多行输入框插入换行；无输入焦点时激活当前焦点交互节点。 */
    fun onKeyEnter(): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField()
        if (node != null) {
            if (!node.enabled) return false
            if (node.multiline) {
                return appendFieldText(node, "\n")
            }
            node.onSubmit?.invoke(node.value)
            focusedId = null
            invalidate()
            return true
        }
        val focusId = focusedId ?: return false
        val target = findInteractive(focusId) ?: return false
        val n = target.node
        if (n is UiNode.TextField) return false
        val handler = UiInteraction.clickHandler(n)
        when {
            n is UiNode.Checkbox -> n.onChange?.invoke(!n.checked)
            n is UiNode.Switch -> n.onChange?.invoke(!n.checked)
            handler != null -> handler.invoke()
            else -> return false
        }
        invalidate()
        return true
    }

    /** Esc：优先取消当前 AlertDialog（onCancel），否则清除焦点。 */
    fun onKeyEscape(): Boolean {
        if (dirty) layoutRoot()
        val dialog = activeDialogs.lastOrNull()
        if (dialog != null) {
            val cancel = dialog.onCancel
            if (cancel != null) {
                cancel.invoke()
                invalidate()
                return true
            }
            return false
        }
        if (focusedId != null) {
            focusedId = null
            invalidate()
            return true
        }
        return false
    }

    /** 系统键盘被关闭：TextInput 失去焦点但保留已输入内容。 */
    fun onKeyClose(): Boolean {
        if (focusedTextField() == null) return false
        focusedId = null
        invalidate()
        return true
    }

    /** 清除文本输入焦点（切换激活窗口/退出操作模式时由窗口宿主调用）。 */
    fun clearFocus() {
        if (focusedId == null) return
        focusedId = null
        invalidate()
    }

    /** 读取激活对话框前按需刷新布局，避免页面刚设置状态后按键读到陈旧快照。 */
    private fun hasActiveDialog(): Boolean {
        if (dirty) layoutRoot()
        return activeDialogs.isNotEmpty()
    }

    private fun focusedTextField(): UiNode.TextField? {
        val id = focusedId ?: return null
        return findInteractive(id)?.node as? UiNode.TextField
    }

    private fun acceptsFieldChar(node: UiNode.TextField, ch: Char): Boolean {
        if (node.numericOnly) return ch in '0'..'9'
        return when (node.keyboardType) {
            KeyboardType.Numeric -> ch.isDigit() || ch == '.' || ch == '-'
            else -> true
        }
    }

    private fun appendFieldText(node: UiNode.TextField, text: String): Boolean {
        val next = node.value + text
        if (node.maxLength > 0 && next.length > node.maxLength) return false
        node.onChange?.invoke(next)
        invalidate()
        return true
    }

    private fun findScrollAt(x: Float, y: Float): LayoutBox? {
        val root = layoutRoot()
        var target: LayoutBox? = null
        fun walk(box: LayoutBox) {
            if (!box.containsPoint(x, y)) return
            if (box.node is UiNode.Scroll) target = box
            for (child in box.children) walk(child)
        }
        walk(root)
        return target
    }

    private fun findScrollByKey(key: String): LayoutBox? {
        val root = builtRoot ?: return null
        var found: LayoutBox? = null
        fun walk(box: LayoutBox) {
            if (found != null) return
            if (box.node is UiNode.Scroll && box.node.key == key) {
                found = box
                return
            }
            for (child in box.children) walk(child)
        }
        walk(root)
        return found
    }

    /** 供页面/预览在重建后读取最新交互节点（含内部子命中槽）。 */
    fun findInteractive(id: String): HitTarget? {
        val root = layoutRoot()
        var found: HitTarget? = null
        fun walk(box: LayoutBox) {
            if (found != null) return
            val node = box.node
            if (UiInteraction.interactiveId(node) == id) {
                found = HitTarget(id, node, box.x, box.y, box.width, box.height)
                return
            }
            val slot = box.slots.firstOrNull { it.id == id }
            if (slot != null) {
                found = HitTarget(id, node, box.x + slot.x, box.y + slot.y, slot.width, slot.height)
                return
            }
            for (child in box.children) walk(child)
        }
        walk(root)
        return found
    }

    private fun rebuild() {
        val scope = UiScope()
        screen.build(scope, this)
        val dialogs = mutableListOf<UiNode.AlertDialog>()
        val stripped = scope.children.toList().mapNotNull { stripDialogs(it, dialogs) }
        activeDialogs = dialogs
        val contentRoot: UiNode = when {
            stripped.isEmpty() -> UiNode.Spacer(Modifier())
            stripped.size == 1 -> stripped[0]
            else -> UiNode.Column(Modifier(), stripped, 0f)
        }
        val rootNode: UiNode = if (dialogs.isEmpty()) {
            contentRoot
        } else {
            UiNode.Box(
                modifier = Modifier().width(max(1f, viewportWidth)).height(max(1f, viewportHeight)),
                children = listOf(contentRoot) + dialogs,
                key = "__overlay_root__",
            )
        }
        val layout = LayoutEngine.layout(rootNode, viewportWidth, viewportHeight, theme, this)
        builtRoot = layout
        builtList = UiPainter.paint(layout, theme, this)
        dirty = false
        revision += 1
    }

    /** 把任意层级中的 AlertDialog 提升为根覆盖层并返回去除后的节点；返回 null 表示该节点被移出布局流。 */
    private fun stripDialogs(node: UiNode, dialogs: MutableList<UiNode.AlertDialog>): UiNode? = when (node) {
        is UiNode.AlertDialog -> {
            dialogs += node
            null
        }
        is UiNode.Column -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        is UiNode.Card -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        is UiNode.Row -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        is UiNode.Box -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        is UiNode.FlowRow -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        is UiNode.Scroll -> node.copy(children = node.children.mapNotNull { stripDialogs(it, dialogs) })
        else -> node
    }
}
