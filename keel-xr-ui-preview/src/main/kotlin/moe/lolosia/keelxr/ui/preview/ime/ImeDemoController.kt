package moe.lolosia.keelxr.ui.preview.ime

import java.awt.image.BufferedImage
import kotlin.math.min
import moe.lolosia.keelxr.ui.ime.KeyboardControl
import moe.lolosia.keelxr.ui.ime.SymbolCategory
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardAction
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardCompositor
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardGeometry
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardHit
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardMetrics
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardPage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardState
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant
import moe.lolosia.keelxr.ui.ime.VirtualKey
import moe.lolosia.keelxr.ui.runtime.InputAffinity
import moe.lolosia.keelxr.ui.runtime.KeyboardType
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
    private val keyboardVariant: VirtualKeyboardVariant = VirtualKeyboardVariant.TRADITIONAL,
    private val onExit: () -> Unit = {},
) {

    companion object {
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 800
        private const val VK_BACK = 0x08
        private const val VK_TAB = 0x09
        private const val VK_RETURN = 0x0D
        private const val VK_SHIFT = 0x10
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

    private var keyboardState: VirtualKeyboardState = VirtualKeyboardState(variant = keyboardVariant)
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
    private var activeAffinity: InputAffinity? = null
    private var userLanguage: VirtualKeyboardLanguage = VirtualKeyboardLanguage.CHINESE
    private var shiftPressedByPointer: Boolean = false
    private var autoPrefetchAttempted: Boolean = false
    private var prefetchInProgress: Boolean = false
    private var message: String = "点击输入框唤起键盘；Tab 切换下一个输入框，实体键盘和屏幕键盘都可以输入。"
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
                hasText = focusedHasText(),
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
            val hit = layout.hit(x, y)
            val hitId = hit?.hoverId
            pressedKeyboardId = hitId
            hoveredKeyboardId = hitId
            shiftPressedByPointer = hit is VirtualKeyboardHit.Key && hit.key.action == VirtualKeyboardAction.SHIFT
            if (shiftPressedByPointer) {
                // 按住 Shift 期间显示上档高亮；松开时若未按其他键则作为一次轻敲循环切换中英文。
                keyboardState = keyboardState.copy(shifted = true)
            }
            markDirty()
            return
        }
        pointerCapturedByKeyboard = false
        shiftPressedByPointer = false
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
            val wasShift = shiftPressedByPointer
            pressedKeyboardId = null
            shiftPressedByPointer = false
            if (pressed != null) {
                val hit = currentLayout()?.hit(x, y)
                when {
                    hit != null && hit.hoverId == pressed -> executeKeyboardHit(hit)
                    // 按住 Shift 时点击任意输入按键：一次性使用上档，随后自动松开 Shift，不进入自锁。
                    wasShift && hit is VirtualKeyboardHit.Key && hit.key.action != VirtualKeyboardAction.SHIFT -> {
                        keyboardState = keyboardState.copy(shifted = true)
                        if (isComposingState()) cancelCompositionByUser()
                        executeKeyboardHit(hit)
                        keyboardState = keyboardState.copy(shifted = false)
                        message = "Shift 已用于本次输入并自动松开。"
                    }
                    wasShift -> keyboardState = keyboardState.copy(shifted = false)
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
        val any = drainNativeEvents()
        if (any) {
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
        }
        val prefetched = maybeAutoPrefetchCandidates()
        if (any || prefetched) {
            syncStatusState(rebuild = true)
            markDirty()
        }
    }

    private fun drainNativeEvents(): Boolean {
        var any = false
        while (true) {
            val event = ImeHostNative.pollEvent() ?: break
            any = true
            handleNativeEvent(event)
        }
        return any
    }

    /**
     * 当已加载候选全部显示后候选条仍未填满时，自动尝试预取后续页；
     * 每次候选变化只尝试一次，宿主也已记录“无下一页”避免重复发翻页键空等。
     */
    private fun maybeAutoPrefetchCandidates(): Boolean {
        if (prefetchInProgress || autoPrefetchAttempted) return false
        if (!ImeHostNative.loaded || !nativeFocused) return false
        if (!keyboardVisible || candidates.isEmpty()) return false
        if (keyboardState.page != VirtualKeyboardPage.LETTERS || keyboardState.candidateExpanded) return false
        val layout = VirtualKeyboardGeometry.layout(width.toFloat(), height.toFloat(), keyboardState, candidates)
        if (!layout.collapsedHasRoom) return false
        return prefetchCandidatesNow()
    }

    private fun prefetchCandidatesNow(): Boolean {
        if (prefetchInProgress) return false
        prefetchInProgress = true
        autoPrefetchAttempted = true
        return try {
            val rc = ImeHostNative.prefetchCandidates(MAX_PREFETCH_PAGES)
            val any = drainNativeEvents()
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            rc == 0 || any
        } finally {
            prefetchInProgress = false
        }
    }

    private fun handleNativeEvent(event: NativeImeEvent) {
        when (event) {
            is NativeImeEvent.Text -> {
                runtime.commitImeText(event.text)
                candidates = emptyList()
                hostComposing = false
                autoPrefetchAttempted = false
                keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                runtime.clearImeComposition()
            }
            is NativeImeEvent.Composition -> {
                hostComposing = event.composing && event.text.isNotEmpty()
                if (!prefetchInProgress) autoPrefetchAttempted = false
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
                    // 预取自身触发的候选更新不重置尝试标记，防止无下一页时在事件循环里反复预取。
                    if (!prefetchInProgress) autoPrefetchAttempted = false
                    val maxIndex = (newList.size - 1).coerceAtLeast(0)
                    keyboardState = keyboardState.copy(
                        selectedIndex = if (newList.isEmpty()) 0 else event.selection.coerceIn(0, maxIndex),
                        candidatePage = 0,
                        candidateExpanded = keyboardState.candidateExpanded && newList.isNotEmpty(),
                    )
                    candidates = newList
                }
                if (newList.isEmpty()) {
                    autoPrefetchAttempted = false
                    keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                }
                hostComposing = event.composing
            }
            is NativeImeEvent.Key -> handleHostKey(event)
            is NativeImeEvent.Status -> {
                chineseMode = event.flags and NativeImeEvent.STATUS_CHINESE != 0
                nativeFocused = event.flags and NativeImeEvent.STATUS_FOCUSED != 0
                if (event.imeName.isNotEmpty() && event.imeName != imeName) {
                    imeName = event.imeName
                    keyboardState = keyboardState.copy(inputMethodLabel = shortImeLabel(imeName))
                }
                if (!nativeFocused) {
                    hostComposing = false
                    candidates = emptyList()
                    autoPrefetchAttempted = false
                    runtime.clearImeComposition()
                    keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
                    message = "系统 IME 焦点已失去；点击输入框或虚拟键盘可重新接管。"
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
                    if (vk == VK_RETURN) commitRawPreeditOnEnter() else commitSelectedCandidate()
                } else if (vk == VK_RETURN) {
                    runtime.onKeyEnter()
                    updateFocusState()
                } else {
                    runtime.insertText(" ")
                }
            }
            VK_TAB -> focusNextInputField()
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
            is VirtualKeyboardHit.Key -> {
                reacquireNativeFocusIfNeeded()
                executeKey(hit.key)
            }
            is VirtualKeyboardHit.Candidate -> {
                reacquireNativeFocusIfNeeded()
                commitCandidate(hit.index)
            }
            is VirtualKeyboardHit.Category -> selectSymbolCategory(hit.index)
            is VirtualKeyboardHit.Control -> executeControl(hit.control)
        }
    }

    private fun executeKey(key: VirtualKey) {
        when (key.action) {
            VirtualKeyboardAction.SHIFT -> handleShiftTap()
            VirtualKeyboardAction.SYMBOLS, VirtualKeyboardAction.SWITCH_PAGE -> toggleSymbolPalette()
            VirtualKeyboardAction.NUMBER_PAGE -> toggleNumberPage()
            VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK -> toggleSymbolLock()
            VirtualKeyboardAction.SWITCH_LANGUAGE -> switchLanguage()
            VirtualKeyboardAction.SWITCH_INPUT_METHOD -> switchInputMethod()
            VirtualKeyboardAction.ESCAPE -> {
                if (isComposingState()) {
                    cancelCompositionByUser()
                } else {
                    runtime.onKeyEscape()
                    updateFocusState()
                }
            }
            VirtualKeyboardAction.TAB -> focusNextInputField()
            VirtualKeyboardAction.CAPS_LOCK -> {
                val next = !keyboardState.capsLocked
                keyboardState = keyboardState.copy(capsLocked = next)
                message = if (next) "CapsLock 已锁定大写（跨字符保持，仅切换中英文/输入法时解除）。" else "CapsLock 已解除锁定。"
            }
            VirtualKeyboardAction.DELETE -> {
                if (isComposingState()) {
                    if (ImeHostNative.loaded && nativeFocused) ImeHostNative.injectKey(VK_DELETE)
                } else {
                    runtime.onKeyDelete()
                }
            }
            VirtualKeyboardAction.MOVE_LEFT -> moveCaretOrCandidate(-1)
            VirtualKeyboardAction.MOVE_RIGHT -> moveCaretOrCandidate(1)
            VirtualKeyboardAction.MOVE_UP -> {
                if (isComposingState() && keyboardState.candidateExpanded) {
                    moveCandidateSelection(-VirtualKeyboardMetrics.EXPANDED_COLUMNS)
                }
            }
            VirtualKeyboardAction.MOVE_DOWN -> {
                if (isComposingState() && keyboardState.candidateExpanded) {
                    moveCandidateSelection(VirtualKeyboardMetrics.EXPANDED_COLUMNS)
                }
            }
            VirtualKeyboardAction.VOICE -> {
                message = "语音输入尚未接入；当前可使用系统输入法、实体键盘或屏幕键盘。"
            }
            VirtualKeyboardAction.MODIFIER -> Unit
            VirtualKeyboardAction.TOGGLE_WINDOW_CHROME -> {
                keyboardState = keyboardState.copy(windowChromeVisible = !keyboardState.windowChromeVisible)
                message = if (keyboardState.windowChromeVisible) {
                    "已显示键盘窗口控件按键。"
                } else {
                    "已隐藏键盘窗口控件按键。"
                }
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
                    commitRawPreeditOnEnter()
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
        // Shift 只对紧邻的输入按键生效一次，除 Shift 自身与锁定切换外均自动松开。
        if (key.action != VirtualKeyboardAction.SHIFT &&
            key.action != VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK &&
            key.action != VirtualKeyboardAction.CAPS_LOCK &&
            keyboardState.shifted
        ) {
            keyboardState = keyboardState.copy(shifted = false)
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun focusNextInputField() {
        if (isComposingState()) cancelCompositionByUser()
        val moved = runtime.focusNextTextField()
        if (moved) {
            updateFocusState()
            val label = activeAffinity?.displayName ?: "文本"
            message = "Tab 已切换到下一个输入框（$label）。"
        } else {
            message = "当前页面没有可切换的下一个输入框。"
        }
    }

    private fun selectSymbolCategory(index: Int) {
        val clamped = index.coerceIn(0, SymbolCategory.entries.lastIndex)
        if (keyboardState.page != VirtualKeyboardPage.SYMBOLS) return
        keyboardState = keyboardState.copy(symbolCategory = clamped, shifted = false)
        message = "符号分类：${SymbolCategory.entries[clamped].title}。"
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun toggleSymbolPalette() {
        if (keyboardState.page == VirtualKeyboardPage.SYMBOLS) {
            keyboardState = keyboardState.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
            message = "已返回中英文输入页。"
            syncStatusState(rebuild = true)
            markDirty()
            return
        }
        if (isComposingState()) cancelCompositionByUser()
        keyboardState = keyboardState.copy(
            page = VirtualKeyboardPage.SYMBOLS,
            symbolCategory = 0,
            shifted = false,
            candidateExpanded = false,
            candidatePage = 0,
        )
        message = "已打开 Unicode 符号大全；顶部选择分类，点击符号后按锁定状态决定是否自动返回。"
    }

    private fun toggleNumberPage() {
        if (keyboardState.page == VirtualKeyboardPage.NUMBER) {
            keyboardState = keyboardState.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
            message = "已返回字母键盘页。"
        } else {
            if (isComposingState()) cancelCompositionByUser()
            keyboardState = keyboardState.copy(
                page = VirtualKeyboardPage.NUMBER,
                shifted = false,
                candidateExpanded = false,
                candidatePage = 0,
                selectedIndex = 0,
            )
            message = "已打开数字/符号页。"
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun toggleSymbolLock() {
        val locked = !keyboardState.symbolLocked
        keyboardState = keyboardState.copy(symbolLocked = locked, shifted = false)
        message = if (locked) {
            "符号页已锁定：输入符号后停留在当前分类。"
        } else {
            "符号页已解锁：输入一个符号后自动返回中英文输入页。"
        }
    }

    /** Shift 单次按下/松开且期间无其他按键时切换中英文输入；按住 Shift 再按键则由指针抬起逻辑一次性消费上档。 */
    private fun handleShiftTap() {
        keyboardState = keyboardState.copy(shifted = false)
        val affinity = activeAffinity ?: runtime.currentInputAffinity()
        val allowChinese = affinity?.acceptsChineseIme ?: true
        if (!allowChinese) {
            // 密码/邮箱/数字亲和不允许切回中文输入法，Shift 仅用于下一位 ASCII 字符上档。
            keyboardState = keyboardState.copy(shifted = true)
            message = "当前输入框为${affinity?.displayName ?: "直输"}亲和，Shift 仅作用于下一个字符。"
            return
        }
        if (keyboardState.language == VirtualKeyboardLanguage.ENGLISH) {
            // 从 English 布局按 Shift 循环返回中文布局并恢复中文输入模式（连续 Shift 也不会卡在英文布局）。
            if (isComposingState()) cancelCompositionByUser()
            userLanguage = VirtualKeyboardLanguage.CHINESE
            keyboardState = keyboardState.copy(
                language = VirtualKeyboardLanguage.CHINESE,
                shifted = false,
                capsLocked = false,
                page = VirtualKeyboardPage.LETTERS,
            )
            ensureNativeChineseInput()
            message = if (chineseMode) {
                "Shift 已切回中文输入；再次点击 Shift 可切到英文字母输入模式。"
            } else {
                "已切回中文布局，但系统输入法仍处于英文模式，请再点击 Shift。"
            }
            return
        }
        if (ImeHostNative.loaded && nativeFocused) {
            // 中文语言下 Shift 交给系统输入法切换中文/英文输入模式；原生宿主模拟一次带按压时长的 Shift 轻敲。
            keyboardState = keyboardState.copy(capsLocked = false)
            val before = ImeHostNative.isChineseMode()
            val rc = ImeHostNative.injectKey(VK_SHIFT)
            val changed = if (rc == 0) waitForNativeChineseMode(!before) else false
            message = when {
                rc != 0 -> "切换输入法模式失败（错误码 $rc）。"
                changed && before -> "已切换为英文字母输入模式。"
                changed && !before -> "已切换到中文输入模式。"
                else -> "已发送 Shift，但尚未收到输入法模式变化；稍候会自动刷新。"
            }
            return
        }
        // 未加载原生宿主时的兜底：在中文/English 布局之间切换。
        userLanguage = if (keyboardState.language == VirtualKeyboardLanguage.CHINESE) {
            VirtualKeyboardLanguage.ENGLISH
        } else {
            VirtualKeyboardLanguage.CHINESE
        }
        keyboardState = keyboardState.copy(language = userLanguage, shifted = false, capsLocked = false)
        message = "已通过 Shift 切换到${userLanguage.displayName}输入。"
    }

    /** 轮询宿主事件直到输入法模式达到期望值；用于 Shift 切换与语言切换后的状态同步。 */
    private fun waitForNativeChineseMode(expected: Boolean, timeoutMs: Int = 240): Boolean {
        if (!ImeHostNative.loaded) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            pollNativeEvents()
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            if (chineseMode == expected || System.currentTimeMillis() >= deadline) {
                return chineseMode == expected
            }
            Thread.sleep(15)
        }
    }

    /**
     * 隐藏宿主丢失焦点（切到其他窗口/系统抢焦点）后，用户重新操作当前输入框或虚拟键盘时恢复接管。
     * 失焦期间系统输入法可能保持或重置模式，中文布局下需要确认回到中文模式，避免只能直输英文字母。
     */
    private fun reacquireNativeFocusIfNeeded(): Boolean {
        if (!ImeHostNative.loaded) return false
        if (!keyboardVisible || !runtime.isTextInputFocused()) return false
        val affinity = runtime.currentInputAffinity() ?: activeAffinity
        if (affinity != null && !affinity.acceptsChineseIme) return false
        if (nativeFocused && ImeHostNative.isFocused()) return true
        nativeFocused = false
        hostComposing = false
        candidates = emptyList()
        runtime.clearImeComposition()
        if (keyboardState.language == VirtualKeyboardLanguage.CHINESE) {
            ensureNativeChineseInput()
        } else if (ImeHostNative.focus() == 0) {
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
        }
        if (nativeFocused) {
            keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
            message = "已重新接管系统 IME 焦点；可继续输入中文。"
        }
        return nativeFocused
    }

    /** 确保隐藏宿主持有焦点且系统输入法处于中文模式；返回当前是否处于中文模式。 */
    private fun ensureNativeChineseInput(): Boolean {
        if (!ImeHostNative.loaded) return false
        if (!nativeFocused && keyboardVisible && runtime.isTextInputFocused()) {
            ImeHostNative.focus()
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
        }
        if (nativeFocused && !ImeHostNative.isChineseMode()) {
            ImeHostNative.injectKey(VK_SHIFT)
            waitForNativeChineseMode(true)
        } else if (nativeFocused) {
            chineseMode = true
        }
        return chineseMode
    }

    private fun switchLanguage() {
        if (activeAffinity?.acceptsChineseIme == false) {
            message = "当前输入框为${activeAffinity?.displayName ?: "直输"}亲和，不启用中文输入法。"
            return
        }
        val next = if (keyboardState.language == VirtualKeyboardLanguage.CHINESE) {
            VirtualKeyboardLanguage.ENGLISH
        } else {
            VirtualKeyboardLanguage.CHINESE
        }
        if (isComposingState()) cancelCompositionByUser()
        userLanguage = next
        keyboardState = keyboardState.copy(
            language = next,
            shifted = false,
            capsLocked = false,
            page = VirtualKeyboardPage.LETTERS,
            candidateExpanded = false,
        )
        if (next == VirtualKeyboardLanguage.CHINESE) {
            ensureNativeChineseInput()
        }
        message = when (next) {
            VirtualKeyboardLanguage.CHINESE -> if (chineseMode) {
                "已切换到中文输入语言；Shift 切换输入法中文/英文模式。"
            } else {
                "已切换到中文布局，但系统输入法仍处于英文模式，请点击 Shift 恢复中文输入。"
            }
            VirtualKeyboardLanguage.ENGLISH -> "已切换到 English 键盘布局，按键直接输入 ASCII 字符。"
        }
    }

    private fun switchInputMethod() {
        val current = keyboardState.inputMethodLabel.ifBlank { shortImeLabel(imeName) }
        val options = (listOf(current) + listOf("微软", "搜狗")).distinct()
        val next = options[(options.indexOf(current).coerceAtLeast(0) + 1) % options.size]
        keyboardState = keyboardState.copy(inputMethodLabel = next, capsLocked = false, shifted = false)
        message = "输入法按钮：$next（本地演示仅切换标签；系统输入法 profile 激活待接入宿主）。"
    }

    private fun moveCaretOrCandidate(delta: Int) {
        if (isComposingState()) {
            moveCandidateSelection(delta)
        } else {
            runtime.moveCaret(delta)
        }
    }

    private fun handleCharacterKey(text: String) {
        if (text.isEmpty()) return
        reacquireNativeFocusIfNeeded()
        val affinity = activeAffinity ?: runtime.currentInputAffinity()
        val allowChineseIme = affinity?.acceptsChineseIme ?: true
        val fromSymbols = keyboardState.page == VirtualKeyboardPage.SYMBOLS
        val composing = isComposingState()
        if (composing && !fromSymbols && text.length == 1 && text[0] in '1'..'9') {
            val index = visibleCandidateBase() + (text[0] - '1')
            if (isCandidateVisible(index)) {
                commitCandidate(index)
                return
            }
        }
        val isLowerLetter = text.length == 1 && text[0] in 'a'..'z'
        if (!fromSymbols && allowChineseIme && ImeHostNative.loaded && nativeFocused && chineseMode &&
            keyboardState.language == VirtualKeyboardLanguage.CHINESE && isLowerLetter
        ) {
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
            if (fromSymbols) {
                if (keyboardState.symbolLocked) {
                    message = "已输入符号“$text”（符号页锁定，停留在当前分类）。"
                } else {
                    keyboardState = keyboardState.copy(page = VirtualKeyboardPage.LETTERS, shifted = false)
                    message = "已输入符号“$text”，已自动返回中英文输入页。"
                }
            }
        }
        if (keyboardState.shifted) keyboardState = keyboardState.copy(shifted = false)
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun executeControl(control: KeyboardControl) {
        when (control) {
            KeyboardControl.TOP_BUTTON -> {
                when {
                    keyboardState.candidateExpanded -> {
                        val maxCollapsed = (collapsedVisibleCount() - 1).coerceAtLeast(0)
                        keyboardState = keyboardState.copy(
                            candidateExpanded = false,
                            candidatePage = 0,
                            selectedIndex = keyboardState.selectedIndex.coerceIn(0, maxCollapsed),
                        )
                        message = "已收起整屏候选。"
                    }
                    keyboardState.page == VirtualKeyboardPage.LETTERS && candidates.isNotEmpty() -> {
                        // 朝右箭头仅在存在候选词时出现：展开前预取多页候选并向下铺满整屏。
                        if (ImeHostNative.loaded && nativeFocused) {
                            prefetchCandidatesNow()
                            syncStatusState(rebuild = true)
                        }
                        val page = keyboardState.selectedIndex / VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
                        keyboardState = keyboardState.copy(candidateExpanded = true, candidatePage = page)
                        message = "已向下展开整屏候选。"
                    }
                    else -> {
                        // 朝下箭头统一表示收起键盘并归还焦点（无文字或无候选词时）。
                        runtime.clearFocus()
                        updateFocusState()
                    }
                }
            }
            KeyboardControl.CANDIDATE_PREV -> {
                if (keyboardState.candidatePage > 0) {
                    keyboardState = keyboardState.copy(candidatePage = keyboardState.candidatePage - 1)
                }
            }
            KeyboardControl.CANDIDATE_NEXT -> {
                if (keyboardState.candidatePage < candidatePageCount() - 1) {
                    keyboardState = keyboardState.copy(candidatePage = keyboardState.candidatePage + 1)
                }
            }
        }
        markDirty()
    }

    /** 回车直接键入用户当前拼音/预编辑原文，不选第一个候选；空格仍用于选当前候选。 */
    private fun commitRawPreeditOnEnter() {
        val preedit = runtime.compositionText
        if (ImeHostNative.loaded && nativeFocused) ImeHostNative.cancelComposition()
        hostComposing = false
        candidates = emptyList()
        autoPrefetchAttempted = false
        keyboardState = keyboardState.copy(candidateExpanded = false, candidatePage = 0, selectedIndex = 0)
        if (preedit.isNotEmpty()) {
            runtime.commitImeText(preedit)
            message = "回车已将拼音“$preedit”直接键入输入框。"
        } else {
            runtime.clearImeComposition()
            message = "已取消组合（没有可直接键入的预编辑串）。"
        }
        syncStatusState(rebuild = true)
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
        autoPrefetchAttempted = false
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
            val maxIndex = (collapsedVisibleCount() - 1).coerceAtLeast(0)
            keyboardState = keyboardState.copy(selectedIndex = (keyboardState.selectedIndex + delta).coerceIn(0, maxIndex))
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    /** 按当前焦点输入框的亲和性切换键盘页/语言/系统 IME 焦点；数字/密码/邮箱只走直输。 */
    private fun applyFocusedAffinity(resetPage: Boolean) {
        val affinity = runtime.currentInputAffinity()
        activeAffinity = affinity
        val wantsIme = affinity?.acceptsChineseIme ?: true
        if (!wantsIme) {
            if (ImeHostNative.loaded && (nativeFocused || ImeHostNative.isFocused())) {
                ImeHostNative.blur()
            }
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            hostComposing = false
            candidates = emptyList()
            runtime.clearImeComposition()
        } else if (ImeHostNative.loaded && keyboardVisible && runtime.isTextInputFocused() && !nativeFocused) {
            ImeHostNative.focus()
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
        }
        val language = when {
            affinity?.isNumeric == true -> VirtualKeyboardLanguage.ENGLISH
            affinity != null && !wantsIme -> VirtualKeyboardLanguage.ENGLISH
            else -> userLanguage
        }
        val page = when {
            affinity?.isNumeric == true -> VirtualKeyboardPage.NUMBER
            resetPage -> VirtualKeyboardPage.LETTERS
            keyboardState.page == VirtualKeyboardPage.NUMBER -> VirtualKeyboardPage.LETTERS
            else -> keyboardState.page
        }
        keyboardState = keyboardState.copy(
            language = language,
            page = page,
            shifted = false,
            symbolCategory = if (resetPage) 0 else keyboardState.symbolCategory,
            candidateExpanded = if (resetPage) false else keyboardState.candidateExpanded,
            candidatePage = if (resetPage) 0 else keyboardState.candidatePage,
            selectedIndex = if (resetPage) 0 else keyboardState.selectedIndex,
        )
    }

    private fun updateFocusState() {
        val active = runtime.isTextInputFocused()
        val fieldId = if (active) runtime.focusedId else null
        if (active && !keyboardVisible) {
            resetKeyboardState()
            candidates = emptyList()
            hostComposing = false
            hoveredKeyboardId = null
            pressedKeyboardId = null
            pointerCapturedByKeyboard = false
            keyboardVisible = true
            lastFocusedFieldId = fieldId
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            applyFocusedAffinity(resetPage = true)
            keyboardState = keyboardState.copy(inputMethodLabel = shortImeLabel(imeName))
            val affinity = activeAffinity
            message = when {
                affinity != null && !affinity.acceptsChineseIme ->
                    "已打开${affinity.displayName}输入键盘（亲和直输，不启用中文输入法）。"
                ImeHostNative.loaded && nativeFocused ->
                    "已接管系统 IME 焦点；${affinity?.displayName ?: "文本"}输入支持实体键盘与屏幕键盘。"
                ImeHostNative.loaded ->
                    "接管系统焦点失败：${ImeHostNative.lastError.ifEmpty { "未获得焦点" }}；可用屏幕键盘英文输入。"
                else -> "原生宿主未加载；使用屏幕键盘或兜底实体键盘。"
            }
        } else if (active && fieldId != lastFocusedFieldId) {
            if (isComposingState()) cancelCompositionByUser()
            lastFocusedFieldId = fieldId
            applyFocusedAffinity(resetPage = true)
            val affinity = activeAffinity
            message = when {
                affinity != null && !affinity.acceptsChineseIme ->
                    "已聚焦${affinity.displayName}输入框：亲和直输，虚拟键盘已自动切换。"
                else -> "已聚焦${affinity?.displayName ?: "文本"}输入框；Tab 可切换到下一个输入框。"
            }
        } else if (!active && keyboardVisible) {
            if (ImeHostNative.loaded && (nativeFocused || ImeHostNative.isFocused())) {
                ImeHostNative.blur()
            }
            nativeFocused = ImeHostNative.isFocused()
            chineseMode = ImeHostNative.isChineseMode()
            candidates = emptyList()
            hostComposing = false
            activeAffinity = null
            resetKeyboardState()
            hoveredKeyboardId = null
            pressedKeyboardId = null
            pointerCapturedByKeyboard = false
            keyboardVisible = false
            lastFocusedFieldId = null
            message = "已收起键盘并归还焦点。"
        } else if (!active) {
            keyboardVisible = false
            lastFocusedFieldId = null
            activeAffinity = null
        }
        // 同一输入框在窗口/宿主失焦后重新点击时也要恢复接管，避免一直走直输英文字母。
        if (active && keyboardVisible) {
            reacquireNativeFocusIfNeeded()
        }
        syncStatusState(rebuild = true)
        markDirty()
    }

    private fun resetKeyboardState() {
        keyboardState = VirtualKeyboardState(
            variant = keyboardVariant,
            language = userLanguage,
            inputMethodLabel = shortImeLabel(imeName),
            symbolLocked = keyboardState.symbolLocked,
            capsLocked = keyboardState.capsLocked,
        )
    }

    private fun shortImeLabel(name: String): String = when {
        name.contains("搜狗") -> "搜狗"
        name.contains("微软") -> "微软"
        name.isNotEmpty() -> name.take(4)
        else -> "输入法"
    }

    private fun isComposingState(): Boolean = runtime.isComposing || candidates.isNotEmpty() || hostComposing

    private fun visibleCandidateBase(): Int =
        if (keyboardState.candidateExpanded) {
            keyboardState.candidatePage.coerceAtLeast(0) * VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE
        } else {
            0
        }

    /** 候选条当前实际装入的候选数（由几何按候选词宽度动态装满可用宽度，供数字键选词/移动选择共用）。 */
    private fun collapsedVisibleCount(): Int {
        if (candidates.isEmpty() || !keyboardVisible) return 0
        return currentLayout()?.collapsedCandidates?.size ?: 0
    }

    private fun visibleCandidateCount(): Int {
        if (candidates.isEmpty()) return 0
        return if (keyboardState.candidateExpanded) {
            min(candidates.size - visibleCandidateBase(), VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE).coerceAtLeast(0)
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

    private fun currentLayout(): VirtualKeyboardGeometry.Layout? {
        if (!keyboardVisible) return null
        return VirtualKeyboardGeometry.layout(width.toFloat(), height.toFloat(), keyboardState, candidates)
    }

    private fun isInsideKeyboard(layout: VirtualKeyboardGeometry.Layout, x: Float, y: Float): Boolean =
        layout.panel.contains(x, y) || layout.expandedPanel?.contains(x, y) == true

    /** 读取焦点输入框的最新文本状态；避免 focus 时缓存的旧值让右上角箭头判断滞后。 */
    private fun focusedHasText(): Boolean {
        val affinity = runtime.currentInputAffinity() ?: activeAffinity
        return (affinity?.hasText == true) || runtime.compositionText.isNotEmpty()
    }

    private fun syncStatusState(rebuild: Boolean) {
        val affinity = runtime.currentInputAffinity() ?: activeAffinity
        runtime.state.setFlag("ime.nativeReady", ImeHostNative.loaded)
        runtime.state.setFlag("ime.nativeFocus", nativeFocused)
        runtime.state.setFlag("ime.chinese", chineseMode)
        runtime.state.setText("ime.imeName", imeName)
        runtime.state.setText("ime.language", keyboardState.language.displayName)
        runtime.state.setText("ime.layout", keyboardState.variant.displayName)
        runtime.state.setText("ime.affinity", affinity?.displayName.orEmpty())
        runtime.state.setFlag("ime.hasText", focusedHasText())
        runtime.state.setFlag("ime.symbolLocked", keyboardState.symbolLocked)
        runtime.state.setText("ime.page", when (keyboardState.page) {
            VirtualKeyboardPage.LETTERS -> "中英文"
            VirtualKeyboardPage.SYMBOLS -> "符号"
            VirtualKeyboardPage.NUMBER -> "数字"
        })
        runtime.state.setText(
            "ime.symbolCategory",
            SymbolCategory.entries.getOrElse(keyboardState.symbolCategory.coerceIn(0, SymbolCategory.entries.lastIndex)) {
                SymbolCategory.COMMON
            }.title,
        )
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
