package moe.lolosia.keelxr.plugin

import moe.lolosia.keelxr.ui.ime.KeyboardImeBridge

/** 把插件持有的 [ImeHostApi] 适配为 keel-xr-ui 的 [KeyboardImeBridge]。 */
internal class ImeBridgeAdapter(private val apiProvider: () -> ImeHostApi?) : KeyboardImeBridge {

    private val api: ImeHostApi? get() = apiProvider()

    override val loaded: Boolean get() = api != null
    override val focused: Boolean get() = api?.isFocused() == true
    override val chineseMode: Boolean get() = api?.isChineseMode() == true

    override fun focus() {
        api?.focus()
    }

    override fun blur() {
        api?.blur()
    }

    override fun cancelComposition() {
        api?.cancelComposition()
    }

    override fun selectCandidate(index: Int): Boolean = api?.selectCandidate(index) == 0

    override fun prefetchCandidates(maxPages: Int) {
        api?.prefetchCandidates(maxPages)
    }

    override fun injectKey(vk: Int) {
        api?.injectKey(vk)
    }
}
