package moe.lolosia.keelxr.ui.runtime

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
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

    /** 多指针按下状态（pointer → 按下目标 id）；同一表面可同时按住两个按钮，松开一只指针不影响另一只。 */
    private val pointerPresses: MutableMap<Int, String> = mutableMapOf()
    private val pointerHover: MutableMap<Int, String?> = mutableMapOf()

    /** 当前聚焦输入框的光标位置（UTF-16 code unit，0..value.length）；组合串不写入 value。 */
    var caretIndex: Int = 0
        private set

    /** 当前聚焦输入框的系统输入法组合串（预编辑），由宿主/测试层写入，提交时才进入 value。 */
    var compositionText: String = ""
        private set
    var compositionCursor: Int = 0
        private set

    /** 多行输入框当前顶部可见视觉行（绘制器与光标命中共享）。 */
    internal val multilineTopLines: MutableMap<String, Int> = mutableMapOf()

    /** 当前是否处于输入法组合态。 */
    val isComposing: Boolean get() = compositionText.isNotEmpty()

    /** 不确定进度/Spinner 的动画相位 [0,1)；宿主可按帧调用 [tick]。 */
    var animationPhase: Float = 0f
        private set

    /** 当前指针悬停的 Scroll key，用于滚动条高亮。 */
    var hoveredScrollKey: String? = null

    /** 当前展开的下拉选择框 / 日期选择框 id；覆盖层由运行时在重建时生成，页面无需持有。 */
    var openDropdownId: String? = null
        private set
    var openDatePickerId: String? = null
        private set
    private var calendarYear: Int = 2026
    private var calendarMonth: Int = 1

    var revision: Int = 0
        private set

    /** 覆盖整个 surface 的底色；null 跟随主题 canvas，透明色用于透出 VR 场景。 */
    private var backgroundOverride: UiColor? = null
    private var activeSliderId: String? = null
    private var activeSliderPointer: Int? = null
    private val revealedPasswords = mutableSetOf<String>()
    private var draggingScrollKey: String? = null
    private var scrollDragPointer: Int? = null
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

    /** 打开下拉选择框（覆盖层由重建生成）；同时收起日期选择器并释放文本输入焦点。 */
    private fun openDropdown(id: String) {
        focusedId = null
        clearTextFieldEditing()
        openDatePickerId = null
        openDropdownId = id
        scrollOffsets["dropdown.$id"] = 0f
        invalidate()
    }

    /** 打开日期选择框，月份视图从当前值解析，无效时回到固定起点。 */
    private fun openDatePicker(node: UiNode.DatePicker) {
        focusedId = null
        clearTextFieldEditing()
        openDropdownId = null
        val parsed = CalendarMath.parse(node.value)
        if (parsed != null) {
            calendarYear = parsed.year
            calendarMonth = parsed.month
        } else {
            calendarYear = 2026
            calendarMonth = 1
        }
        openDatePickerId = node.id
        invalidate()
    }

    /** 收起下拉/日期选择器覆盖层。 */
    private fun closePickers() {
        if (openDropdownId == null && openDatePickerId == null) return
        openDropdownId = null
        openDatePickerId = null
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
            // 后绘制的子节点在视觉上层，优先命中；命中后立即返回，避免被下层同层兄弟覆盖
            for (child in box.children.asReversed()) {
                if (walk(child)) return true
            }
            val slot = box.slots.firstOrNull { it.contains(x - box.x, y - box.y) }
            if (slot != null) {
                best = HitTarget(slot.id, node, box.x + slot.x, box.y + slot.y, slot.width, slot.height)
                return true
            }
            val id = UiInteraction.interactiveId(node)
            if (id != null) {
                best = HitTarget(
                    id = id,
                    node = node,
                    x = box.x,
                    y = box.y,
                    width = box.width,
                    height = box.height,
                    fieldOffsetY = box.fieldOffsetY,
                    fieldHeight = box.fieldHeight,
                )
                return true
            }
            return false
        }
        walk(root)
        return best
    }

    fun onPointerMove(x: Float, y: Float, pointer: Int = 0): Boolean {
        var changed = false
        val hit = hitTest(x, y)
        val nextHover = hit?.id
        pointerHover[pointer] = nextHover
        val summaryHover = nextHover ?: pointerHover.entries.lastOrNull { it.value != null }?.value
        if (summaryHover != hoveredId) {
            hoveredId = summaryHover
            changed = true
        }
        val hoverScroll = findScrollAt(x, y)?.node?.key
        if (hoverScroll != hoveredScrollKey) {
            hoveredScrollKey = hoverScroll
            changed = true
        }
        val dragKey = draggingScrollKey
        if (dragKey != null && scrollDragPointer == pointer) {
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
        if (sliderId != null && activeSliderPointer == pointer) {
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

    private fun pressPointer(pointer: Int, id: String) {
        pointerPresses[pointer] = id
        pressedId = id
    }

    fun onPointerDown(x: Float, y: Float, button: Int = 0, pointer: Int = 0): Boolean {
        val hit = hitTest(x, y)
        if (hit == null) {
            val scroll = findScrollAt(x, y)
            if (scroll != null && scroll.maxScroll > 0.5f) {
                draggingScrollKey = scroll.node.key
                scrollDragPointer = pointer
                dragStartY = y
                dragStartOffset = scroll.scrollOffset
                hoveredScrollKey = scroll.node.key
                if (focusedId != null) {
                    focusedId = null
                    clearTextFieldEditing()
                }
                invalidate()
                return true
            }
            if (focusedId != null) {
                focusedId = null
                clearTextFieldEditing()
                invalidate()
                return true
            }
            return false
        }
        hoveredId = hit.id
        when (val node = hit.node) {
            is UiNode.Slider -> {
                activeSliderId = hit.id
                activeSliderPointer = pointer
                val value = ((x - hit.x) / max(1f, hit.width)).coerceIn(0f, 1f)
                node.onChange?.invoke(value)
                invalidate()
                return true
            }
            is UiNode.TextField -> {
                if (hit.id == UiInteraction.revealSlotId(node)) {
                    pressPointer(pointer, hit.id)
                    invalidate()
                    return true
                }
                val changed = focusedId != hit.id
                if (changed) {
                    focusedId = hit.id
                    clearTextFieldEditing()
                }
                if (changed || compositionText.isEmpty()) {
                    updateCaretFromPointer(hit, x, y, node)
                }
                invalidate()
                return true
            }
            is UiNode.AlertDialog, is UiNode.Tabs, is UiNode.SegmentedControl,
            is UiNode.NavigationRail, is UiNode.Rating, is UiNode.Snackbar,
            is UiNode.Dropdown, is UiNode.DatePicker -> {
                pressPointer(pointer, hit.id)
                invalidate()
                return true
            }
            is UiNode.Button, is UiNode.IconButton, is UiNode.Chip,
            is UiNode.Checkbox, is UiNode.Switch, is UiNode.ListItem -> {
                pressPointer(pointer, hit.id)
                invalidate()
                return true
            }
            else -> {
                val stateId = UiInteraction.interactiveId(node)
                if (stateId == null) return false
                pressPointer(pointer, hit.id)
                if (UiInteraction.clickHandler(node) != null) {
                    if (focusedId != hit.id) clearTextFieldEditing()
                    focusedId = hit.id
                }
                invalidate()
                return true
            }
        }
    }

    fun onPointerUp(x: Float, y: Float, button: Int = 0, pointer: Int = 0): Boolean {
        if (activeSliderId != null) {
            if (activeSliderPointer == pointer) {
                activeSliderId = null
                activeSliderPointer = null
            }
            return false
        }
        if (draggingScrollKey != null) {
            if (scrollDragPointer == pointer) {
                draggingScrollKey = null
                scrollDragPointer = null
                return true
            }
            return false
        }
        val pressed = pointerPresses.remove(pointer) ?: return false
        pressedId = pointerPresses.values.lastOrNull()
        val hit = hitTest(x, y)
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
                is UiNode.Dropdown -> {
                    if (openDropdownId == node.id) closePickers() else openDropdown(node.id)
                }
                is UiNode.DatePicker -> {
                    if (openDatePickerId == node.id) closePickers() else openDatePicker(node)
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

    /** 读取当前聚焦输入框的输入亲和性；未聚焦文本输入时返回 null。 */
    fun currentInputAffinity(): InputAffinity? {
        if (hasActiveDialog()) return null
        val node = focusedTextField() ?: return null
        if (!node.enabled) return null
        return InputAffinity(
            keyboardType = node.keyboardType,
            password = node.password,
            numericOnly = node.numericOnly,
            multiline = node.multiline,
            maxLength = node.maxLength,
            value = node.value,
        )
    }

    /** Tab：把焦点移动到页面中下一个（或上一个）可编辑输入框，按布局树顺序并循环。 */
    fun focusNextTextField(reverse: Boolean = false): Boolean {
        if (hasActiveDialog()) return false
        val root = layoutRoot()
        val fields = mutableListOf<UiNode.TextField>()
        fun collect(box: LayoutBox) {
            val node = box.node
            if (node is UiNode.TextField && node.enabled) fields += node
            for (child in box.children) collect(child)
        }
        collect(root)
        if (fields.isEmpty()) return false
        val current = fields.indexOfFirst { it.id == focusedId }
        val nextIndex = when {
            current < 0 -> if (reverse) fields.lastIndex else 0
            reverse -> (current - 1 + fields.size) % fields.size
            else -> (current + 1) % fields.size
        }
        val next = fields[nextIndex]
        if (focusedId != next.id) clearTextFieldEditing()
        focusedId = next.id
        caretIndex = next.value.length
        invalidate()
        return true
    }

    fun onKeyChar(codePoint: Int): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || codePoint <= 0) return false
        val text = codePointText(codePoint) ?: return false
        if (text == "\n" || text == "\r") {
            if (!node.multiline) return false
            return insertAtCaret(node, "\n")
        }
        if (!acceptsText(node, text)) return false
        return insertAtCaret(node, text)
    }

    /** 输入法提交或宿主直输文本：按光标插入，遵守 maxLength 与字段字符过滤。 */
    fun insertText(text: String): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || text.isEmpty()) return false
        val normalized = if (node.multiline) {
            text
        } else {
            text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        }
        if (normalized.isEmpty() || !acceptsText(node, normalized)) return false
        return insertAtCaret(node, normalized)
    }

    fun onKeyBackspace(): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled) return false
        // 组合态预编辑由输入源/宿主维护，不能直接改 value
        if (compositionText.isNotEmpty()) return false
        val value = node.value
        val caret = caretIndex.coerceIn(0, value.length)
        if (caret == 0) return false
        val count = if (isSurrogatePairAt(value, caret - 1)) 2 else 1
        node.onChange?.invoke(value.removeRange(caret - count, caret))
        caretIndex = caret - count
        invalidate()
        return true
    }

    fun onKeyDelete(): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || compositionText.isNotEmpty()) return false
        val value = node.value
        val caret = caretIndex.coerceIn(0, value.length)
        if (caret >= value.length) return false
        val high = value[caret].code
        val low = if (caret + 1 < value.length) value[caret + 1].code else 0
        val count = if (high in 0xD800..0xDBFF && low in 0xDC00..0xDFFF) 2 else 1
        node.onChange?.invoke(value.removeRange(caret, caret + count))
        invalidate()
        return true
    }

    fun moveCaret(delta: Int): Boolean = moveCaretTo(caretIndex + delta)

    fun moveCaretTo(index: Int): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || compositionText.isNotEmpty()) return false
        val next = index.coerceIn(0, node.value.length)
        if (next == caretIndex) return false
        caretIndex = next
        invalidate()
        return true
    }

    /** 上下移动多行输入框光标：保持目标行内尽量接近原横坐标；单行输入框忽略。 */
    fun moveCaretVertical(delta: Int): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled || !node.multiline || compositionText.isNotEmpty()) return false
        val hit = findInteractive(node.id) ?: return false
        val geo = textFieldGeometry(hit, node)
        val slices = UiTextMetrics.layoutSlices(node.value, geo.fontSize, geo.weight, geo.innerW)
        val caret = caretIndex.coerceIn(0, node.value.length)
        val currentLine = UiTextMetrics.sliceIndexOfCaret(slices, caret)
        val targetLine = (currentLine + delta).coerceIn(0, slices.lastIndex)
        if (targetLine == currentLine) return false
        val currentSlice = slices[currentLine]
        val prefix = node.value.substring(
            currentSlice.start,
            caret.coerceIn(currentSlice.start, currentSlice.end),
        )
        val desiredX = UiTextMetrics.lineWidth(prefix, geo.fontSize, geo.weight)
        val target = slices[targetLine]
        val targetText = node.value.substring(target.start, target.end)
        val next = (target.start + caretOffsetInText(targetText, desiredX, geo.fontSize, geo.weight))
            .coerceIn(0, node.value.length)
        if (next == caretIndex) return false
        caretIndex = next
        invalidate()
        return true
    }

    fun onKeyHome(): Boolean {
        val node = focusedTextField()
        if (node != null && node.multiline) {
            if (hasActiveDialog() || !node.enabled || compositionText.isNotEmpty()) return false
            val hit = findInteractive(node.id) ?: return moveCaretTo(0)
            val geo = textFieldGeometry(hit, node)
            val slices = UiTextMetrics.layoutSlices(node.value, geo.fontSize, geo.weight, geo.innerW)
            val line = slices[UiTextMetrics.sliceIndexOfCaret(slices, caretIndex)]
            return moveCaretTo(line.start)
        }
        return moveCaretTo(0)
    }

    fun onKeyEnd(): Boolean {
        val node = focusedTextField() ?: return false
        if (node.multiline) {
            if (hasActiveDialog() || !node.enabled || compositionText.isNotEmpty()) return false
            val hit = findInteractive(node.id) ?: return moveCaretTo(node.value.length)
            val geo = textFieldGeometry(hit, node)
            val slices = UiTextMetrics.layoutSlices(node.value, geo.fontSize, geo.weight, geo.innerW)
            val line = slices[UiTextMetrics.sliceIndexOfCaret(slices, caretIndex)]
            return moveCaretTo(line.end)
        }
        return moveCaretTo(node.value.length)
    }

    /** Enter：单行输入框提交并释放焦点；多行输入框插入换行；无输入焦点时激活当前焦点交互节点。 */
    fun onKeyEnter(): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField()
        if (node != null) {
            if (!node.enabled) return false
            if (node.multiline) {
                return insertAtCaret(node, "\n")
            }
            node.onSubmit?.invoke(node.value)
            focusedId = null
            clearTextFieldEditing()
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

    /** Esc：优先取消 AlertDialog，其次收起下拉/日期选择器，再取消输入法组合态，最后清除焦点。 */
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
        if (openDropdownId != null || openDatePickerId != null) {
            closePickers()
            return true
        }
        if (compositionText.isNotEmpty()) {
            compositionText = ""
            compositionCursor = 0
            invalidate()
            return true
        }
        if (focusedId != null) {
            focusedId = null
            clearTextFieldEditing()
            invalidate()
            return true
        }
        return false
    }

    /** 系统键盘被关闭：TextInput 失去焦点但保留已输入内容。 */
    fun onKeyClose(): Boolean {
        if (focusedTextField() == null) return false
        focusedId = null
        clearTextFieldEditing()
        invalidate()
        return true
    }

    /** 清除文本输入焦点（切换激活窗口/退出操作模式时由窗口宿主调用）。 */
    fun clearFocus() {
        if (focusedId == null) return
        focusedId = null
        clearTextFieldEditing()
        invalidate()
    }

    /** 设置当前聚焦输入框的系统输入法预编辑串与组合内光标（UTF-16 code unit）。 */
    fun setImeComposition(preedit: String, cursor: Int = preedit.length): Boolean {
        if (hasActiveDialog()) return false
        val node = focusedTextField() ?: return false
        if (!node.enabled) return false
        compositionText = preedit
        compositionCursor = cursor.coerceIn(0, preedit.length)
        invalidate()
        return true
    }

    fun clearImeComposition(): Boolean {
        if (compositionText.isEmpty() && compositionCursor == 0) return false
        compositionText = ""
        compositionCursor = 0
        invalidate()
        return true
    }

    /** 提交输入法结果或已选候选：清空组合串后按光标插入；返回是否成功写入。 */
    fun commitImeText(text: String): Boolean {
        if (compositionText.isEmpty() && compositionCursor == 0) {
            return insertText(text)
        }
        compositionText = ""
        compositionCursor = 0
        invalidate()
        return insertText(text)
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

    private fun clearTextFieldEditing() {
        caretIndex = 0
        compositionText = ""
        compositionCursor = 0
        multilineTopLines.clear()
    }

    /** 文本输入框内区几何（与绘制器 UiPainter.paintTextField 的字段内边距一致）。 */
    private data class TextFieldGeometry(
        val fieldX: Float,
        val innerW: Float,
        val fieldY: Float,
        val fieldH: Float,
        val padX: Float,
        val padY: Float,
        val lineHeight: Float,
        val fontSize: Float,
        val weight: Int,
        val maxLines: Int,
    )

    private fun textFieldGeometry(hit: HitTarget, node: UiNode.TextField): TextFieldGeometry {
        val style = theme.style
        val padX = style.space16
        val padY = 8f
        val rightReserve = if (node.password && node.showPasswordToggle) 34f else 0f
        val fieldX = hit.x + node.modifier.paddingStart
        val fieldW = max(0f, hit.width - node.modifier.paddingStart - node.modifier.paddingEnd)
        val innerW = max(0f, fieldW - padX * 2f - rightReserve)
        val fieldY = hit.y + hit.fieldOffsetY
        val fieldH = if (hit.fieldHeight > 0f) hit.fieldHeight else style.fieldHeight
        val fontSize = style.fontSizeInput
        val lineHeight = fontSize * 1.45f
        val maxLines = max(1, floor((fieldH - padY * 2f + 0.5f) / lineHeight).toInt())
        return TextFieldGeometry(
            fieldX = fieldX,
            innerW = innerW,
            fieldY = fieldY,
            fieldH = fieldH,
            padX = padX,
            padY = padY,
            lineHeight = lineHeight,
            fontSize = fontSize,
            weight = style.weightRegular,
            maxLines = maxLines,
        )
    }

    /** 在一段文本中根据目标横坐标找最近字符边界，返回相对片段起始的下标。 */
    private fun caretOffsetInText(text: String, localX: Float, fontSize: Float, weight: Int): Int {
        var index = 0
        var total = 0f
        var best = 0
        var bestDist = abs(localX)
        while (index < text.length) {
            val step = if (isSurrogatePairAt(text, index + 1)) 2 else 1
            val end = (index + step).coerceAtMost(text.length)
            total += UiTextMetrics.lineWidth(text.substring(index, end), fontSize, weight)
            val dist = abs(localX - total)
            if (dist < bestDist) {
                bestDist = dist
                best = end
            }
            index = end
        }
        return best
    }

    /** 根据点击位置在文本中取最近的字符边界作为光标；多行按视觉行与顶部滚动行换算。 */
    private fun updateCaretFromPointer(hit: HitTarget, x: Float, y: Float, node: UiNode.TextField) {
        val geo = textFieldGeometry(hit, node)
        if (node.multiline) {
            val slices = UiTextMetrics.layoutSlices(node.value, geo.fontSize, geo.weight, geo.innerW)
            val maxTop = max(0, slices.size - geo.maxLines)
            val top = (multilineTopLines[node.id] ?: maxTop).coerceIn(0, maxTop)
            val localX = (x - geo.fieldX - geo.padX).coerceIn(0f, geo.innerW)
            val innerHeight = max(1f, geo.fieldH - geo.padY * 2f)
            val localY = (y - geo.fieldY - geo.padY).coerceIn(0f, innerHeight - 0.01f)
            val lineIndex = (top + floor(localY / geo.lineHeight).toInt()).coerceIn(0, slices.lastIndex)
            val slice = slices[lineIndex]
            val lineText = node.value.substring(slice.start, slice.end)
            caretIndex = (slice.start + caretOffsetInText(lineText, localX, geo.fontSize, geo.weight))
                .coerceIn(0, node.value.length)
            return
        }
        val local = (x - geo.fieldX - geo.padX).coerceIn(0f, geo.innerW)
        val text = if (node.password) "•".repeat(node.value.length) else node.value.replace('\n', ' ')
        caretIndex = caretOffsetInText(text, local, geo.fontSize, geo.weight).coerceIn(0, node.value.length)
    }

    private fun codePointText(codePoint: Int): String? = when {
        codePoint in 1..0xFFFF -> codePoint.toChar().toString()
        codePoint in 0x10000..0x10FFFF -> {
            val value = codePoint - 0x10000
            val high = (0xD800 + (value shr 10)).toChar()
            val low = (0xDC00 + (value and 0x3FF)).toChar()
            high.toString() + low.toString()
        }
        else -> null
    }

    private fun acceptsText(node: UiNode.TextField, text: String): Boolean {
        if (text.isEmpty()) return false
        for (ch in text) {
            if (ch == '\n') {
                if (!node.multiline) return false
                continue
            }
            if (ch == '\r' || ch == '\t') continue
            if (node.numericOnly && ch !in '0'..'9') return false
            if (node.keyboardType == KeyboardType.Numeric && !(ch.isDigit() || ch == '.' || ch == '-')) return false
        }
        // 数字亲和在前置校验阶段检查“插入后的草稿”是否合法，非法输入直接拒绝，不做输入后重格式化。
        val value = node.value
        val caret = caretIndex.coerceIn(0, value.length)
        val next = value.substring(0, caret) + text + value.substring(caret)
        if (node.numericOnly) return next.all { it in '0'..'9' }
        if (node.keyboardType == KeyboardType.Numeric) return isValidNumericDraft(next)
        return true
    }

    /** 允许中间态（如 "-"、"."、"-."），但只允许开头单个负号、最多一个小数点。 */
    private fun isValidNumericDraft(text: String): Boolean {
        var index = 0
        if (text.startsWith("-")) {
            index = 1
        } else if (text.indexOf('-') >= 0) {
            return false
        }
        var dotSeen = false
        for (i in index until text.length) {
            val ch = text[i]
            when {
                ch in '0'..'9' -> Unit
                ch == '.' -> {
                    if (dotSeen) return false
                    dotSeen = true
                }
                else -> return false
            }
        }
        return true
    }

    private fun isSurrogatePairAt(value: String, lowIndex: Int): Boolean {
        if (lowIndex <= 0 || lowIndex >= value.length) return false
        val low = value[lowIndex].code
        val high = value[lowIndex - 1].code
        return low in 0xDC00..0xDFFF && high in 0xD800..0xDBFF
    }

    private fun insertAtCaret(node: UiNode.TextField, text: String): Boolean {
        val value = node.value
        val caret = caretIndex.coerceIn(0, value.length)
        val next = value.substring(0, caret) + text + value.substring(caret)
        if (node.maxLength > 0 && next.length > node.maxLength) return false
        node.onChange?.invoke(next)
        caretIndex = caret + text.length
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
                found = HitTarget(
                    id = id,
                    node = node,
                    x = box.x,
                    y = box.y,
                    width = box.width,
                    height = box.height,
                    fieldOffsetY = box.fieldOffsetY,
                    fieldHeight = box.fieldHeight,
                )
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
        val openDropdown = openDropdownId?.let { id ->
            stripped.firstNotNullOfOrNull { findDropdownNode(it, id) }
        }?.takeIf { it.enabled && it.options.isNotEmpty() }
        if (openDropdownId != null && openDropdown == null) openDropdownId = null
        val openDatePicker = openDatePickerId?.let { id ->
            stripped.firstNotNullOfOrNull { findDatePickerNode(it, id) }
        }?.takeIf { it.enabled }
        if (openDatePickerId != null && openDatePicker == null) openDatePickerId = null
        val pickerOverlay: UiNode? = when {
            dialogs.isNotEmpty() -> null
            openDropdown != null -> buildDropdownOverlay(openDropdown)
            openDatePicker != null -> buildDatePickerOverlay(openDatePicker)
            else -> null
        }
        val rootNode: UiNode = if (dialogs.isEmpty() && pickerOverlay == null) {
            contentRoot
        } else {
            UiNode.Box(
                modifier = Modifier().width(max(1f, viewportWidth)).height(max(1f, viewportHeight)),
                children = listOf(contentRoot) + dialogs + listOfNotNull(pickerOverlay),
                key = "__overlay_root__",
            )
        }
        val layout = LayoutEngine.layout(rootNode, viewportWidth, viewportHeight, theme, this)
        builtRoot = layout
        builtList = UiPainter.paint(layout, theme, this)
        dirty = false
        revision += 1
    }

    private fun findDropdownNode(node: UiNode, id: String): UiNode.Dropdown? {
        if (node is UiNode.Dropdown && node.id == id) return node
        for (child in containerChildren(node)) findDropdownNode(child, id)?.let { return it }
        return null
    }

    private fun findDatePickerNode(node: UiNode, id: String): UiNode.DatePicker? {
        if (node is UiNode.DatePicker && node.id == id) return node
        for (child in containerChildren(node)) findDatePickerNode(child, id)?.let { return it }
        return null
    }

    private fun containerChildren(node: UiNode): List<UiNode> = when (node) {
        is UiNode.Column -> node.children
        is UiNode.Card -> node.children
        is UiNode.Row -> node.children
        is UiNode.Box -> node.children
        is UiNode.FlowRow -> node.children
        is UiNode.Scroll -> node.children
        else -> emptyList()
    }

    /** 下拉选择覆盖层：全屏遮罩 + 居中面板 + 可滚动选项列表，全部由既有节点组合，复用命中/滚动逻辑。 */
    private fun buildDropdownOverlay(node: UiNode.Dropdown): UiNode {
        val style = theme.style
        val colors = theme.colors
        val vw = max(1f, viewportWidth)
        val vh = max(1f, viewportHeight)
        val panelW = min(420f, max(240f, vw - 48f))
        val rowH = 46f
        val headerH = 30f
        val chromeH = style.space16 * 2f + headerH + 10f
        val maxPanelH = max(160f, vh * 0.72f)
        val listH = if (node.options.isEmpty()) 44f else min(node.options.size * rowH, max(96f, maxPanelH - chromeH))
        val panelH = chromeH + listH
        val scope = UiScope()
        scope.box(
            modifier = Modifier().width(vw).height(vh),
            contentAlignment = ContentAlignment.Center,
            key = "__picker_root__",
        ) {
            box(
                modifier = Modifier().width(vw).height(vh)
                    .background(UiColor.opaque(0x0A0D14).withAlpha(0.32f))
                    .clickable("__picker_scrim__", onClick = { closePickers() })
                    .align(ContentAlignment.TopStart),
            ) {}
            column(
                modifier = Modifier().width(panelW).height(panelH)
                    .background(colors.surface.withAlpha(if (colors.isDark) 0.97f else 0.99f), style.radiusCard)
                    .border(colors.outline, 1f, style.radiusCard)
                    .padding(style.space16),
                spacing = 10f,
            ) {
                text(
                    text = node.label.ifEmpty { node.placeholder.ifEmpty { "请选择" } },
                    modifier = Modifier().fillMaxWidth(),
                    fontSize = style.fontSizeTitle,
                    weight = style.weightSemiBold,
                    color = colors.textPrimary,
                    singleLine = true,
                    overflow = TextOverflow.Ellipsis,
                )
                if (node.options.isEmpty()) {
                    text(
                        text = "暂无可选项",
                        modifier = Modifier().padding(8f),
                        fontSize = style.fontSizeBody,
                        color = colors.textSecondary,
                    )
                } else {
                    scroll(modifier = Modifier().fillMaxWidth().height(listH), key = "dropdown.${node.id}") {
                        column(modifier = Modifier().fillMaxWidth(), spacing = 0f) {
                            node.options.forEach { option ->
                                val selected = option.id == node.selected
                                row(
                                    modifier = Modifier().fillMaxWidth().height(rowH).padding(12f, 0f)
                                        .clickable(
                                            id = "dropdown.option.${node.id}.${option.id}",
                                            onClick = {
                                                closePickers()
                                                node.onSelect?.invoke(option.id)
                                            },
                                        ),
                                    verticalCenter = true,
                                    spacing = 10f,
                                ) {
                                    if (option.glyph.isNotEmpty()) {
                                        icon(
                                            name = option.glyph,
                                            color = if (selected) colors.accent else colors.textSecondary,
                                            size = 18f,
                                        )
                                    }
                                    text(
                                        text = option.label,
                                        modifier = Modifier().weight(1f),
                                        color = if (selected) colors.accent else colors.textPrimary,
                                        weight = if (selected) style.weightSemiBold else style.weightRegular,
                                        singleLine = true,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (selected) icon(name = "check", color = colors.accent, size = 16f)
                                }
                            }
                        }
                    }
                }
            }
        }
        return scope.children.single()
    }

    /** 日期选择覆盖层：月份切换 + 周标题 + 6 行日期格；选中回写 `YYYY-MM-DD`。 */
    private fun buildDatePickerOverlay(node: UiNode.DatePicker): UiNode {
        val style = theme.style
        val colors = theme.colors
        val vw = max(1f, viewportWidth)
        val vh = max(1f, viewportHeight)
        val panelW = min(340f, max(280f, vw - 48f))
        val cellH = 34f
        val first = CalendarMath.weekdayOfFirst(calendarYear, calendarMonth)
        val days = CalendarMath.daysInMonth(calendarYear, calendarMonth)
        val weeks = ((first + days + 6) / 7).coerceAtLeast(1)
        val gridH = cellH * weeks
        val panelH = style.space16 * 2f + 36f + 8f + 22f + 6f + gridH
        val scope = UiScope()
        scope.box(
            modifier = Modifier().width(vw).height(vh),
            contentAlignment = ContentAlignment.Center,
            key = "__picker_root__",
        ) {
            box(
                modifier = Modifier().width(vw).height(vh)
                    .background(UiColor.opaque(0x0A0D14).withAlpha(0.32f))
                    .clickable("__picker_scrim__", onClick = { closePickers() })
                    .align(ContentAlignment.TopStart),
            ) {}
            column(
                modifier = Modifier().width(panelW).height(panelH)
                    .background(colors.surface.withAlpha(if (colors.isDark) 0.97f else 0.99f), style.radiusCard)
                    .border(colors.outline, 1f, style.radiusCard)
                    .padding(style.space16),
                spacing = 10f,
            ) {
                row(modifier = Modifier().fillMaxWidth(), verticalCenter = true, spacing = 4f) {
                    iconButton(
                        id = "datepick.${node.id}.prev",
                        glyph = "chevronLeft",
                        onClick = {
                            val shifted = CalendarMath.shift(calendarYear, calendarMonth, -1)
                            calendarYear = shifted.year
                            calendarMonth = shifted.month
                            invalidate()
                        },
                    )
                    text(
                        text = "${calendarYear}年${calendarMonth}月",
                        modifier = Modifier().weight(1f),
                        fontSize = style.fontSizeTitle,
                        weight = style.weightSemiBold,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                    )
                    iconButton(
                        id = "datepick.${node.id}.next",
                        glyph = "chevronRight",
                        onClick = {
                            val shifted = CalendarMath.shift(calendarYear, calendarMonth, 1)
                            calendarYear = shifted.year
                            calendarMonth = shifted.month
                            invalidate()
                        },
                    )
                }
                row(modifier = Modifier().fillMaxWidth()) {
                    for (label in listOf("一", "二", "三", "四", "五", "六", "日")) {
                        text(
                            text = label,
                            modifier = Modifier().weight(1f),
                            fontSize = style.fontSizeCaption,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                var day = 1
                for (week in 0 until weeks) {
                    row(modifier = Modifier().fillMaxWidth()) {
                        for (weekday in 0 until 7) {
                            val index = week * 7 + weekday
                            if (index < first || day > days) {
                                box(modifier = Modifier().weight(1f).height(cellH)) {}
                            } else {
                                val currentDay = day
                                val dateText = CalendarMath.format(calendarYear, calendarMonth, currentDay)
                                val selected = dateText == node.value
                                box(
                                    modifier = Modifier().weight(1f).height(cellH).padding(2f)
                                        .background(if (selected) colors.accentSoft else UiColor.Transparent, 8f)
                                        .border(
                                            color = if (selected) colors.accent.withAlpha(0.6f) else UiColor.Transparent,
                                            width = 1f,
                                            radius = 8f,
                                        )
                                        .clickable(
                                            id = "datepick.day.${node.id}.$dateText",
                                            onClick = {
                                                closePickers()
                                                node.onChange?.invoke(dateText)
                                            },
                                        ),
                                    contentAlignment = ContentAlignment.Center,
                                ) {
                                    text(
                                        text = currentDay.toString(),
                                        fontSize = 13f,
                                        color = if (selected) colors.accent else colors.textPrimary,
                                        weight = if (selected) style.weightSemiBold else style.weightRegular,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                day += 1
                            }
                        }
                    }
                }
            }
        }
        return scope.children.single()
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
