package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口能力开关；锁定位置或能力关闭时对应交互禁用。 */
@Serializable
data class WindowCapabilities(
    val resizable: Boolean = true,
    val dpiAdjustable: Boolean = true,
    val movable: Boolean = true,
    val closable: Boolean = true,
    val gizmoEnabled: Boolean = true,
)
