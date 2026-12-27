package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 悬浮窗口相对参考物（默认 HMD）的变换与整体样式。
 *
 * 默认值沿用 vrc-panel 已验证的通用 surface 参数：位于头显前下方 1.35m、不透明度 0.85。
 */
@Serializable
data class OverlayTransform(
    val offsetX: Double = 0.0,
    val offsetY: Double = -0.29,
    val distance: Double = 1.35,
    val scale: Double = 1.0,
    val opacity: Double = 0.85,
)
