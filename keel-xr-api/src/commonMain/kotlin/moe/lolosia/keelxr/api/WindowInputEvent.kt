package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 内容区输入事件（经 Messenger channel `keel-xr/window-input` 发回窗口拥有者）。
 * [x]/[y] 为窗口表面 0..1 归一化坐标；键盘事件只用 [codepoint]。
 */
@Serializable
data class WindowInputEvent(
    val type: WindowInputType,
    val key: String = "",
    val seq: Long = 0L,
    val x: Float = 0f,
    val y: Float = 0f,
    val button: Int = 0,
    val codepoint: Int = 0,
    val wheelDelta: Float = 0f,
)
