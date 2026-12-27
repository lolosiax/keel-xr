package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 窗口自动分辨率分档配置（设计文档 6.3）。
 *
 * 档位按窗口对眼睛的张角 θ 切换：θ < thresholds[0] 为 LOW，[thresholds[1], +∞) 为 HIGH；
 * 升档需超过阈值 ×(1+hysteresis) 且持续 [promoteDelayMs]，降档需低于阈值 ×(1-hysteresis)
 * 且持续 [demoteHoldMs]；评估频率不超过 [evalIntervalMs]。
 */
@Serializable
data class WindowLodConfig(
    val enabled: Boolean = true,
    val tiers: List<LodTierConfig> = listOf(
        LodTierConfig(LodTier.LOW, 0.5f),
        LodTierConfig(LodTier.MEDIUM, 0.75f),
        LodTierConfig(LodTier.HIGH, 1.0f),
    ),
    val angularThresholdsDeg: List<Float> = listOf(24f, 48f),
    val referencePpd: Float = 16f,
    val hysteresis: Float = 0.15f,
    val promoteDelayMs: Int = 120,
    val demoteHoldMs: Int = 600,
    val evalIntervalMs: Int = 100,
    val forceTier: LodTier? = null,
)
