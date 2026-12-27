package moe.lolosia.keelxr.ui.window

import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.WindowPlacementMode

/** 窗口状态机向宿主/原生引擎发出的副作用指令；由插件在轮询循环中消费。 */
sealed interface WindowEffect {

    /** 逻辑尺寸或 DPI 变化：引擎据此重建纹理尺寸与物理宽度。 */
    data class Geometry(
        val windowKey: String,
        val surfaceWidthDp: Float,
        val surfaceHeightDp: Float,
        val cardWidthDp: Float,
        val cardHeightDp: Float,
        val dpi: Float,
        val widthMetersAtDpi1: Float,
    ) : WindowEffect

    /** 极坐标位姿 / 放置模式 / 跟随设置变化。 */
    data class Pose(
        val windowKey: String,
        val pose: WindowPose,
        val placement: WindowPlacementMode,
        val follow: FollowSettings,
    ) : WindowEffect

    /** LOD 档位或栅格像素尺寸变化：引擎据此重建离屏纹理与 Mip 链。 */
    data class Lod(
        val windowKey: String,
        val tier: moe.lolosia.keelxr.api.LodTier,
        val scale: Float,
        val texWidth: Int,
        val texHeight: Int,
    ) : WindowEffect

    /** 窗口关闭：宿主应销毁对应 Overlay / 纹理。 */
    data class Close(val windowKey: String) : WindowEffect

    /** 显示状态变化。 */
    data class Visibility(val windowKey: String, val visible: Boolean) : WindowEffect

    /** Overlay 不透明度变化（0.3~1.0）。 */
    data class Opacity(val windowKey: String, val opacity: Float) : WindowEffect
}
