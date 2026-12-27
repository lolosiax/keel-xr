package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口完整状态快照：事件幂等、自描述，订阅者可直接替换本地副本。 */
@Serializable
data class WindowStateSnapshot(
    val operateMode: Boolean = false,
    val activeKey: String? = null,
    val locked: Boolean = false,
    val placementMode: WindowPlacementMode = WindowPlacementMode.WORLD,
    val worldTransform: WindowWorldTransform = WindowWorldTransform(),
    val logicalSize: WindowSize = WindowSize.Landscape16x9,
    val dpi: Float = 1f,
    val widthMeters: Float = 0.9f,
    val lod: WindowLodState = WindowLodState(),
    val follow: FollowSettings = FollowSettings(),
    val capabilities: WindowCapabilities = WindowCapabilities(),
    val visible: Boolean = true,
    val opacity: Float = 1f,
)
