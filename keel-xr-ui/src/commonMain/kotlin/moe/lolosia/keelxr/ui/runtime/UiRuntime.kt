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

    // 默认 16:9 逻辑窗口（1280×720dp）；窗口系统与预览统一按 16:9 默认
    var viewportWidth: Float = 1280f
        private set
    var viewportHeight: Float = 720f
        private set

    var hoveredId: String? = null
    var pressedId: String? = null
    var focusedId: String? = null

    var revision: Int = 0
        private set

    /** 覆盖整个 surface 的底色；null 跟随主题 canvas，透明色用于透出 VR 场景。 */
    private var backgroundOverride: UiColor? = null
    private var activeSliderId: String? = null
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
        fun walk(box: LayoutBox) {
            if (!box.containsPoint(x, y)) return
            val id = interactiveId(box.node)
            if (id != null) {
                best = HitTarget(id, box.node, box.x, box.y, box.width, box.height)
            }
            for (child in box.children.asReversed()) walk(child)
        }
        walk(root)
        return best
    }

    fun onPointerMove(x: Float, y: Float): Boolean {
        val hit = hitTest(x, y)
        var changed = false
        val nextHover = hit?.id
        if (nextHover != hoveredId) {
            hoveredId = nextHover
            changed = true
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
                focusedId = hit.id
                invalidate()
                return true
            }
            is UiNode.Button, is UiNode.IconButton, is UiNode.Chip,
            is UiNode.Checkbox, is UiNode.Switch, is UiNode.ListItem -> {
                pressedId = hit.id
                invalidate()
                return true
            }
            else -> return false
        }
    }

    fun onPointerUp(x: Float, y: Float, button: Int = 0): Boolean {
        if (activeSliderId != null) {
            activeSliderId = null
            return false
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
                else -> Unit
            }
        }
        invalidate()
        return true
    }

    fun onWheel(x: Float, y: Float, delta: Float): Boolean {
        val root = layoutRoot()
        var target: LayoutBox? = null
        fun walk(box: LayoutBox) {
            if (!box.containsPoint(x, y)) return
            if (box.node is UiNode.Scroll) target = box
            for (child in box.children) walk(child)
        }
        walk(root)
        val scroll = target ?: return false
        val maxScroll = max(0f, scroll.contentHeight - max(1f, scroll.height))
        val current = scrollOffsets[scroll.node.key] ?: 0f
        val next = (current + delta * 48f).coerceIn(0f, maxScroll)
        if (next == current) return false
        scrollOffsets[scroll.node.key] = next
        invalidate()
        return true
    }

    /** 当前是否有可编辑输入框持有焦点（供插件按需显示/隐藏系统虚拟键盘）。 */
    fun isTextInputFocused(): Boolean {
        val id = focusedId ?: return false
        val node = findInteractive(id)?.node as? UiNode.TextField ?: return false
        return node.enabled
    }

    fun onKeyChar(codePoint: Int): Boolean {
        val node = focusedTextField() ?: return false
        if (!node.enabled || codePoint <= 0) return false
        val text = if (codePoint in 1..0xFFFF) codePoint.toChar().toString() else return false
        node.onChange?.invoke(node.value + text)
        invalidate()
        return true
    }

    fun onKeyBackspace(): Boolean {
        val node = focusedTextField() ?: return false
        if (!node.enabled || node.value.isEmpty()) return false
        node.onChange?.invoke(node.value.dropLast(1))
        invalidate()
        return true
    }

    /** Enter：提交输入框内容并释放焦点（同时收起虚拟键盘）。 */
    fun onKeyEnter(): Boolean {
        val node = focusedTextField() ?: return false
        if (!node.enabled) return false
        node.onSubmit?.invoke(node.value)
        focusedId = null
        invalidate()
        return true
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

    private fun focusedTextField(): UiNode.TextField? {
        val id = focusedId ?: return null
        return findInteractive(id)?.node as? UiNode.TextField
    }

    /** 供页面/预览在重建后读取最新交互节点。 */
    fun findInteractive(id: String): HitTarget? {
        val root = layoutRoot()
        var found: HitTarget? = null
        fun walk(box: LayoutBox) {
            if (interactiveId(box.node) == id && found == null) {
                found = HitTarget(id, box.node, box.x, box.y, box.width, box.height)
            }
            for (child in box.children) walk(child)
        }
        walk(root)
        return found
    }

    private fun rebuild() {
        val scope = UiScope()
        screen.build(scope, this)
        val rootNode: UiNode = if (scope.children.size == 1) {
            scope.children[0]
        } else {
            UiNode.Column(Modifier(), scope.children.toList(), 0f)
        }
        val layout = LayoutEngine.layout(rootNode, viewportWidth, viewportHeight, theme, this)
        builtRoot = layout
        builtList = UiPainter.paint(layout, theme, this)
        dirty = false
        revision += 1
    }

    private fun interactiveId(node: UiNode): String? = when (node) {
        is UiNode.Button -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.IconButton -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.TextField -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.Checkbox -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.Switch -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.Slider -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.Chip -> node.id.takeIf { it.isNotEmpty() && node.enabled }
        is UiNode.ListItem -> node.id.takeIf { it.isNotEmpty() }
        else -> null
    }
}
