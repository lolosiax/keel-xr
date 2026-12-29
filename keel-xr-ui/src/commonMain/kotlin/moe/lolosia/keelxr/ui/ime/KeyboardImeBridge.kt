package moe.lolosia.keelxr.ui.ime

/**
 * XR 键盘弹窗使用的系统输入法桥接口。原生宿主（IMM32/TSF 隐藏窗口）在插件侧实现，
 * keel-xr-ui 只负责按虚拟键盘按键驱动注入/选词/取消，不直接依赖平台 API。
 */
interface KeyboardImeBridge {
    val loaded: Boolean
    val focused: Boolean
    val chineseMode: Boolean

    fun focus()
    fun blur()
    fun cancelComposition()
    /** 选当前页或预取后的跨页扁平候选；返回是否成功交给系统 IME 提交。 */
    fun selectCandidate(index: Int): Boolean
    /** 预取后续候选页（结果经 CANDIDATES 事件回传）。 */
    fun prefetchCandidates(maxPages: Int)
    /** 向隐藏宿主注入虚拟键（字母交给输入法组合，Shift/退格等由输入法处理）。 */
    fun injectKey(vk: Int)
}
