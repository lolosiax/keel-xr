package moe.lolosia.keelxr.ui.runtime

/**
 * 多页容器/页内路由的小型状态助手：只把当前页与返回栈写进 [UiStateHolder]，
 * 页面重建时无需保留实例，桌面主面板与 VR 独立窗口可复用同一套导航状态。
 */
class UiNavigator(
    private val state: UiStateHolder,
    private val key: String = "navigator",
) {
    private val currentKey: String get() = "$key.current"
    private val stackKey: String get() = "$key.stack"

    fun current(default: String = ""): String {
        val stored = state.text(currentKey, "")
        if (stored.isEmpty() && default.isNotEmpty()) {
            state.setText(currentKey, default)
            return default
        }
        return stored
    }

    fun isSelected(pageId: String, default: String = ""): Boolean = current(default) == pageId

    /** 直接切换当前页（不压栈）。 */
    fun select(pageId: String) {
        state.setText(currentKey, pageId)
    }

    /** 记录当前页并切换到新页，供返回栈使用。 */
    fun push(pageId: String, default: String = "") {
        val currentPage = current(default)
        if (currentPage.isNotEmpty() && currentPage != pageId) {
            val stack = parseStack()
            if (stack.lastOrNull() != currentPage) stack.add(currentPage)
            state.setText(stackKey, stack.joinToString(SEPARATOR))
        }
        state.setText(currentKey, pageId)
    }

    /** 返回上一页；栈空时返回 false。 */
    fun back(): Boolean {
        val stack = parseStack()
        val previous = stack.removeLastOrNull() ?: return false
        state.setText(stackKey, stack.joinToString(SEPARATOR))
        state.setText(currentKey, previous)
        return true
    }

    fun clearHistory() {
        state.setText(stackKey, "")
    }

    private fun parseStack(): MutableList<String> {
        val raw = state.text(stackKey, "")
        if (raw.isEmpty()) return mutableListOf()
        return raw.split(SEPARATOR).filter { it.isNotEmpty() }.toMutableList()
    }

    private companion object {
        const val SEPARATOR = "\u001F"
    }
}
