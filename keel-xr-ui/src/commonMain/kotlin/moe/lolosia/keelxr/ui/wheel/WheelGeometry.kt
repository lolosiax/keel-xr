package moe.lolosia.keelxr.ui.wheel

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot

/** 轮盘几何：扇区角度、槽位卡片中心/范围与指针命中判定（表面 dp 坐标，中心为原点参照）。 */
object WheelGeometry {

    fun angleDeg(slot: WheelSlot): Float =
        slot.angleDeg ?: slot.sector?.centerAngleDeg ?: WheelSector.RIGHT.centerAngleDeg

    fun slotCenterX(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.SLOT_RADIUS * cos(rad)
    }

    fun slotCenterY(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return WheelDefaults.CENTER + WheelDefaults.SLOT_RADIUS * sin(rad)
    }

    fun slotContains(slot: WheelSlot, x: Float, y: Float): Boolean {
        val halfW = WheelDefaults.SLOT_WIDTH / 2f
        val halfH = WheelDefaults.SLOT_HEIGHT / 2f
        return kotlin.math.abs(x - slotCenterX(slot)) <= halfW && kotlin.math.abs(y - slotCenterY(slot)) <= halfH
    }

    /**
     * 指针命中槽位：先按卡片矩形，再按方向扇区（死区与环外不命中）；禁用槽位不可悬停/触发。
     * 传入坐标是轮盘表面 dp（左上原点）。
     */
    fun hitSlot(slots: List<WheelSlot>, xDp: Float, yDp: Float): WheelSlot? {
        val dx = xDp - WheelDefaults.CENTER
        val dy = yDp - WheelDefaults.CENTER
        val radius = sqrt(dx * dx + dy * dy)
        if (radius < WheelDefaults.DEAD_ZONE_RADIUS || radius > WheelDefaults.OUTER_RADIUS + 18f) return null
        val enabled = slots.filter { it.enabled }
        if (enabled.isEmpty()) return null
        enabled.firstOrNull { slotContains(it, xDp, yDp) }?.let { return it }
        val angle = WheelSector.normalizeDeg(atan2(dy, dx) * 180f / PI.toFloat())
        val best = enabled.minByOrNull { WheelSector.angularDistance(angleDeg(it), angle) } ?: return null
        val diff = WheelSector.angularDistance(angleDeg(best), angle)
        return if (diff <= WheelDefaults.SECTOR_HALF_ANGLE_DEG) best else null
    }

    /** 悬停时槽位卡片中心到轮盘中心的单位方向（用于高亮连线，避免挡住中心文字）。 */
    fun directionX(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return cos(rad)
    }

    fun directionY(slot: WheelSlot): Float {
        val rad = angleDeg(slot) * PI.toFloat() / 180f
        return sin(rad)
    }
}
