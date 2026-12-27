package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot

/** 系统轮盘的固定形态常量与内置标识；布局不随主题变化，只随主题取色。 */
object WheelDefaults {
    const val SYSTEM_PLUGIN_ID = "keel-xr.system"
    const val OPERATE_SLOT_ID = "keel-xr.system.operate"
    const val OPERATE_ACTION = "window.operate.toggle"
    const val OPERATE_ICON = "window-operate"
    const val WHEEL_OVERLAY_KEY = "keel-xr.system.wheel"

    /** 轮盘作为独立 Overlay 的表面尺寸（dp）与物理宽度（米）。 */
    const val SURFACE_WIDTH_DP = 480f
    const val SURFACE_HEIGHT_DP = 480f
    const val WHEEL_WIDTH_METERS = 0.62f

    const val CENTER = 240f
    const val BACKDROP_RADIUS = 228f
    const val HUB_RADIUS = 68f
    const val SLOT_RADIUS = 156f
    const val OUTER_RADIUS = 222f
    const val DEAD_ZONE_RADIUS = 78f
    const val SLOT_WIDTH = 126f
    const val SLOT_HEIGHT = 70f
    const val SLOT_CORNER = 20f
    const val SECTOR_HALF_ANGLE_DEG = 42f

    const val SLOT_TITLE_FONT = 13f
    const val HUB_TITLE_FONT = 15f
    const val HINT_FONT = 11f

    /** 系统内置的「操作模式」槽位：固定在右扇区（0°）。 */
    fun operateSlot(): WheelSlot = WheelSlot(
        id = OPERATE_SLOT_ID,
        pluginId = SYSTEM_PLUGIN_ID,
        title = "操作模式",
        sector = WheelSector.RIGHT,
        iconId = OPERATE_ICON,
        order = 0,
        action = OPERATE_ACTION,
    )
}
