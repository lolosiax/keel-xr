package moe.lolosia.keelxr.ui.window

import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowLodConfig

/**
 * 单窗口 LOD 档位评估器：张角阈值 + ±hysteresis 回差 + 升/降档驻留时间 + 评估节流。
 * 时间全部由调用方传入（nowMs），便于确定性单测。
 */
class WindowLodEvaluator(var config: WindowLodConfig) {

    private val order = listOf(LodTier.LOW, LodTier.MEDIUM, LodTier.HIGH)

    var tier: LodTier = LodTier.MEDIUM
        private set
    var auto: Boolean = true
        private set
    var lastAngularDeg: Float = 0f
        private set
    private var initialized: Boolean = false
    private var pendingTier: LodTier? = null
    private var pendingSinceMs: Long = 0L
    private var lastEvalMs: Long = Long.MIN_VALUE

    fun reset() {
        initialized = false
        pendingTier = null
        pendingSinceMs = 0L
        lastEvalMs = Long.MIN_VALUE
        lastAngularDeg = 0f
    }

    /** 当前档位倍率；禁用 LOD 或强制档位时按对应倍率。 */
    fun currentScale(): Float {
        if (!config.enabled) return 1.0f
        return WindowLodMath.scaleFor(tier, config)
    }

    /**
     * 反馈当前张角；返回发生变化的档位（无变化返回 null）。
     * 首帧直接按阈值取档，不带迟滞；之后升档需超过阈值 ×(1+h) 并持续 promoteDelayMs，
     * 降档需低于阈值 ×(1-h) 并持续 demoteHoldMs，且两次评估间隔不小于 evalIntervalMs。
     */
    fun update(angularDeg: Float, nowMs: Long): LodTier? {
        if (!config.enabled) {
            val changed = tier != LodTier.HIGH
            tier = LodTier.HIGH
            auto = false
            lastAngularDeg = angularDeg
            initialized = true
            return if (changed) tier else null
        }
        val force = config.forceTier
        if (force != null) {
            auto = false
            lastAngularDeg = angularDeg
            initialized = true
            pendingTier = null
            if (tier != force) {
                tier = force
                return tier
            }
            return null
        }
        auto = true
        if (lastEvalMs != Long.MIN_VALUE && nowMs - lastEvalMs < config.evalIntervalMs) {
            return null
        }
        lastEvalMs = nowMs
        lastAngularDeg = angularDeg
        if (!initialized) {
            initialized = true
            val initial = WindowLodMath.tierForAngle(angularDeg, config.angularThresholdsDeg)
            pendingTier = null
            tier = initial
            return initial
        }
        val desired = desiredTier(angularDeg)
        if (desired == tier) {
            pendingTier = null
            return null
        }
        if (pendingTier != desired) {
            pendingTier = desired
            pendingSinceMs = nowMs
            return null
        }
        val delay = if (order.indexOf(desired) > order.indexOf(tier)) {
            config.promoteDelayMs.toLong()
        } else {
            config.demoteHoldMs.toLong()
        }
        if (nowMs - pendingSinceMs < delay) return null
        tier = desired
        pendingTier = null
        return tier
    }

    private fun desiredTier(angularDeg: Float): LodTier {
        val lowThreshold = config.angularThresholdsDeg.getOrElse(0) { 24f }
        val highThreshold = config.angularThresholdsDeg.getOrElse(1) { 48f }
        val h = config.hysteresis
        return when {
            tier == LodTier.LOW -> when {
                angularDeg >= highThreshold * (1f + h) -> LodTier.HIGH
                angularDeg >= lowThreshold * (1f + h) -> LodTier.MEDIUM
                else -> LodTier.LOW
            }
            tier == LodTier.MEDIUM -> when {
                angularDeg >= highThreshold * (1f + h) -> LodTier.HIGH
                angularDeg <= lowThreshold * (1f - h) -> LodTier.LOW
                else -> LodTier.MEDIUM
            }
            else -> when {
                angularDeg <= lowThreshold * (1f - h) -> LodTier.LOW
                angularDeg <= highThreshold * (1f - h) -> LodTier.MEDIUM
                else -> LodTier.HIGH
            }
        }
    }
}
