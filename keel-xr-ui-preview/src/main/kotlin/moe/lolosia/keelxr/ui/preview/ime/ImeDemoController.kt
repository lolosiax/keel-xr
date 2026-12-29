package moe.lolosia.keelxr.ui.preview.ime

import java.awt.image.BufferedImage
import kotlin.math.min
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardAction
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardCompositor
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardGeometry
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardHit
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardMetrics
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardPage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardState
import moe.lolosia.keelxr.ui.ime.VirtualKey
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.preview.Java2dRenderer

/**
 * 演示控制器：把页面运行时、虚拟键盘/候选条与隐藏 IME 宿主串起来。
 * 所有方法都在 Swing EDT 上调用，原生事件由主循环定时轮询。
 */
class ImeDemoController(
    private val width: Int = DEFAULT_WIDTH,
    private val height: Int = DEFAULT_HEIGHT,
    private val onExit: () -> Unit = {},
) {

    companion object {
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 800
        private const val VK_BACK = 0x08
        private const val VK_RETURN = 0x0D
        private const val VK_ESCAPE = 0x1B
        private const val VK_SPACE = 0x20
        private const val VK_LEFT = 0x25
        private const val VK_UP = 0x26
        private const val VK_RIGHT = 0x27
        private const val VK_DOWN = 0x28
        private const val VK_HOME = 0x24
        private const val VK_END = 0x23
        private const val VK_DELETE = 0x2E
        private const val MAX_PREFETCH_PAGES = 6
    }

    val runtime: UiRuntime = UiRuntime(
        VrcTheme(VrcColorSchemePresets.BlueWhite),
        ImeDemoScreen(
            onRequestFocus = { requestFieldFocus() },
            onExit = onExit,
        ),
    ).apply {
        resize(width.toFloat(), height.toFloat())
    }

    private var keyboardState: VirtualKeyboardState = VirtualKeyboardState()
    private var candidates: List<String> = emptyList()
    private var hoveredKeyboardId: String? = null
    private var pressedKeyboardId: String? = null
    private var pointerCapturedByKeyboard: Boolean = false
    private var keyboardVisible: Boolean = false
    private var nativeFocused: Boolean = false
    private var chineseMode: Boolean = false
    private var imeName: String = ""
    private var hostComposing: Boolean = false
    private var lastFocusedFieldId: String? = null
    private var message: String = "点击输入框唤起键盘；实体键盘和屏幕键盘都可以输入。"
    private var dirty: Boolean = true
    private var lastRevision: Int = -1
    private var cachedFrame: BufferedImage? = null
    private var shuttingDown: Boolean = false

    fun startNativeSession() {
        if (!ImeHostNative.loaded) {
            message = "原生宿主未加载：${ImeHostNative.lastError.ifEmpty { "未知错误" }}"
            syncStatusState(rebuild = true)
            markDirty()
            return
        }
        val rc = ImeHostNative.start()
        message = if (rc == 0) {
            "隐藏 IME 宿主已启动；点击输入框后接管系统输入法焦点。"
        } else {
            "隐藏宿主启动失败（$rc）：${ImeHostNative.lastError.ifEmpty { "未知错误" }}"
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        if (ImeHostNative.loaded) {
            if (nativeFocused || ImeHostNative.isFocused()) ImeHostNative.blur()
            ImeHostNative.stop()
        }
        nativeFocused = false
        keyboardVisible = false
    }

    fun needsRedraw(): Boolean = dirty || cachedFrame == null || runtime.revision != lastRevision

    fun currentFrame(): BufferedImage = if (needsRedraw()) renderFrame() else cachedFrame ?: renderFrame()

    fun renderFrame(): BufferedImage {
        val base = runtime.displayList()
        val image = Java2dRenderer.render(base, width, height)
        if (keyboardVisible) {
            val overlay = VirtualKeyboardCompositor.compose(
                width = width.toFloat(),
                height = height.toFloat(),
                theme = runtime.theme,
                state = keyboardState,
                candidates = candidates,
                preedit = runtime.compositionText,
                chineseMode = chineseMode,
                focused = nativeFocused || !ImeHostNative.loaded,
                visible = true,
                hoveredId = hoveredKeyboardId,
                pressedId = pressedKeyboardId,
            )
            Java2dRenderer.composeInto(image, overlay)
        }
        cachedFrame = image
        dirty = false
        lastRevision = runtime.revision
        return image
    }

    fun requestFieldFocus() {
        val field = runtime.findInteractive("ime.input") ?: return
        val cx = field.x + field.width / 2f
        val cy = field.y + field.height / 2f
        onPointerDown(cx, cy)
        onPointerUp(cx, cy)
    }

    fun onPointerMove(x: Float, y: Float) {
        val layout = currentLayout()
        if (keyboardVisible && layout != null && isInsideKeyboard(layout, x, y)) {
            val next = layout.hit(x, y)?.hoverId
            if (next != hoveredKeyboardId) {
                hoveredKeyboardId = next
                markDirty()
            }
            if (runtime.hoveredId != null && runtime.onPointerMove(-1f, -1f)) {
                markDirty()
            }
            return
        }
        if (hoveredKeyboardId != null) {
            hoveredKeyboardId = null
            markDirty()
        }
        if (runtime.onPointerMove(x, y)) markDirty()
    }

    fun onPointerDown(x: Float, y: Float) {
        val layout = currentLayout()
        if (keyboardVisible && layout != null && isInsideKeyboard(layout, x, y)) {
            pointerCapturedByKeyboard = true
            val hitId = layout.hit(x, y)?.hoverId
            pressedKeyboardId = hitId
            hoveredKeyboardId = hitId
            markDirty()
            return
        }
        pointerCapturedByKeyboard = false
        hoveredKeyboardId = null
        pressedKeyboardId = null
        runtime.onPointerDown(x, y)
        updateFocusState()
        markDirty()
    }

    fun onPointerUp(x: Float, y: Float) {
        if (pointerCapturedByKeyboard) {
            pointerCapturedByKeyboard = false
            val pressed = pressedKeyboardId
            pressedKeyboardId = null
            if (pressed != null) {
                val hit = currentLayout()?.hit(x, y)
                if (hit != null && hit.hoverId == pressed) {
                    executeKeyboardHit(hit)
                }
            }
            markDirty()
            return
        }
        runtime.onPointerUp(x, y)
        updateFocusState()
        markDirty()
    }

    /** 原生宿主不可用时的兜底实体键盘输入（仅英文/数字）。 */
    fun onFallbackKeyChar(codePoint: Int) {
        if (ImeHostNative.loaded) return
        if (runtime.onKeyChar(codePoint)) {
            syncStatusState(rebuild = true)
            markDirty()
        }
    }

    fun onFallbackBackspace() {
        if (ImeHostNative.loaded) return
        if (runtime.onKeyBackspace()) {
            markDirty()
        }
    }

    fun onFallbackEnter() {
        if (ImeHostNative.loaded) return
        if (runtime.onKeyEnter()) {
            updateFocusState()
            markDirty()
        }
    }

    fun onFallbackEscape() {
        if (ImeHostNative.loaded) return
        if (runtime.onKeyEscape()) {
            updateFocusState()
            markDirty()
        }
    }

    fun pollNativeEvents() {
        if (!ImeHostNative.loaded || shuttingDown) return
        var any = false
        while (true) {
            val event = ImeHostNative.pollEvent() ?: break
            any = true
            handleNativeEvent(event)
        }
        if (any) {
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            syncStatusState(rebuild = true)
            markDirty()
        }
    }

    private fun handleNativeEvent(event: NativeImeEvent) {
        when (event) {
            is NativeImeEvent.Text -> {
                runtime.commitImeText(event.text)
                candidates = emptyList()
                hostComposing = false
                keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                runtime.clearImeComposition()
            }
            is NativeImeEvent.Composition -> {
                hostComposing = event.composing && event.text.isNotEmpty()
                if (hostComposing) {
                    runtime.setImeComposition(event.text, event.cursor)
                    if (keyboardState.shifted) keyboardState = keyboardState.copy(shifted = false)
                } else {
                    runtime.clearImeComposition()
                    candidates = emptyList()
                    keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
            }
            is NativeImeEvent.Candidates -> {
                val newList = event.items
                if (newList != candidates) {
                    val maxIndex = (newList.size - 1).coerceAtLeast(0)
                    keyboardState = keyboardState.copy(
                        selectedIndex = if (newList.isEmpty()) 0 else event.selection.coerceIn(0, maxIndex),
                        candidatePage = 0,
                        candidateExpanded = if (newList.size <= VirtualKeyboardMetrics.COLLAPSED_CANDIDATES) {
                            false
                        } else {
                            keyboardState.candidateExpanded
                        },
                    )
                    candidates = newList
                }
                if (newList.isEmpty()) {
                    keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
                hostComposing = event.composing
            }
            is NativeImeEvent.Key -> handleHostKey(event)
            is NativeImeEvent.Status -> {
                chineseMode = event.flags and NativeImeEvent.STATUS_CHINESE != 0
                nativeFocused = event.flags and NativeImeEvent.STATUS_FOCUSED != 0
                if (event.imeName.isNotEmpty()) imeName = event.imeName
                if (!nativeFocused) {
                    hostComposing = false
                    candidates = emptyList()
                    runtime.clearImeComposition()
                    keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
            }
        }
    }

    private fun handleHostKey(event: NativeImeEvent.Key) {
        val vk = event.virtualKey
        val composing = isComposingState()
        when (vk) {
            in '1'.code..'9'.code -> {
                if (composing) {
                    val index = visibleCandidateBase() + (vk - '1'.code)
                    if (isCandidateVisible(index)) commitCandidate(index)
                }
            }
            VK_ESCAPE -> {
                if (composing) {
                    cancelCompositionByUser()
                } else {
                    runtime.onKeyEscape()
                    updateFocusState()
                }
            }
            VK_SPACE, VK_RETURN -> {
                if (composing) {
                    commitSelectedCandidate()
                } else if (vk == VK_RETURN) {
                    runtime.onKeyEnter()
                    updateFocusState()
                } else {
                    runtime.insertText(" ")
                }
            }
            VK_BACK -> {
                if (!composing) runtime.onKeyBackspace()
            }
            VK_LEFT -> {
                if (composing) moveCandidateSelection(-1) else runtime.moveCaret(-1)
            }
            VK_RIGHT -> {
                if (composing) moveCandidateSelection(1) else runtime.moveCaret(1)
            }
            VK_UP -> {
                if (composing && keyboardState.candidateExpanded) {
                    moveCandidateSelection(-VirtualKeyboardMetrics.EXPANDED_COLUMNS)
                }
            }
            VK_DOWN -> {
                if (composing && keyboardState.candidateExpanded) {
                    moveCandidateSelection(VirtualKeyboardMetrics.EXPANDED_COLUMNS)
                }
            }
            VK_HOME -> if (!composing) runtime.onKeyHome()
            VK_END -> if (!composing) runtime.onKeyEnd()
            VK_DELETE -> if (!composing) runtime.onKeyDelete()
            else -> Unit
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun executeKeyboardHit(hit: VirtualKeyboardHit) {
        when (hit) {
            is VirtualKeyboardHit.Key -> executeKey(hit.key)
            is VirtualKeyboardHit.Candidate -> commitCandidate(hit.index)
            is VirtualKeyboardHit.Control -> executeControl(hit.control)
        }
    }

    private fun executeKey(key: VirtualKey) {
        when (key.action) {
            VirtualKeyboardAction.SHIFT -> {
                keyboardState = keyboardState.copy(shifted = !keyboardState.shifted)
            }
            VirtualKeyboardAction.SWITCH_PAGE -> {
                val next = if (keyboardState.page == VirtualKeyboardPage.LETTERS) {
                    VirtualKeyboardPage.SYMBOLS
                } else {
                    VirtualKeyboardPage.LETTERS
                }
                keyboardState = keyboardState.copy(page = next, shifted = false)
            }
            VirtualKeyboardAction.BACKSPACE -> {
                if (isComposingState()) {
                    if (ImeHostNative.loaded && nativeFocused) {
                        ImeHostNative.injectKey(VK_BACK)
                    } else {
                        runtime.onKeyBackspace()
                    }
                } else {
                    runtime.onKeyBackspace()
                }
            }
            VirtualKeyboardAction.ENTER -> {
                if (isComposingState()) {
                    commitSelectedCandidate()
                } else {
                    runtime.onKeyEnter()
                    updateFocusState()
                }
            }
            VirtualKeyboardAction.SPACE -> {
                if (isComposingState()) {
                    commitSelectedCandidate()
                } else {
                    runtime.insertText(" ")
                }
            }
            VirtualKeyboardAction.CHARACTER -> handleCharacterKey(key.text)
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun handleCharacterKey(text: String) {
        if (text.isEmpty()) return
        val composing = isComposingState()
        if (composing && text.length == 1 && text[0] in '1'..'9') {
            val index = visibleCandidateBase() + (text[0] - '1')
            if (isCandidateVisible(index)) {
                commitCandidate(index)
                return
            }
        }
        val isLowerLetter = text.length == 1 && text[0] in 'a'..'z'
        if (ImeHostNative.loaded && nativeFocused && chineseMode && isLowerLetter) {
            // 中文模式下字母键交给系统输入法组合（与物理键盘同一路径）
            ImeHostNative.injectKey(text[0].uppercaseChar().code)
        } else {
            if (composing) {
                if (candidates.isNotEmpty()) {
                    commitSelectedCandidate()
                } else {
                    cancelCompositionByUser()
                }
            }
            runtime.insertText(text)
        }
        if (keyboardState.shifted) keyboardState = keyboardState.copy(shifted = false)
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun executeControl(control: moe.lolosia.keelxr.ui.ime.KeyboardControl) {
        when (control) {
            moe.lolosia.keelxr.ui.ime.KeyboardControl.EXPAND_CANDIDATES -> {
                val nextExpanded = !keyboardState.candidateExpanded
                keyboardState = if (nextExpanded) {
                    // 展开前用 PageDown/PageUp 逐页预取更多候选（搜狗等输入法支持），结果以单条扁平候选事件回到 UI
                    if (candidates.isNotEmpty() && ImeHostNative.loaded && nativeFocused) {
                        ImeHostNative.prefetchCandidates(MAX_PREFETCH_PAGES)
                        pollNativeEvents()
                    }
                    val page = keyboardState.selectedIndex / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
                    keyboardState.copy(candidateExpanded = true, candidatePage = page)
                } else {
                    val maxCollapsed = (min(candidates.size, VirtualKeyboardMetrics.COLLAPSED_CANDIDATES) - 1).coerceAtLeast(0)
                    keyboardState.copy(
                        candidateExpanded = false,
                        candidatePage = 0,
                        selectedIndex = keyboardState.selectedIndex.coerceIn(0, maxCollapsed),
                    )
                }
            }
            moe.lolosia.keelxr.ui.ime.KeyboardControl.HIDE_KEYBOARD -> {
                runtime.clearFocus()
                updateFocusState()
            }
            moe.lolosia.keelxr.ui.ime.KeyboardControl.CANDIDATE_PREV -> {
                if (keyboardState.candidatePage > 0) {
                    keyboardState = keyboardState.copy(candidatePage = keyboardState.candidatePage - 1)
                }
            }
            moe.lolosia.keelxr.ui.ime.KeyboardControl.CANDIDATE_NEXT -> {
                if (keyboardState.candidatePage < candidatePageCount() - 1) {
                    keyboardState = keyboardState.copy(candidatePage = keyboardState.candidatePage + 1)
                }
            }
        }
        markDirty()
    }

    private fun commitSelectedCandidate() {
        if (candidates.isNotEmpty()) {
            val index = keyboardState.selectedIndex.coerceIn(0, candidates.size - 1)
            commitCandidate(index)
            return
        }
        val preedit = runtime.compositionText
        if (preedit.isNotEmpty()) {
            if (ImeHostNative.loaded && nativeFocused) ImeHostNative.cancelComposition()
            hostComposing = false
            runtime.commitImeText(preedit)
            syncStatusState(rebuild = true)
        }
        markDirty()
    }

    private fun commitCandidate(index: Int) {
        val text = candidates.getOrNull(index) ?: return
        // 优先让系统 IME 自己选择并提交（保留用户词库/短语行为）；预取候选时由原生按页导航后回送数字键。
        if (ImeHostNative.loaded && nativeFocused && ImeHostNative.selectCandidate(index) == 0) {
            keyboardState = keyboardState.copy(selectedIndex = index)
            markDirty()
            return
        }
        // 兜底：系统 IME 页面外的候选或选择失败时，取消组合后直接插入候选文本。
        if (ImeHostNative.loaded && nativeFocused) ImeHostNative.cancelComposition()
        hostComposing = false
        candidates = emptyList()
        keyboardState = keyboardState.copy(
            candidateExpanded = false,
            candidatePage = 0,
            selectedIndex = 0,
            shifted = false,
        )
        runtime.commitImeText(text)
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun cancelCompositionByUser() {
        if (ImeHostNative.loaded && nativeFocused) ImeHostNative.cancelComposition()
        hostComposing = false
        runtime.clearImeComposition()
        candidates = emptyList()
        keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun moveCandidateSelection(delta: Int) {
        if (candidates.isEmpty()) return
        if (keyboardState.candidateExpanded) {
            if (delta == -1 || delta == 1) {
                val next = (keyboardState.selectedIndex + delta).coerceIn(0, candidates.size - 1)
                keyboardState = keyboardState.copy(
                    selectedIndex = next,
                    candidatePage = next / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE,
                )
            } else {
                val base = visibleCandidateBase()
                val count = visibleCandidateCount().coerceAtLeast(1)
                val nextInPage = ((keyboardState.selectedIndex - base) + delta).coerceIn(0, count - 1)
                keyboardState = keyboardState.copy(selectedIndex = base + nextInPage)
            }
        } else {
            val maxIndex = (min(candidates.size, VirtualKeyboardMetrics.COLLAPSED_CANDIDATES) - 1).coerceAtLeast(0)
            keyboardState = keyboardState.copy(selectedIndex = (keyboardState.selectedIndex + delta).coerceIn(0, maxIndex))
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun updateFocusState() {
        val active = runtime.isTextInputFocused()
        val fieldId = if (active) runtime.focusedId else null
        if (active && !keyboardVisible) {
            keyboardState = VirtualKeyboardState()
            candidates = emptyList()
            hostComposing = false
            hoveredKeyboardId = null
            pressedKeyboardId = null
            pointerCapturedByKeyboard = false
            keyboardVisible = true
            lastFocusedFieldId = fieldId
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            if (ImeHostNative.loaded && !nativeFocused) {
                val rc = ImeHostNative.focus()
                nativeFocused = ImeHostNative.isFocused()
                chineseMode = ImeHostNative.isChineseMode()
                message = if (rc == 0 && nativeFocused) {
                    "已接管系统 IME 焦点；实体键盘或屏幕键盘输入交给系统输入法。"
                } else {
                    "接管系统焦点失败：${ImeHostNative.lastError.ifEmpty { "错误码 $rc" }}；可用屏幕键盘英文输入。"
                }
            }
        } else if (active && fieldId != lastFocusedFieldId) {
            cancelCompositionByUser()
            lastFocusedFieldId = fieldId
            if (ImeHostNative.loaded && !nativeFocused) {
                ImeHostNative.focus()
                nativeFocused = ImeHostNative.isFocused()
                chineseMode = ImeHostNative.isChineseMode()
            }
        } else if (!active && keyboardVisible) {
            if (ImeHostNative.loaded && (nativeFocused || ImeHostNative.isFocused())) {
                ImeHostNative.blur()
            }
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            candidates = emptyList()
            hostComposing = false
            keyboardState = VirtualKeyboardState()
            hoveredKeyboardId = null
            pressedKeyboardId = null
            pointerCapturedByKeyboard = false
            keyboardVisible = false
            lastFocusedFieldId = null
            message = "已收起键盘并归还焦点。"
        } else if (!active) {
            keyboardVisible = false
            lastFocusedFieldId = null
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun isComposingState(): Boolean = runtime.isComposing || candidates.isNotEmpty() || hostComposing

    private fun visibleCandidateBase(): Int =
        if (keyboardState.candidateExpanded) {
            keyboardState.candidatePage.coerceAtLeast(0) * VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
        } else {
            0
        }

    private fun visibleCandidateCount(): Int {
        if (candidates.isEmpty()) return 0
        return if (keyboardState.candidateExpanded) {
            min(candidates.size - visibleCandidateBase(), VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE).coerceAtLeast(0)
        } else {
            min(candidates.size, VirtualKeyboardMetrics.COLLAPSED_CANDIDATES)
        }
    }

    private fun isCandidateVisible(index: Int): Boolean {
        val base = visibleCandidateBase()
        return index >= base && index < base + visibleCandidateCount()
    }

    private fun candidatePageCount(): Int {
        if (candidates.size <= VirtualKeyboardMetrics.COLLAPSED_CANDIDATES) return 1
        return (candidates.size + VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE - 1) / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
    }

    private fun currentLayout(): VirtualKeyboardGeometry.Layout? {
        if (!keyboardVisible) return null
        return VirtualKeyboardGeometry.layout(width.toFloat(), height.toFloat(), keyboardState, candidates)
    }

    private fun isInsideKeyboard(layout: VirtualKeyboardGeometry.Layout, x: Float, y: Float): Boolean =
        layout.panel.contains(x, y) || layout.expandedPanel?.contains(x, y) == true

    private fun syncStatusState(rebuild: Boolean) {
        runtime.state.setFlag("ime.nativeReady", ImeHostNative.loaded)
        runtime.state.setFlag("ime.nativeFocus", nativeFocused)
        runtime.state.setFlag("ime.chinese", chineseMode)
        runtime.state.setText("ime.imeName", imeName)
        val composing = isComposingState()
        runtime.state.setFlag("ime.composing", composing)
        runtime.state.setText(
            "ime.preedit",
            when {
                runtime.compositionText.isNotEmpty() -> runtime.compositionText
                composing -> "（系统 IME 未暴露预编辑串）"
                else -> ""
            },
        )
        runtime.state.setNumber("ime.candidateCount", candidates.size.toFloat())
        runtime.state.setText("ime.message", message)
        if (rebuild) runtime.invalidate()
    }

    private fun markDirty() {
        dirty = true
    }
}
