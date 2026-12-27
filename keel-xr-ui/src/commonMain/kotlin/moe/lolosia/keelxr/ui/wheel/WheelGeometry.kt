package moe.lolosia.keelxr.ui.wheel

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot

/**
 * 轮盘几何：内层 8 主扇区（半径 165）+ 外层 16 子菜单槽位（22.5° 一格，半径 318），
 * 坐标均为 768 逻辑盘面的左上原点，角度沿用现有屏幕方向（0=右、90=下）。
 */
object WheelGeometry {

    fun angleDeg(slot: WheelSlot): Float =
        slot.angleDeg ?: slot.sector?.centerAngleDeg ?: WheelSector.RIGHT.centerAngleDeg

    /** 槽位在 8 扇区网格上的下标（0=右，逆时针）。 */
    fun gridIndex(slot: WheelSlot): Int = sectorIndexForAngle(angleDeg(slot), 8)

    fun slotCenterX(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.SLOT_RADIUS * cos(rad)
    }

    fun slotCenterY(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.SLOT_RADIUS * sin(rad)
    }

    /** 外层槽位下标 0..15（0=右，逆时针每 22.5°）对应的屏幕角度。 */
    fun outerAngleDeg(index: Int): Float =
        WheelSector.normalizeDeg(-index * 22.5f)

    fun outerCenterX(index: Int): Float {
        val rad = outerAngleDeg(index) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.OUTER_RADIUS * cos(rad)
    }

    fun outerCenterY(index: Int): Float {
        val rad = outerAngleDeg(index) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.OUTER_RADIUS * sin(rad)
    }

    /** 把表面坐标映射到给定等分格子的下标（逆时针，0 指向右）。 */
    fun sectorIndex(xDp: Float, yDp: Float, steps: Int): Int {
        val dx = xDp - WheelDefaults.CENTER
        val dy = yDp - WheelDefaults.CENTER
        val screenDeg = atan2(dy, dx) * 180f / PI.toFloat()
        return sectorIndexForAngle(screenDeg, steps)
    }

    private fun sectorIndexForAngle(screenDeg: Float, steps: Int): Int {
        val ccw = WheelSector.normalizeDeg(-screenDeg)
        val step = 360f / steps
        val index = (ccw / step).roundToInt() % steps
        return if (index < 0) index + steps else index
    }

    fun slotContains(slot: WheelSlot, x: Float, y: Float): Boolean {
        val halfW = WheelDefaults.ROOT_CARD_WIDTH / 2f
        val halfH = WheelDefaults.ROOT_CARD_HEIGHT / 2f
        return abs(x - slotCenterX(slot)) <= halfW && abs(y - slotCenterY(slot)) <= halfH
    }

    /** 指针命中根槽位：按方向扇区判定（空扇区不命中）；用于预览/测试与无外层时的简化路径。 */
    fun hitSlot(slots: List<WheelSlot>, xDp: Float, yDp: Float): WheelSlot? {
        val dx = xDp - WheelDefaults.CENTER
        val dy = yDp - WheelDefaults.CENTER
        val radius = sqrt(dx * dx + dy * dy)
        if (radius < WheelDefaults.DEAD_ZONE_RADIUS || radius > WheelDefaults.OUTER_RADIUS + 32f) return null
        val enabled = slots.filter { it.enabled }
        if (enabled.isEmpty()) return null
        enabled.firstOrNull { slotContains(it, xDp, yDp) }?.let { return it }
        val index = sectorIndex(xDp, yDp, 8)
        return enabled.firstOrNull { gridIndex(it) == index }
            ?: index.let { idx ->
                enabled.minByOrNull { WheelSector.angularDistance(WheelDefaults.CENTER * 0f + angleDeg(it), idx * 45f) }
                    ?.takeIf { WheelSector.angularDistance(angleDeg(it), idx * 45f) <= WheelDefaults.SECTOR_HALF_ANGLE_DEG }
            }
    }

    /** 悬停时槽位中心到轮盘中心的单位方向（用于高亮连线，避免挡住中心文字）。 */
    fun directionX(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return cos(rad)
    }

    fun directionY(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return sin(rad)
    }
}
