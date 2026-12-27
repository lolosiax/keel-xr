package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 桌面主面板内容区输入事件：经 Messenger channel `keel-xr/desktop-input` 发回当前页拥有者。
 * [x]/[y] 为内容区（左侧导航栏以外）0..1 归一化坐标；RESIZE 携带内容区逻辑宽高；
 * FILE_DROP 携带拖入文件的 UTF-8 路径列表。
 */
@Serializable
data class DesktopInputEvent(
    val pageKey: String = "",
    val type: DesktopInputType,
    val x: Float = 0f,
    val y: Float = 0f,
    val button: Int = 0,
    val codepoint: Int = 0,
    val wheelDelta: Float = 0f,
    val widthDp: Float = 0f,
    val heightDp: Float = 0f,
    val files: List<String> = emptyList(),
)
