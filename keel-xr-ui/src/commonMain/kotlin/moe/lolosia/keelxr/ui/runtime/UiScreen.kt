package moe.lolosia.keelxr.ui.runtime

/** 页面定义：每次重建调用 [build]，从 [UiRuntime] 读取主题/尺寸档/状态。 */
interface UiScreen {
    fun build(ui: UiScope, runtime: UiRuntime)
}
