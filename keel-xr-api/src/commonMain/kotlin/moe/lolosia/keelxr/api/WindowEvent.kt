package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口状态事件：单调 [seq] 用于去重排序，[state] 为变化后的完整快照。 */
@Serializable
data class WindowEvent(
    val type: WindowEventType,
    val key: String,
    val seq: Long,
    val source: WindowEventSource = WindowEventSource.SYSTEM,
    val state: WindowStateSnapshot = WindowStateSnapshot(),
)
