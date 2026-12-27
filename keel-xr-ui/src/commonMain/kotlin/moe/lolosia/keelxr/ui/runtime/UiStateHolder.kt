package moe.lolosia.keelxr.ui.runtime

/** 页面状态容器：只存原始值，变更后由 [UiRuntime] 触发整树重建（首版规模下足够快）。 */
class UiStateHolder {
    private val texts = mutableMapOf<String, String>()
    private val flags = mutableMapOf<String, Boolean>()
    private val numbers = mutableMapOf<String, Float>()

    fun text(key: String, default: String = ""): String = texts[key] ?: default
    fun setText(key: String, value: String) {
        texts[key] = value
    }

    fun flag(key: String, default: Boolean = false): Boolean = flags[key] ?: default
    fun setFlag(key: String, value: Boolean) {
        flags[key] = value
    }

    fun number(key: String, default: Float = 0f): Float = numbers[key] ?: default
    fun setNumber(key: String, value: Float) {
        numbers[key] = value
    }
}
