package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口状态事件类型；每次变化都携带完整快照，订阅者无需重放历史。 */
@Serializable
enum class WindowEventType {
    OPERATE_MODE_CHANGED,
    ACTIVE_CHANGED,
    PLACEMENT_MODE_CHANGED,
    POSITION_CHANGED,
    ROTATION_CHANGED,
    SIZE_CHANGED,
    DPI_CHANGED,
    LOD_CHANGED,
    LOCK_CHANGED,
    FOLLOW_SETTINGS_CHANGED,
    CLOSED,
}
