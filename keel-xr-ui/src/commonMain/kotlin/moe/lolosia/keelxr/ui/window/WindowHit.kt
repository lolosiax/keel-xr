package moe.lolosia.keelxr.ui.window

/** 命中结果：语义区域 + 命中的按钮（仅按钮类命中非空）。 */
data class WindowHit(
    val kind: WindowHitKind = WindowHitKind.NONE,
    val button: WindowChromeButton? = null,
) {
    companion object {
        val None: WindowHit = WindowHit(WindowHitKind.NONE)
        val Content: WindowHit = WindowHit(WindowHitKind.CONTENT)
        val Card: WindowHit = WindowHit(WindowHitKind.CARD)
        val Blank: WindowHit = WindowHit(WindowHitKind.BLANK)
    }
}
