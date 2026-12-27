package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 单个插件的轮盘声明：接入模式、槽位列表与可选主题 token（不可硬编码颜色）。 */
@Serializable
data class WheelDeclaration(
    val pluginId: String,
    val mode: WheelHostMode = WheelHostMode.SYSTEM_SLOTS,
    val slots: List<WheelSlot> = emptyList(),
    val themeOverrideToken: String? = null,
)
