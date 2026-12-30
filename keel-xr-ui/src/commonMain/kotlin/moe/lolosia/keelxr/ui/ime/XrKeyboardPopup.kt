package moe.lolosia.keelxr.ui.ime

import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * XR 悬浮键盘弹窗的 UI 控制器：复用传统五排虚拟键盘的布局/几何/合成器，
 * 由 XR 宿主在活动窗口输入框获得焦点时作为独立 Overlay 弹出，并接收指针事件转发到目标输入框。
 * 系统输入法（IMM32/TSF 隐藏宿主）经 [KeyboardImeBridge] 接入：中文组合串/候选/选词/提交与预览演示一致。
 */
class XrKeyboardPopup(
    private val theme: VrcTheme,
    surfaceWidthDp: Float = SURFACE_WIDTH_DP,
    surfaceHeightDp: Float = SURFACE_HEIGHT_DP,
    inputMethodLabel: String = "输入法",
    private val imeBridge: KeyboardImeBridge? = null,
) {
    companion object {
        const val SURFACE_WIDTH_DP = 1120f
        const val SURFACE_HEIGHT_DP = 450f
        const val WIDTH_METERS = 1.05f
        /** 默认俯仰角：面板法线朝上偏向来显（负值），避免垂直地面难以看清。 */
        const val DEFAULT_PITCH_DEG = -28f

        private const val VK_BACK = 0x08
        private const val VK_TAB = 0x09
        private const val VK_RETURN = 0x0D
        private const val VK_SHIFT = 0x10
        private const val VK_ESCAPE = 0x1B
        private const val VK_SPACE = 0x20
        private const val VK_END = 0x23
        private const val VK_HOME = 0x24
        private const val VK_LEFT = 0x25
        private const val VK_UP = 0x26
        private const val VK_RIGHT = 0x27
        private const val VK_DOWN = 0x28
        private const val VK_DELETE = 0x2E
        private const val MAX_PREFETCH_PAGES = 6
    }

    /** 当前键盘内容表面尺寸（dp）；显示窗口控件并被用户缩放时由宿主动态调整。 */
    var surfaceWidthDp: Float = surfaceWidthDp
        private set
    var surfaceHeightDp: Float = surfaceHeightDp
        private set

    var state: VirtualKeyboardState = VirtualKeyboardState(inputMethodLabel = inputMethodLabel)
        private set

    var hoveredId: String? = null
        private set

    var pressedId: String? = null
        private set

    /** 系统输入法候选、预编辑与状态（宿主轮询原生事件写入）。 */
    var candidates: List<String> = emptyList()
        private set
    var preedit: String = ""
        private set
    var imeFocused: Boolean = false
        private set
    var imeChineseMode: Boolean = false
        private set
    var imeName: String = ""
        private set

    /** 视觉版本号；状态、悬停、按下或输入法事件变化时递增，宿主据此决定是否重新提交帧。 */
    var version: Int = 0
        private set

    /**
     * 每个指针独立的悬停/按下状态：左右手激光或触屏多指可同时按住不同按键，
     * 例如一只手指按住 Shift 时另一只手指按 A 应输入大写 A。
     */
    private data class PointerTrack(
        var hoveredId: String? = null,
        var pressed: VirtualKeyboardHit? = null,
    )

    private val pointerTracks: MutableMap<Int, PointerTrack> = linkedMapOf()

    /** Shift 握持上档：pointerDown 短暂上档，若期间按下其它键则直接消费；否则松开时退化为传统轻点行为。 */
    private var shiftHoldPointer: Int? = null
    private var shiftHoldConsumed: Boolean = false
    private var shiftBeforeHold: Boolean = false

    private var hostComposing: Boolean = false
    private var prefetchInProgress: Boolean = false
    private var autoPrefetchAttempted: Boolean = false

    /** 调整键盘内容表面尺寸；尺寸变化时触发重新布局与版本递增。 */
    fun resizeSurface(widthDp: Float, heightDp: Float) {
        val w = widthDp.coerceAtLeast(360f)
        val h = heightDp.coerceAtLeast(240f)
        if (w == surfaceWidthDp && h == surfaceHeightDp) return
        surfaceWidthDp = w
        surfaceHeightDp = h
        version += 1
    }

    private fun currentLayout(): VirtualKeyboardGeometry.Layout =
        VirtualKeyboardGeometry.layout(surfaceWidthDp, surfaceHeightDp, state, candidates, surfaceWidthDp)

    private fun hitAt(nx: Float, ny: Float): VirtualKeyboardHit? {
        val layout = currentLayout()
        return layout.hit(nx.coerceIn(0f, 1f) * surfaceWidthDp, ny.coerceIn(0f, 1f) * surfaceHeightDp)
    }

    private fun refreshHighlights(): Boolean {
        val nextHover = pointerTracks.entries.lastOrNull { it.value.hoveredId != null }?.value?.hoveredId
        val nextPressed = pointerTracks.values.lastOrNull { it.pressed != null }?.pressed?.hoverId
        if (nextHover == hoveredId && nextPressed == pressedId) return false
        hoveredId = nextHover
        pressedId = nextPressed
        return true
    }

    fun onPointerMove(nx: Float, ny: Float, pointer: Int = 0): Boolean {
        val id = hitAt(nx, ny)?.hoverId
        val existing = pointerTracks[pointer]
        if (existing != null && existing.hoveredId == id && pointerTracks.keys.lastOrNull() == pointer) return false
        val track = existing ?: PointerTrack()
        track.hoveredId = id
        // 把最近移动的指针移到末尾，使其成为悬停视觉代表；不改变其它指针的按下状态
        pointerTracks.remove(pointer)
        pointerTracks[pointer] = track
        val changed = refreshHighlights()
        if (changed) version += 1
        return changed
    }

    fun onPointerDown(nx: Float, ny: Float, pointer: Int = 0): Boolean {
        val hit = hitAt(nx, ny)
        val track = pointerTracks.remove(pointer) ?: PointerTrack()
        track.hoveredId = hit?.hoverId
        track.pressed = hit
        pointerTracks[pointer] = track
        if (hit is VirtualKeyboardHit.Key && hit.key.action == VirtualKeyboardAction.SHIFT) {
            beginShiftHold(pointer)
        }
        refreshHighlights()
        version += 1
        return hit != null
    }

    /** 抬起指针并在同一命中项上执行动作；返回是否有按键/控件被处理。 */
    fun onPointerUp(nx: Float, ny: Float, target: KeyboardInputTarget?, pointer: Int = 0): Boolean {
        val hit = hitAt(nx, ny)
        val track = pointerTracks[pointer]
        val pressed = track?.pressed
        if (track != null) {
            track.pressed = null
            track.hoveredId = hit?.hoverId
        }
        val handled = pressed != null && hit?.hoverId == pressed.hoverId
        if (pressed != null && hit?.hoverId == pressed.hoverId) {
            applyHit(pressed, target, pointer)
        } else if (shiftHoldPointer == pointer) {
            // 按下 Shift 后滑出键面松开：取消本次握持，不触发轻点语义
            cancelShiftHold(pointer)
        }
        if (track != null && track.pressed == null && track.hoveredId == null) pointerTracks.remove(pointer)
        refreshHighlights()
        version += 1
        return handled
    }

    /** 切换目标窗口或收起弹窗时清理指针交互状态。 */
    fun clearInteraction() {
        pointerTracks.clear()
        hoveredId = null
        pressedId = null
        if (shiftHoldPointer != null) {
            if (state.shifted != shiftBeforeHold) state = state.copy(shifted = shiftBeforeHold)
            shiftHoldPointer = null
            shiftHoldConsumed = false
            shiftBeforeHold = false
        }
        version += 1
    }

    /** 收起键盘/切换目标窗口时清理输入法组合与候选（不自动 blur 系统焦点，由宿主决定）。 */
    fun resetIme(target: KeyboardInputTarget?) {
        candidates = emptyList()
        preedit = ""
        hostComposing = false
        autoPrefetchAttempted = false
        prefetchInProgress = false
        state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
        target?.clearImeComposition()
        version += 1
    }

    fun render(target: KeyboardInputTarget? = null): DisplayList {
        val bridgeLoaded = imeBridge?.loaded == true
        val focused = if (bridgeLoaded) imeFocused else true
        val chineseMode = if (bridgeLoaded) imeChineseMode else state.language == VirtualKeyboardLanguage.CHINESE
        return VirtualKeyboardCompositor.compose(
            width = surfaceWidthDp,
            height = surfaceHeightDp,
            theme = theme,
            state = state,
            candidates = candidates,
            preedit = preedit,
            chineseMode = chineseMode,
            focused = focused,
            visible = true,
            hasText = (target?.hasCommittedText == true) || preedit.isNotEmpty(),
            hoveredId = hoveredId,
            pressedId = pressedId,
            maxPanelWidth = surfaceWidthDp,
        )
    }

    // ---- 系统输入法事件（宿主轮询原生宿主后转发） ----

    fun onImeEvent(event: KeyboardImeEvent, target: KeyboardInputTarget?) {
        when (event) {
            is KeyboardImeEvent.Text -> {
                target?.commitImeText(event.text)
                target?.clearImeComposition()
                candidates = emptyList()
                preedit = ""
                hostComposing = false
                autoPrefetchAttempted = false
                state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
            }
            is KeyboardImeEvent.Composition -> {
                hostComposing = event.composing && event.text.isNotEmpty()
                if (!prefetchInProgress) autoPrefetchAttempted = false
                if (hostComposing) {
                    preedit = event.text
                    target?.setImeComposition(event.text, event.cursor)
                    if (state.shifted) state = state.copy(shifted = false)
                } else {
                    preedit = ""
                    target?.clearImeComposition()
                    candidates = emptyList()
                    state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
            }
            is KeyboardImeEvent.Candidates -> {
                val newList = event.items
                if (newList != candidates) {
                    if (!prefetchInProgress) autoPrefetchAttempted = false
                    val maxIndex = (newList.size - 1).coerceAtLeast(0)
                    state = state.copy(
                        selectedIndex = if (newList.isEmpty()) 0 else event.selection.coerceIn(0, maxIndex),
                        candidatePage = 0,
                        candidateExpanded = state.candidateExpanded && newList.isNotEmpty(),
                    )
                    candidates = newList
                }
                if (newList.isEmpty()) {
                    autoPrefetchAttempted = false
                    state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
                hostComposing = event.composing
            }
            is KeyboardImeEvent.Key -> handleHostKey(event.virtualKey, target)
            is KeyboardImeEvent.Status -> {
                imeChineseMode = event.flags and KeyboardImeEvent.STATUS_CHINESE != 0
                imeFocused = event.flags and KeyboardImeEvent.STATUS_FOCUSED != 0
                if (event.imeName.isNotEmpty() && event.imeName != imeName) {
                    imeName = event.imeName
                    state = state.copy(inputMethodLabel = shortImeLabel(imeName))
                }
                if (!imeFocused) {
                    hostComposing = false
                    preedit = ""
                    candidates = emptyList()
                    autoPrefetchAttempted = false
                    target?.clearImeComposition()
                    state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
            }
        }
        version += 1
    }

    private fun shortImeLabel(name: String): String = when {
        name.contains("搜狗") -> "搜狗"
        name.contains("微软") -> "微软"
        name.isNotEmpty() -> name.take(4)
        else -> "输入法"
    }

    private fun handleHostKey(vk: Int, target: KeyboardInputTarget?) {
        val composing = isComposingState()
        when (vk) {
            in '1'.code..'9'.code -> {
                if (composing) {
                    val index = visibleCandidateBase() + (vk - '1'.code)
                    if (isCandidateVisible(index)) commitCandidate(index, target)
                }
            }
            VK_ESCAPE -> {
                if (composing) cancelCompositionByUser(target) else target?.onKeyEscape()
            }
            VK_SPACE, VK_RETURN -> {
                if (composing) {
                    if (vk == VK_RETURN) commitRawPreeditOnEnter(target) else commitSelectedCandidate(target)
                } else if (vk == VK_RETURN) {
                    target?.onKeyEnter()
                } else {
                    target?.insertText(" ")
                }
            }
            VK_TAB -> {
                if (composing) cancelCompositionByUser(target)
                target?.focusNextTextField()
            }
            VK_BACK -> if (!composing) target?.onKeyBackspace()
            VK_LEFT -> if (composing) moveCandidateSelection(-1) else target?.moveCaret(-1)
            VK_RIGHT -> if (composing) moveCandidateSelection(1) else target?.moveCaret(1)
            VK_UP -> if (composing && state.candidateExpanded) {
                moveCandidateSelection(-VirtualKeyboardMetrics.EXPANDED_COLUMNS)
            }
            VK_DOWN -> if (composing && state.candidateExpanded) {
                moveCandidateSelection(VirtualKeyboardMetrics.EXPANDED_COLUMNS)
            }
            VK_HOME -> if (!composing) target?.onKeyHome()
            VK_END -> if (!composing) target?.onKeyEnd()
            VK_DELETE -> if (!composing) target?.onKeyDelete()
        }
    }

    // ---- 键盘动作 ----

    private fun applyHit(hit: VirtualKeyboardHit, target: KeyboardInputTarget?, pointer: Int = 0) {
        if (shiftHoldPointer != null &&
            !(hit is VirtualKeyboardHit.Key && hit.key.action == VirtualKeyboardAction.SHIFT)
        ) {
            shiftHoldConsumed = true
        }
        if (hit is VirtualKeyboardHit.Key && hit.key.action != VirtualKeyboardAction.TOGGLE_WINDOW_CHROME &&
            hit.key.action != VirtualKeyboardAction.ESCAPE
        ) {
            ensureImeFocus(target)
        }
        when (hit) {
            is VirtualKeyboardHit.Key -> applyKey(hit.key, target, pointer)
            is VirtualKeyboardHit.Candidate -> {
                ensureImeFocus(target)
                commitCandidate(hit.index, target)
            }
            is VirtualKeyboardHit.Category -> {
                state = state.copy(symbolCategory = hit.index.coerceIn(0, SymbolCategory.entries.lastIndex))
            }
            is VirtualKeyboardHit.Control -> executeControl(hit.control, target)
        }
        version += 1
    }

    private fun executeControl(control: KeyboardControl, target: KeyboardInputTarget?) {
        when (control) {
            KeyboardControl.TOP_BUTTON -> {
                when {
                    state.candidateExpanded -> {
                        val maxCollapsed = (collapsedVisibleCount() - 1).coerceAtLeast(0)
                        state = state.copy(
                            candidateExpanded = false,
                            candidatePage = 0,
                            selectedIndex = state.selectedIndex.coerceIn(0, maxCollapsed),
                        )
                    }
                    state.page == VirtualKeyboardPage.LETTERS && candidates.isNotEmpty() -> {
                        ensureImeFocus(target)
                        if (imeBridge?.loaded == true && imeBridge.focused) prefetchCandidatesNow()
                        val page = state.selectedIndex / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
                        state = state.copy(candidateExpanded = true, candidatePage = page)
                    }
                    else -> target?.clearFocus()
                }
            }
            KeyboardControl.CANDIDATE_PREV -> {
                if (state.candidatePage > 0) state = state.copy(candidatePage = state.candidatePage - 1)
            }
            KeyboardControl.CANDIDATE_NEXT -> {
                if (state.candidatePage < candidatePageCount() - 1) {
                    state = state.copy(candidatePage = state.candidatePage + 1)
                }
            }
        }
    }

    private fun applyKey(key: VirtualKey, target: KeyboardInputTarget?, pointer: Int = 0) {
        when (key.action) {
            VirtualKeyboardAction.CHARACTER -> handleCharacterKey(key.text, target)
            VirtualKeyboardAction.SPACE -> {
                if (isComposingState()) commitSelectedCandidate(target) else target?.insertText(" ")
            }
            VirtualKeyboardAction.BACKSPACE -> {
                if (isComposingState()) {
                    if (imeBridge?.loaded == true && imeBridge.focused) imeBridge.injectKey(VK_BACK)
                    else target?.onKeyBackspace()
                } else {
                    target?.onKeyBackspace()
                }
            }
            VirtualKeyboardAction.ENTER -> {
                if (isComposingState()) commitRawPreeditOnEnter(target) else target?.onKeyEnter()
            }
            VirtualKeyboardAction.ESCAPE -> {
                if (isComposingState()) cancelCompositionByUser(target) else target?.onKeyEscape()
            }
            VirtualKeyboardAction.TAB -> {
                if (isComposingState()) cancelCompositionByUser(target)
                target?.focusNextTextField()
            }
            VirtualKeyboardAction.DELETE -> {
                if (isComposingState()) {
                    if (imeBridge?.loaded == true && imeBridge.focused) imeBridge.injectKey(VK_DELETE)
                    else target?.onKeyDelete()
                } else {
                    target?.onKeyDelete()
                }
            }
            VirtualKeyboardAction.MOVE_LEFT -> moveCaretOrCandidate(-1, target)
            VirtualKeyboardAction.MOVE_RIGHT -> moveCaretOrCandidate(1, target)
            VirtualKeyboardAction.MOVE_UP -> if (isComposingState() && state.candidateExpanded) {
                moveCandidateSelection(-VirtualKeyboardMetrics.EXPANDED_COLUMNS)
            }
            VirtualKeyboardAction.MOVE_DOWN -> if (isComposingState() && state.candidateExpanded) {
                moveCandidateSelection(VirtualKeyboardMetrics.EXPANDED_COLUMNS)
            }
            VirtualKeyboardAction.SHIFT -> applyShiftRelease(pointer, target)
            VirtualKeyboardAction.CAPS_LOCK -> state = state.copy(capsLocked = !state.capsLocked)
            VirtualKeyboardAction.SYMBOLS, VirtualKeyboardAction.SWITCH_PAGE -> {
                if (state.page == VirtualKeyboardPage.SYMBOLS) {
                    state = state.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
                } else {
                    if (isComposingState()) cancelCompositionByUser(target)
                    state = state.copy(
                        page = VirtualKeyboardPage.SYMBOLS,
                        symbolCategory = 0,
                        shifted = false,
                        candidateExpanded = false,
                        candidatePage = 0,
                    )
                }
            }
            VirtualKeyboardAction.NUMBER_PAGE -> {
                if (state.page == VirtualKeyboardPage.NUMBER) {
                    state = state.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
                } else {
                    if (isComposingState()) cancelCompositionByUser(target)
                    state = state.copy(
                        page = VirtualKeyboardPage.NUMBER,
                        shifted = false,
                        candidateExpanded = false,
                        candidatePage = 0,
                        selectedIndex = 0,
                    )
                }
            }
            VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK -> state = state.copy(symbolLocked = !state.symbolLocked)
            VirtualKeyboardAction.SWITCH_LANGUAGE -> switchLanguage(target)
            VirtualKeyboardAction.TOGGLE_WINDOW_CHROME -> {
                state = state.copy(windowChromeVisible = !state.windowChromeVisible)
            }
            VirtualKeyboardAction.SWITCH_INPUT_METHOD,
            VirtualKeyboardAction.VOICE,
            VirtualKeyboardAction.MODIFIER ->
                Unit
        }
        if (key.action != VirtualKeyboardAction.SHIFT &&
            key.action != VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK &&
            key.action != VirtualKeyboardAction.CAPS_LOCK &&
            state.shifted &&
            shiftHoldPointer == null
        ) {
            state = state.copy(shifted = false)
        }
    }

    private fun handleCharacterKey(text: String, target: KeyboardInputTarget?) {
        if (text.isEmpty()) return
        ensureImeFocus(target)
        val allowChineseIme = target?.acceptsChineseIme ?: true
        val fromSymbols = state.page == VirtualKeyboardPage.SYMBOLS
        val composing = isComposingState()
        if (composing && !fromSymbols && text.length == 1 && text[0] in '1'..'9') {
            val index = visibleCandidateBase() + (text[0] - '1')
            if (isCandidateVisible(index)) {
                commitCandidate(index, target)
                return
            }
        }
        val isLowerLetter = text.length == 1 && text[0] in 'a'..'z'
        val bridge = imeBridge
        if (!fromSymbols && allowChineseIme && bridge != null && bridge.loaded && bridge.focused &&
            bridge.chineseMode && state.language == VirtualKeyboardLanguage.CHINESE && isLowerLetter
        ) {
            // 中文模式下字母键交给系统输入法组合（与实体键盘同一路径）
            bridge.injectKey(text[0].uppercaseChar().code)
        } else {
            if (composing) {
                if (candidates.isNotEmpty()) commitSelectedCandidate(target) else cancelCompositionByUser(target)
            }
            target?.insertText(text)
            if (fromSymbols) {
                if (!state.symbolLocked) state = state.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
            }
        }
        if (state.shifted && shiftHoldPointer == null) state = state.copy(shifted = false)
    }

    private fun switchLanguage(target: KeyboardInputTarget?) {
        if (target != null && !target.acceptsChineseIme) return
        val next = if (state.language == VirtualKeyboardLanguage.CHINESE) {
            VirtualKeyboardLanguage.ENGLISH
        } else {
            VirtualKeyboardLanguage.CHINESE
        }
        if (isComposingState()) cancelCompositionByUser(target)
        state = state.copy(
            language = next,
            shifted = false,
            capsLocked = false,
            page = VirtualKeyboardPage.LETTERS,
            candidateExpanded = false,
        )
        if (next == VirtualKeyboardLanguage.CHINESE) ensureChineseInput(target)
    }

    private fun beginShiftHold(pointer: Int) {
        if (shiftHoldPointer != null) return
        shiftHoldPointer = pointer
        shiftHoldConsumed = false
        shiftBeforeHold = state.shifted
        // 按下即临时上档，使另一指针能立刻按出大写/上档符号
        state = state.copy(shifted = true)
    }

    private fun cancelShiftHold(pointer: Int) {
        if (shiftHoldPointer != pointer) return
        if (state.shifted != shiftBeforeHold) state = state.copy(shifted = shiftBeforeHold)
        shiftHoldPointer = null
        shiftHoldConsumed = false
        shiftBeforeHold = false
    }

    private fun applyShiftRelease(pointer: Int, target: KeyboardInputTarget?) {
        val holdPointer = shiftHoldPointer
        if (holdPointer != null) {
            if (holdPointer != pointer) return
            val consumed = shiftHoldConsumed
            val before = shiftBeforeHold
            shiftHoldPointer = null
            shiftHoldConsumed = false
            shiftBeforeHold = false
            if (consumed) {
                // 握持期间已经消费过上档：松开只清理临时状态，不触发轻点切换语言/IME
                state = state.copy(shifted = false)
                return
            }
            state = state.copy(shifted = before)
        }
        handleShiftTap(target)
    }

    private fun handleShiftTap(target: KeyboardInputTarget?) {
        state = state.copy(shifted = false)
        val allowChineseIme = target?.acceptsChineseIme ?: true
        if (!allowChineseIme) {
            state = state.copy(shifted = true)
            return
        }
        val bridge = imeBridge
        if (state.language == VirtualKeyboardLanguage.ENGLISH) {
            if (isComposingState()) cancelCompositionByUser(target)
            state = state.copy(
                language = VirtualKeyboardLanguage.CHINESE,
                shifted = false,
                capsLocked = false,
                page = VirtualKeyboardPage.LETTERS,
            )
            ensureChineseInput(target)
            return
        }
        if (bridge?.loaded == true) {
            ensureImeFocus(target)
            if (bridge.focused) {
                state = state.copy(capsLocked = false)
                bridge.injectKey(VK_SHIFT)
                return
            }
        }
        state = state.copy(shifted = !state.shifted)
    }

    private fun ensureImeFocus(target: KeyboardInputTarget?) {
        val bridge = imeBridge ?: return
        if (!bridge.loaded) return
        if (target != null && !target.acceptsChineseIme) {
            if (bridge.focused) bridge.blur()
            return
        }
        if (!bridge.focused) {
            // 只重新接管焦点；是否中文模式由系统输入法自身状态决定（Shift 键可显式切换中/英）
            bridge.focus()
        }
    }

    private fun ensureChineseInput(target: KeyboardInputTarget?) {
        val bridge = imeBridge ?: return
        if (!bridge.loaded) return
        ensureImeFocus(target)
        if (bridge.focused && !bridge.chineseMode) bridge.injectKey(VK_SHIFT)
    }

    private fun moveCaretOrCandidate(delta: Int, target: KeyboardInputTarget?) {
        if (isComposingState()) moveCandidateSelection(delta) else target?.moveCaret(delta)
    }

    private fun isComposingState(): Boolean = preedit.isNotEmpty() || candidates.isNotEmpty() || hostComposing

    private fun visibleCandidateBase(): Int =
        if (state.candidateExpanded) {
            state.candidatePage.coerceAtLeast(0) * VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
        } else {
            0
        }

    private fun collapsedVisibleCount(): Int {
        if (candidates.isEmpty()) return 0
        return currentLayout().collapsedCandidates.size
    }

    private fun visibleCandidateCount(): Int {
        if (candidates.isEmpty()) return 0
        return if (state.candidateExpanded) {
            (candidates.size - visibleCandidateBase()).coerceIn(0, VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE)
        } else {
            collapsedVisibleCount()
        }
    }

    private fun isCandidateVisible(index: Int): Boolean {
        val base = visibleCandidateBase()
        return index >= base && index < base + visibleCandidateCount()
    }

    private fun candidatePageCount(): Int {
        if (candidates.isEmpty()) return 1
        return (candidates.size + VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE - 1) / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
    }

    private fun moveCandidateSelection(delta: Int) {
        if (candidates.isEmpty()) return
        if (state.candidateExpanded) {
            if (delta == -1 || delta == 1) {
                val next = (state.selectedIndex + delta).coerceIn(0, candidates.size - 1)
                state = state.copy(
                    selectedIndex = next,
                    candidatePage = next / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE,
                )
            } else {
                val base = visibleCandidateBase()
                val count = visibleCandidateCount().coerceAtLeast(1)
                val nextInPage = ((state.selectedIndex - base) + delta).coerceIn(0, count - 1)
                state = state.copy(selectedIndex = base + nextInPage)
            }
        } else {
            val maxIndex = (collapsedVisibleCount() - 1).coerceAtLeast(0)
            state = state.copy(selectedIndex = (state.selectedIndex + delta).coerceIn(0, maxIndex))
        }
    }

    private fun prefetchCandidatesNow(): Boolean {
        val bridge = imeBridge ?: return false
        if (prefetchInProgress || !bridge.loaded || !bridge.focused) return false
        prefetchInProgress = true
        autoPrefetchAttempted = true
        return try {
            bridge.prefetchCandidates(MAX_PREFETCH_PAGES)
            true
        } finally {
            prefetchInProgress = false
        }
    }

    private fun commitCandidate(index: Int, target: KeyboardInputTarget?) {
        val text = candidates.getOrNull(index) ?: return
        val bridge = imeBridge
        if (bridge != null && bridge.loaded && bridge.focused && bridge.selectCandidate(index)) {
            state = state.copy(selectedIndex = index)
            return
        }
        if (bridge != null && bridge.loaded && bridge.focused) bridge.cancelComposition()
        hostComposing = false
        candidates = emptyList()
        preedit = ""
        state = state.copy(
            candidateExpanded = false,
            candidatePage = 0,
            selectedIndex = 0,
            shifted = false,
        )
        target?.commitImeText(text)
    }

    private fun commitSelectedCandidate(target: KeyboardInputTarget?) {
        if (candidates.isNotEmpty()) {
            val index = state.selectedIndex.coerceIn(0, candidates.size - 1)
            commitCandidate(index, target)
            return
        }
        val raw = preedit
        if (raw.isNotEmpty()) {
            if (imeBridge?.loaded == true && imeBridge.focused) imeBridge.cancelComposition()
            hostComposing = false
            target?.commitImeText(raw)
        }
    }

    private fun commitRawPreeditOnEnter(target: KeyboardInputTarget?) {
        val raw = preedit
        if (imeBridge?.loaded == true && imeBridge.focused) imeBridge.cancelComposition()
        hostComposing = false
        candidates = emptyList()
        preedit = ""
        autoPrefetchAttempted = false
        state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
        if (raw.isNotEmpty()) target?.commitImeText(raw) else target?.clearImeComposition()
    }

    private fun cancelCompositionByUser(target: KeyboardInputTarget?) {
        if (imeBridge?.loaded == true && imeBridge.focused) imeBridge.cancelComposition()
        hostComposing = false
        preedit = ""
        autoPrefetchAttempted = false
        target?.clearImeComposition()
        candidates = emptyList()
        state = state.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
    }
}
