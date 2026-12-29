package moe.lolosia.keelxr.ui.ime

import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * XR 悬浮键盘弹窗的 UI 控制器：复用传统五排虚拟键盘的布局/几何/合成器，
 * 由 XR 宿主在活动窗口输入框获得焦点时作为独立 Overlay 弹出，并接收指针事件转发到目标输入框。
 */
class XrKeyboardPopup(
    private val theme: VrcTheme,
    val surfaceWidthDp: Float = SURFACE_WIDTH_DP,
    val surfaceHeightDp: Float = SURFACE_HEIGHT_DP,
    inputMethodLabel: String = "输入法",
) {
    companion object {
        const val SURFACE_WIDTH_DP = 1120f
        const val SURFACE_HEIGHT_DP = 450f
        const val WIDTH_METERS = 0.82f
    }

    var state: VirtualKeyboardState = VirtualKeyboardState(inputMethodLabel = inputMethodLabel)
        private set

    var hoveredId: String? = null
        private set

    var pressedId: String? = null
        private set

    /** 视觉版本号；状态、悬停或按下变化时递增，宿主据此决定是否重新提交帧。 */
    var version: Int = 0
        private set

    private var pressedHit: VirtualKeyboardHit? = null

    private fun hitAt(nx: Float, ny: Float): VirtualKeyboardHit? {
        val layout = VirtualKeyboardGeometry.layout(surfaceWidthDp, surfaceHeightDp, state, emptyList())
        return layout.hit(nx.coerceIn(0f, 1f) * surfaceWidthDp, ny.coerceIn(0f, 1f) * surfaceHeightDp)
    }

    fun onPointerMove(nx: Float, ny: Float): Boolean {
        val id = hitAt(nx, ny)?.hoverId
        if (id == hoveredId) return false
        hoveredId = id
        version += 1
        return true
    }

    fun onPointerDown(nx: Float, ny: Float): Boolean {
        val hit = hitAt(nx, ny)
        hoveredId = hit?.hoverId
        pressedId = hit?.hoverId
        pressedHit = hit
        version += 1
        return hit != null
    }

    /** 抬起指针并在同一命中项上执行动作；返回是否有按键/控件被处理。 */
    fun onPointerUp(nx: Float, ny: Float, runtime: UiRuntime?): Boolean {
        val hit = hitAt(nx, ny)
        val pressed = pressedHit
        pressedHit = null
        pressedId = null
        hoveredId = hit?.hoverId
        val handled = pressed != null && hit?.hoverId == pressed.hoverId
        if (handled && pressed != null) applyHit(pressed, runtime)
        version += 1
        return handled
    }

    /** 切换目标窗口或收起弹窗时清理指针交互状态。 */
    fun clearInteraction() {
        hoveredId = null
        pressedId = null
        pressedHit = null
        version += 1
    }

    fun render(): DisplayList = VirtualKeyboardCompositor.compose(
        width = surfaceWidthDp,
        height = surfaceHeightDp,
        theme = theme,
        state = state,
        candidates = emptyList(),
        focused = true,
        hoveredId = hoveredId,
        pressedId = pressedId,
        chineseMode = state.language == VirtualKeyboardLanguage.CHINESE,
    )

    private fun applyHit(hit: VirtualKeyboardHit, runtime: UiRuntime?) {
        when (hit) {
            is VirtualKeyboardHit.Key -> applyKey(hit.key, runtime)
            is VirtualKeyboardHit.Category -> {
                state = state.copy(symbolCategory = hit.index.coerceIn(0, SymbolCategory.entries.lastIndex))
            }
            is VirtualKeyboardHit.Candidate -> Unit
            is VirtualKeyboardHit.Control -> {
                if (hit.control == KeyboardControl.TOP_BUTTON) {
                    if (state.candidateExpanded) {
                        state = state.copy(candidateExpanded = false)
                    } else {
                        runtime?.clearFocus()
                    }
                }
            }
        }
        version += 1
    }

    private fun applyKey(key: VirtualKey, runtime: UiRuntime?) {
        when (key.action) {
            VirtualKeyboardAction.CHARACTER -> {
                val ok = runtime?.insertText(key.text) == true
                if (ok && state.shifted) state = state.copy(shifted = false)
                if (state.page == VirtualKeyboardPage.SYMBOLS && !state.symbolLocked) {
                    state = state.copy(page = VirtualKeyboardPage.LETTERS)
                }
            }
            VirtualKeyboardAction.SPACE -> runtime?.insertText(" ")
            VirtualKeyboardAction.BACKSPACE -> runtime?.onKeyBackspace()
            VirtualKeyboardAction.ENTER -> runtime?.onKeyEnter()
            VirtualKeyboardAction.ESCAPE -> runtime?.clearFocus()
            VirtualKeyboardAction.TAB -> runtime?.focusNextTextField()
            VirtualKeyboardAction.DELETE -> runtime?.onKeyDelete()
            VirtualKeyboardAction.MOVE_LEFT -> runtime?.moveCaret(-1)
            VirtualKeyboardAction.MOVE_RIGHT -> runtime?.moveCaret(1)
            VirtualKeyboardAction.SHIFT -> state = state.copy(shifted = !state.shifted)
            VirtualKeyboardAction.CAPS_LOCK -> state = state.copy(capsLocked = !state.capsLocked)
            VirtualKeyboardAction.SYMBOLS, VirtualKeyboardAction.SWITCH_PAGE -> {
                state = if (state.page == VirtualKeyboardPage.SYMBOLS) {
                    state.copy(page = VirtualKeyboardPage.LETTERS)
                } else {
                    state.copy(page = VirtualKeyboardPage.SYMBOLS, shifted = false)
                }
            }
            VirtualKeyboardAction.NUMBER_PAGE -> {
                state = if (state.page == VirtualKeyboardPage.NUMBER) {
                    state.copy(page = VirtualKeyboardPage.LETTERS)
                } else {
                    state.copy(page = VirtualKeyboardPage.NUMBER, shifted = false)
                }
            }
            VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK -> state = state.copy(symbolLocked = !state.symbolLocked)
            VirtualKeyboardAction.SWITCH_LANGUAGE -> {
                val next = if (state.language == VirtualKeyboardLanguage.CHINESE) {
                    VirtualKeyboardLanguage.ENGLISH
                } else {
                    VirtualKeyboardLanguage.CHINESE
                }
                state = state.copy(language = next, shifted = false, capsLocked = false)
            }
            VirtualKeyboardAction.SWITCH_INPUT_METHOD,
            VirtualKeyboardAction.MODIFIER,
            VirtualKeyboardAction.VOICE ->
                Unit
            VirtualKeyboardAction.MOVE_UP,
            VirtualKeyboardAction.MOVE_DOWN ->
                Unit
        }
    }
}
