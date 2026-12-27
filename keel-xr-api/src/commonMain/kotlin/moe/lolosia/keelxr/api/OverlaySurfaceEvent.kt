package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 悬浮窗口回传给所属插件的交互事件。
 *
 * [type] 为 `action` / `pointer` / `touch` / `input`；[x]/[y] 为 0~1 归一化坐标；
 * [state] 对 touch 取 [OverlayTouchState.cValue]，对 input 表示按键按下状态。
 */
@Serializable
data class OverlaySurfaceEvent(
    val type: String = "",
    val key: String = "",
    val action: String = "",
    val arg: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val state: Int = 0,
)
