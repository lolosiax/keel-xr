package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 外部窗口拥有者上报的文本输入焦点状态（经 Messenger channel `keel-xr/window-text-input`）。
 * 宿主据此判断是否为该外部窗口弹出 3D 虚拟键盘 Overlay，并把键盘按键转发回拥有者。
 */
@Serializable
data class WindowTextInputState(
    val key: String = "",
    val focused: Boolean = false,
)
