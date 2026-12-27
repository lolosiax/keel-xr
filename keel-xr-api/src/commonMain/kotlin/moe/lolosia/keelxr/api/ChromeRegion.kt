package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 自定义边框的功能区声明；[frame] 为 [WindowFrame.CUSTOM] 时由运行时按 z 序命中。 */
@Serializable
data class ChromeRegion(
    val id: String,
    val kind: ChromeRegionKind,
    val rect: WindowNormRect = WindowNormRect(),
    val tooltip: String = "",
    val iconId: String = "",
    val command: String = "",
)
