package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 轮盘槽位（行为）：插件把一个可触发行为注册到某个方向扇区或显式角度。
 * 同一时刻每个扇区只绑定一个槽位；隐藏槽位不占位，禁用槽位保留显示但不可触发。
 */
@Serializable
data class WheelSlot(
    val id: String,
    val pluginId: String = "",
    val title: String = "",
    val sector: WheelSector? = null,
    val angleDeg: Float? = null,
    val iconId: String? = null,
    val colorToken: String? = null,
    val order: Int = 0,
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val action: String = "",
    val payload: String = "",
    /** 二级及更深子菜单：非空时选中该槽位进入子菜单，而不是直接触发 [action]。 */
    val children: List<WheelSlot> = emptyList(),
)
