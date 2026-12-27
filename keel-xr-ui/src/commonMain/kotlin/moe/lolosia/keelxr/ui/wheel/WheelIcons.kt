package moe.lolosia.keelxr.ui.wheel

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor

/** 轮盘矢量图标：全部用 DisplayList 几何指令绘制，不引入位图与第三方图标字体。 */
object WheelIcons {

    fun draw(out: MutableList<DrawCommand>, iconId: String?, cx: Float, cy: Float, color: UiColor, size: Float) {
        when (iconId) {
            null, "", "default" -> drawDefault(out, cx, cy, color, size)
            WheelDefaults.OPERATE_ICON, "operate", "window" -> drawWindow(out, cx, cy, color, size)
            "speaker", "mute", "audio" -> drawSpeaker(out, cx, cy, color, size)
            "mic", "microphone" -> drawMic(out, cx, cy, color, size)
            "reset", "refresh" -> drawReset(out, cx, cy, color, size)
            else -> drawDefault(out, cx, cy, color, size)
        }
    }

    private fun drawDefault(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        out += DrawCommand.Circle(cx, cy, 7.2f * s, border = color, borderWidth = w)
        out += DrawCommand.Circle(cx, cy, 2.2f * s, fill = color)
    }

    private fun drawWindow(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        // 窗口卡片 + 标题栏 + 底部操作条圆点
        out += DrawCommand.RoundRect(
            x = cx - 9.5f * s,
            y = cy - 8f * s,
            width = 19f * s,
            height = 16f * s,
            radius = 2.8f * s,
            border = color,
            borderWidth = w,
        )
        out += DrawCommand.Line(cx - 9.5f * s, cy - 3.4f * s, cx + 9.5f * s, cy - 3.4f * s, color, w * 0.8f)
        out += DrawCommand.Circle(cx - 5.6f * s, cy + 2.4f * s, 1.5f * s, fill = color)
        out += DrawCommand.Circle(cx, cy + 2.4f * s, 1.5f * s, fill = color)
        out += DrawCommand.Circle(cx + 5.6f * s, cy + 2.4f * s, 1.5f * s, fill = color)
    }

    private fun drawSpeaker(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        // 喇叭锥体（折线近似）与声波
        val points = listOf(
            cx - 9f * s to cy - 3.2f * s,
            cx - 4.2f * s to cy - 3.2f * s,
            cx + 1.4f * s to cy - 7.8f * s,
            cx + 1.4f * s to cy + 7.8f * s,
            cx - 4.2f * s to cy + 3.2f * s,
            cx - 9f * s to cy + 3.2f * s,
        )
        for (i in 0 until points.size) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            out += DrawCommand.Line(a.first, a.second, b.first, b.second, color, w)
        }
        // 声波弧线
        for (ring in 0..1) {
            val r = (5.4f + ring * 3.4f) * s
            val steps = 6
            var prev: Pair<Float, Float>? = null
            for (i in 0..steps) {
                val angle = (-42f + i * (84f / steps)) * PI.toFloat() / 180f
                val px = cx + 2.6f * s + r * cos(angle)
                val py = cy + r * sin(angle)
                prev?.let { out += DrawCommand.Line(it.first, it.second, px, py, color, w * 0.85f) }
                prev = px to py
            }
        }
    }

    private fun drawMic(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        out += DrawCommand.RoundRect(
            x = cx - 3.8f * s,
            y = cy - 9.4f * s,
            width = 7.6f * s,
            height = 11.4f * s,
            radius = 3.8f * s,
            border = color,
            borderWidth = w,
        )
        val steps = 8
        var prev: Pair<Float, Float>? = null
        for (i in 0..steps) {
            val angle = (i * 180f / steps) * PI.toFloat() / 180f
            val px = cx + 7.2f * s * cos(angle)
            val py = cy + 1.2f * s + 7.2f * s * sin(angle)
            prev?.let { out += DrawCommand.Line(it.first, it.second, px, py, color, w) }
            prev = px to py
        }
        out += DrawCommand.Line(cx, cy + 8.4f * s, cx, cy + 11.2f * s, color, w)
        out += DrawCommand.Line(cx - 3.6f * s, cy + 11.2f * s, cx + 3.6f * s, cy + 11.2f * s, color, w)
    }

    private fun drawReset(out: MutableList<DrawCommand>, cx: Float, cy: Float, color: UiColor, size: Float) {
        val s = size / 24f
        val w = max(1.4f, 1.8f * s)
        val r = 7.4f * s
        val steps = 18
        var prev: Pair<Float, Float>? = null
        for (i in 0..steps) {
            val angle = (-240f + i * (300f / steps)) * PI.toFloat() / 180f
            val px = cx + r * cos(angle)
            val py = cy + r * sin(angle)
            prev?.let { out += DrawCommand.Line(it.first, it.second, px, py, color, w) }
            prev = px to py
        }
        // 箭头
        val tipX = cx + r * cos((-240f) * PI.toFloat() / 180f)
        val tipY = cy + r * sin((-240f) * PI.toFloat() / 180f)
        out += DrawCommand.Line(tipX, tipY, tipX + 4.2f * s, tipY - 0.6f * s, color, w)
        out += DrawCommand.Line(tipX, tipY, tipX + 0.6f * s, tipY - 4.4f * s, color, w)
    }
}
