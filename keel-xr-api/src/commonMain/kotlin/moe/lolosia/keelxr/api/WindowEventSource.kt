package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口状态变化来源：用户操作、设置对话框、插件声明更新或系统策略（如 LOD）。 */
@Serializable
enum class WindowEventSource {
    USER,
    SETTINGS,
    PLUGIN,
    SYSTEM,
}
