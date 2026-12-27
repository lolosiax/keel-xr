package moe.lolosia.keelxr.api

import kotlin.math.abs
import kotlin.math.min
import kotlinx.serialization.Serializable

/**
 * 轮盘方向扇区。角度采用屏幕坐标：0° 为右、顺时针为正（与 2D 布局一致），
 * 枚举顺序即有线注入/查询时的扇区序号（RIGHT=0 … UP_RIGHT=7）。
 */
@Serializable
enum class WheelSector(val centerAngleDeg: Float) {
    RIGHT(0f),
    DOWN_RIGHT(45f),
    DOWN(90f),
    DOWN_LEFT(135f),
    LEFT(180f),
    UP_LEFT(225f),
    UP(270f),
    UP_RIGHT(315f),
    ;

    companion object {
        fun normalizeDeg(deg: Float): Float {
            var value = deg % 360f
            if (value < 0f) value += 360f
            return value
        }

        fun angularDistance(aDeg: Float, bDeg: Float): Float {
            val d = abs(normalizeDeg(aDeg) - normalizeDeg(bDeg))
            return min(d, 360f - d)
        }

        fun nearest(angleDeg: Float): WheelSector =
            entries.minByOrNull { angularDistance(it.centerAngleDeg, angleDeg) } ?: RIGHT

        fun fromOrdinal(index: Int): WheelSector? = entries.getOrNull(index)
    }
}
