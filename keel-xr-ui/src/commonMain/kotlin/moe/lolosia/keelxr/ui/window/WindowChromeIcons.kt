package moe.lolosia.keelxr.ui.window

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor

/** 基准边框的矢量图标：全部用 DisplayList 几何指令绘制，不引入位图与图标字体。 */
object WindowChromeIcons {

    private val axisRed = UiColor.opaque(0xE5484D)
    private val axisGreen = UiColor.opaque(0x2FA55A)
    private val axisBlue = UiColor.opaque(0x3B82F6)

    fun drawButtonIcon(
        out: MutableList<DrawCommand>,
        button: WindowChromeButton,
        cx: Float,
        cy: Float,
        color: UiColor,
        locked: Boolean,
        placementFollow: Boolean,
        size: Float = 16f,
    ) {
        when (button) {
            WindowChromeButton.LOCK -> drawLock(out, cx, cy, color, closed = !locked, size = size)
            WindowChromeButton.MOVE -> drawGrip(out, cx, cy, color)
            WindowChromeButton.CLOSE -> drawClose(out, cx, cy, color, size = size)
            WindowChromeButton.SETTINGS -> drawGear(out, cx, cy, color, size = size)
            WindowChromeButton.PLACEMENT -> if (placementFollow) {
                drawEye(out, cx, cy, color, size = size)
            } else {
                drawGlobe(out, cx, cy, color, size = size)
            }
            WindowChromeButton.AXES -> drawAxes(out, cx, cy, size = size)
        }
    }

    fun drawResize(out: MutableList<DrawCommand>, x: Float, y: Float, size: Float, color: UiColor) {
        val cx = x + size / 2f
        val cy = y + size / 2f
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.Line(px(6f), py(18f), px(18f), py(6f), color, w)
        out += DrawCommand.Line(px(18f), py(10.5f), px(18f), py(6f), color, w)
        out += DrawCommand.Line(px(18f), py(6f), px(13.5f), py(6f), color, w)
        out += DrawCommand.Line(px(6f), py(13.5f), px(6f), py(18f), color, w)
        out += DrawCommand.Line(px(6f), py(18f), px(10.5f), py(18f), color, w)
    }

    private fun drawLock(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, closed: Boolean, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.7f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.RoundRect(
            x = px(5f),
            y = py(11f),
            width = 14f * s,
            height = 9f * s,
            radius = 2.2f * s,
            border = color,
            borderWidth = w,
        )
        if (closed) {
            val points = mutableListOf(px(8f) to py(11f), px(8f) to py(8.2f))
            points += arcPoints(12f, 8.2f, 4f, 4f, 180f, 360f, 8).map { px(it.first) to py(it.second) }
            points += px(16f) to py(11f)
            polyline(out, points, color, w)
        } else {
            val points = mutableListOf(px(8f) to py(11f), px(8f) to py(8.2f))
            points += arcPoints(12f, 8.2f, 4f, 4f, 180f, 330f, 7).map { px(it.first) to py(it.second) }
            polyline(out, points, color, w)
        }
    }

    private fun drawClose(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.5f, 1.9f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.Line(px(6.5f), py(6.5f), px(17.5f), py(17.5f), color, w)
        out += DrawCommand.Line(px(17.5f), py(6.5f), px(6.5f), py(17.5f), color, w)
    }

    private fun drawGrip(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor) {
        val dot = color.withAlpha(0.55f)
        for (row in -1..1 step 2) {
            for (col in -1..1) {
                out += DrawCommand.Circle(
                    cx = cx + col * 7f,
                    cy = cy + row * 3.5f,
                    radius = 2.1f,
                    fill = dot,
                )
            }
        }
    }

    private fun drawGear(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.3f, 1.7f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.Circle(px(12f), py(12f), 3.1f * s, border = color, borderWidth = w)
        for (i in 0 until 8) {
            val angle = i * PI / 4.0
            val r1 = 5.7f
            val r2 = 8.4f
            val x1 = 12f + (r1 * cos(angle)).toFloat()
            val y1 = 12f + (r1 * sin(angle)).toFloat()
            val x2 = 12f + (r2 * cos(angle)).toFloat()
            val y2 = 12f + (r2 * sin(angle)).toFloat()
            out += DrawCommand.Line(px(x1), py(y1), px(x2), py(y2), color, w)
        }
    }

    private fun drawEye(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.3f, 1.7f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        val upper = mutableListOf<Pair<Float, Float>>()
        val lower = mutableListOf<Pair<Float, Float>>()
        val steps = 12
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val angle = t * PI
            val x = 12f - 9.8f * cos(angle).toFloat()
            val bulge = 6.2f * sin(angle).toFloat()
            upper += px(x) to py(12f - bulge)
            lower += px(x) to py(12f + bulge)
        }
        polyline(out, upper, color, w)
        polyline(out, lower, color, w)
        out += DrawCommand.Circle(px(12f), py(12f), 2.5f * s, border = color, borderWidth = w)
    }

    private fun drawGlobe(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.3f, 1.7f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.Circle(px(12f), py(12f), 8.6f * s, border = color, borderWidth = w)
        out += DrawCommand.Line(px(3.4f), py(12f), px(20.6f), py(12f), color, w)
        val ellipse = arcPoints(12f, 12f, 3.8f, 8.6f, 0f, 360f, 20).map { px(it.first) to py(it.second) }
        polyline(out, ellipse, color, w)
    }

    private fun drawAxes(out: MutableList<DrawCommand>, cx: Float, cy: Float, size: Float) {
        val s = size / 24f
        val w = max(1.5f, 1.9f * s)
        fun px(v: Float) = cx + (v - 12f) * s
        fun py(v: Float) = cy + (v - 12f) * s
        out += DrawCommand.Line(px(12f), py(12f), px(12f), py(4f), axisRed, w)
        out += DrawCommand.Line(px(12f), py(12f), px(5.5f), py(18f), axisGreen, w)
        out += DrawCommand.Line(px(12f), py(12f), px(18.5f), py(18f), axisBlue, w)
        out += DrawCommand.Circle(px(12f), py(12f), 1.5f * s, fill = axisBlue)
    }

    private fun polyline(out: MutableList<DrawCommand>, points: List<Pair<Float, Float>>, color: UiColor, width: Float) {
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            out += DrawCommand.Line(a.first, a.second, b.first, b.second, color, width)
        }
    }

    private fun arcPoints(
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        startDeg: Float,
        endDeg: Float,
        steps: Int,
    ): List<Pair<Float, Float>> {
        val result = ArrayList<Pair<Float, Float>>(steps + 1)
        for (i in 0..steps) {
            val deg = startDeg + (endDeg - startDeg) * i / steps
            val rad = deg * PI / 180.0
            result += (cx + rx * cos(rad)).toFloat() to (cy + ry * sin(rad)).toFloat()
        }
        return result
    }
}
