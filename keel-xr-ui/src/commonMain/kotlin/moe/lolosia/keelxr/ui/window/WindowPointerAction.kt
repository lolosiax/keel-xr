package moe.lolosia.keelxr.ui.window

/** 指针事件被窗口管理器处理后的去向。 */
enum class WindowPointerAction {
    /** 丢弃（只读态 / 未知窗口 / 悬停等无需转发）。 */
    IGNORE,
    /** 内容区事件：操作态下转发给拥有者 UiRuntime。 */
    CONTENT,
    /** 边框控件消费（按钮/拖拽/卡片空白）。 */
    CHROME,
    /** 透明操作区空白：按下并抬起退出操作模式。 */
    BLANK,
}
