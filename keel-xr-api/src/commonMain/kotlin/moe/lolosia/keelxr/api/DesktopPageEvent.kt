package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 桌面主面板页面事件：经 Messenger channel `keel-xr/desktop-page-event` 发给页面拥有者；
 * [widthDp]/[heightDp] 为当前内容区逻辑尺寸。
 */
@Serializable
data class DesktopPageEvent(
    val type: DesktopPageEventType,
    val pageKey: String,
    val widthDp: Float = 0f,
    val heightDp: Float = 0f,
)
