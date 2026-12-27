package moe.lolosia.keelxr.ui.window

/** 控制胶囊/扩展工具栏中的图标按钮。 */
enum class WindowChromeButton {
    /** 设置（P1 设置对话框入口）。 */
    SETTINGS,
    /** 跟随视线 / 锁定世界坐标。 */
    PLACEMENT,
    /** 坐标轴（假 3D 变换手柄，P2）。 */
    AXES,
    /** 锁定 / 解除锁定位置。 */
    LOCK,
    /** 长胶囊：按住拖动位置。 */
    MOVE,
    /** 关闭窗口。 */
    CLOSE,
}
