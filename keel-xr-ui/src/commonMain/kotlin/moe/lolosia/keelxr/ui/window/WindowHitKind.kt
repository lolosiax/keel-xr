package moe.lolosia.keelxr.ui.window

/** 窗口命中语义（对应 Windows 的 WM_NCHITTEST 结果）。 */
enum class WindowHitKind {
    /** 未命中任何窗口区域（表面外或窗口已隐藏）。 */
    NONE,
    /** 内容区：操作态下转发给拥有者 UiRuntime。 */
    CONTENT,
    /** 卡片/标题等窗口本体空白：消费事件并激活窗口，但不转发内容。 */
    CARD,
    /** 胶囊按钮。 */
    CAPSULE_BUTTON,
    /** 扩展工具栏按钮。 */
    EXT_BUTTON,
    /** 纵向 DPI 滑条。 */
    DPI_TRACK,
    /** 右下角缩放按钮。 */
    RESIZE,
    /** 底部操作条透明空白 / DPI 列空白：点击退出操作模式。 */
    BLANK,
}
