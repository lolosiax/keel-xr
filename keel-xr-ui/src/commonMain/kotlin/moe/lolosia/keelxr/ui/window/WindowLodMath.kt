package moe.lolosia.keelxr.ui.window

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.roundToInt
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowLodConfig

/** 窗口 LOD 的度量公式与夹取（设计文档 6.3，纯函数便于单测）。 */
object WindowLodMath {

    /** 屏幕张角（度）：θ = 2·atan(W/(2d))·180/π。 */
    fun angularWidthDeg(widthMeters: Float, distanceMeters: Float): Float {
        if (widthMeters <= 0f) return 0f
        if (distanceMeters <= 0f) return 180f
        return (2.0 * atan(widthMeters / (2.0 * distanceMeters)) * 180.0 / PI).toFloat()
    }

    /** 1:1 采样所需宽与无 LOD 基础栅格宽之比。 */
    fun idealScale(
        angularDeg: Float,
        logicalWidthDp: Float,
        dpi: Float,
        referencePpd: Float,
    ): Float {
        val baseWidth = logicalWidthDp * dpi
        if (baseWidth <= 0f) return 1f
        return (angularDeg * referencePpd) / baseWidth
    }

    /** 按角度阈值判定档位（不含迟滞，用于首帧与强制档位之外的理论目标）。 */
    fun tierForAngle(angularDeg: Float, thresholdsDeg: List<Float>): LodTier {
        val lowThreshold = thresholdsDeg.getOrElse(0) { 24f }
        val highThreshold = thresholdsDeg.getOrElse(1) { 48f }
        return when {
            angularDeg >= highThreshold -> LodTier.HIGH
            angularDeg >= lowThreshold -> LodTier.MEDIUM
            else -> LodTier.LOW
        }
    }

    /** 档位对应的倍率（缺省按 LOW 0.5 / MEDIUM 0.75 / HIGH 1.0）。 */
    fun scaleFor(tier: LodTier, config: WindowLodConfig): Float {
        config.tiers.firstOrNull { it.tier == tier }?.let { return it.scale }
        return when (tier) {
            LodTier.LOW -> 0.5f
            LodTier.MEDIUM -> 0.75f
            LodTier.HIGH -> 1.0f
        }
    }

    /**
     * 最终栅格尺寸（单眼）：按统一缩放系数 round(surfaceDp × dpi × scale) 等比缩放，
     * 当任一维超过上限时统一缩小系数（与原生 D2D 上下文 DPI 缩放保持一致）。
     */
    fun textureSize(
        surfaceWidthDp: Float,
        surfaceHeightDp: Float,
        dpi: Float,
        scale: Float,
        maxWidth: Float = WindowChromeMetrics.maxTextureWidth,
        maxHeight: Float = WindowChromeMetrics.maxTextureHeight,
    ): Pair<Int, Int> {
        val w = surfaceWidthDp.coerceAtLeast(1f)
        val h = surfaceHeightDp.coerceAtLeast(1f)
        val desired = dpi.coerceAtLeast(0.01f) * scale.coerceAtLeast(0.01f)
        val capped = minOf(desired, maxWidth / w, maxHeight / h).coerceAtLeast(0.01f)
        val outW = (w * capped).roundToInt().coerceIn(1, maxWidth.roundToInt())
        val outH = (h * capped).roundToInt().coerceIn(1, maxHeight.roundToInt())
        return outW to outH
    }

    /** 物理宽度：DPI 只改界面密度，不再缩放物理尺寸（保持 Android 最小宽度式语义）。 */
    @Suppress("UNUSED_PARAMETER")
    fun physicalWidthMeters(widthMetersAtDpi1: Float, dpi: Float): Float =
        widthMetersAtDpi1.coerceIn(WindowChromeMetrics.minPhysicalWidthMeters, WindowChromeMetrics.maxPhysicalWidthMeters)
}
