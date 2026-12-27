package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 通用悬浮窗口/surface 描述。
 *
 * [key] 为全局唯一标识（建议 `插件 id.名称`），[widthPx]/[heightPx] 为离屏纹理像素尺寸；
 * 内容模型后续由 `keel-xr-ui` 的节点树/DisplayList 提供，不再绑定 RML/RCSS。
 */
@Serializable
data class OverlaySurfaceDescriptor(
    val key: String,
    val title: String = "",
    val widthPx: Int = 640,
    val heightPx: Int = 360,
    val visible: Boolean = true,
    val interactive: Boolean = false,
    val clickThrough: Boolean = false,
    val inputMode: OverlayInputMode = OverlayInputMode.NONE,
    val transform: OverlayTransform = OverlayTransform(),
)
