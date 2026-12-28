package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot

/** 系统轮盘的固定形态常量与内置标识；尺寸与几何沿用 vrc-panel 双层轮盘，样式仍由主题驱动。 */
object WheelDefaults {
    const val SYSTEM_PLUGIN_ID = "keel-xr.system"
    const val OPERATE_SLOT_ID = "keel-xr.system.operate"
    const val OPERATE_ACTION = "window.operate.toggle"
    const val OPERATE_ICON = "window-operate"
    const val WHEEL_OVERLAY_KEY = "keel-xr.system.wheel"

    /** 轮盘作为独立 Overlay 的表面尺寸（dp，与 vrc-panel 逻辑盘面一致）与物理宽度（米）。 */
    const val SURFACE_WIDTH_DP = 768f
    const val SURFACE_HEIGHT_DP = 768f
    const val WHEEL_WIDTH_METERS = 0.54f
    const val WHEEL_FORWARD_METERS = 0.62f

    const val CENTER = 384f
    const val BACKDROP_RADIUS = 366f
    const val INNER_PLATE_RADIUS = 250f
    const val HUB_RADIUS = 90f

    /** 内层 8 主扇区与外层 16 子菜单槽位。 */
    const val SLOT_RADIUS = 165f
    const val OUTER_RADIUS = 318f
    const val ROOT_CARD_WIDTH = 152f
    const val ROOT_CARD_HEIGHT = 58f
    const val ROOT_CARD_CORNER = 29f
    const val OUTER_CARD_WIDTH = 128f
    const val OUTER_CARD_HEIGHT = 68f
    const val OUTER_CARD_CORNER = 34f

    /** 选区阈值：进入主菜单层/触发外层子菜单与退出滞回（与 vrc-panel 一致）。 */
    const val SELECT_ENTER_RADIUS = 165f
    const val SELECT_EXIT_RADIUS = 120f
    const val OUTER_ENGAGE_RADIUS = 255f
    const val OUTER_RELEASE_RADIUS = 249f

    const val DEAD_ZONE_RADIUS = 112f
    const val SLOT_WIDTH = ROOT_CARD_WIDTH
    const val SLOT_HEIGHT = ROOT_CARD_HEIGHT
    const val SLOT_CORNER = ROOT_CARD_CORNER
    const val SECTOR_HALF_ANGLE_DEG = 44f

    const val SLOT_TITLE_FONT = 12.5f
    const val OUTER_TITLE_FONT = 11.5f
    const val HUB_TITLE_FONT = 16f
    const val HINT_FONT = 11.5f

    /** 系统内置的「只读模式」槽位：固定在左扇区（180°），默认交互态下选中切入只读，再选恢复交互。 */
    fun operateSlot(): WheelSlot = WheelSlot(
        id = OPERATE_SLOT_ID,
        pluginId = SYSTEM_PLUGIN_ID,
        title = "只读模式",
        sector = WheelSector.LEFT,
        iconId = OPERATE_ICON,
        order = 0,
        action = OPERATE_ACTION,
    )
}
