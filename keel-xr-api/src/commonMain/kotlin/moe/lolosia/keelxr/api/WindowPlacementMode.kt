package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口放置方式：锁定世界坐标（绝对位姿）或跟随视线（相对头显）。 */
@Serializable
enum class WindowPlacementMode {
    WORLD,
    FOLLOW_HEAD,
}
