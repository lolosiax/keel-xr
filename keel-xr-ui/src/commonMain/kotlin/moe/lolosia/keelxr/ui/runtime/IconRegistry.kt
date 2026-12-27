package moe.lolosia.keelxr.ui.runtime

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor

/**
 * 内置矢量图标注册表：全部由 DisplayList 几何指令绘制，不依赖位图/图标字体。
 * 图标名同时可作为 Icon、IconButton.glyph、Button.leadingGlyph、ListItem 的首尾图标；
 * 未命中注册表时回退为文字 glyph 绘制，兼容既有符号用法。
 */
object IconRegistry {

    private val names: Set<String> = setOf(
        "nav", "home", "log", "copy", "settings", "download", "star", "check", "close",
        "refresh", "link", "warning", "info", "search", "add", "delete", "edit", "eye", "eyeOff",
        "chevronLeft", "chevronRight", "chevronDown", "chevronUp", "upload", "user", "globe",
        "volume", "mic", "bell", "play", "pause", "lock", "unlock", "menu",
        "image",
    )

    fun has(name: String): Boolean = name in names

    /** 已知图标名走矢量绘制，否则按文字 glyph 居中绘制。 */
    fun drawGlyphOrIcon(
        out: MutableList<DrawCommand>,
        glyphOrName: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: UiColor,
        filled: Boolean = false,
        fallbackFontSize: Float = size,
        weight: Int = 500,
    ) {
        if (has(glyphOrName)) {
            draw(out, glyphOrName, cx, cy, size, color, filled)
            return
        }
        val measured = UiTextMetrics.measure(glyphOrName, fallbackFontSize, weight, 0f)
        out += DrawCommand.Text(
            x = cx - measured.width / 2f,
            y = cy - measured.height / 2f,
            text = glyphOrName,
            fontSize = fallbackFontSize,
            color = color,
            weight = weight,
        )
    }

    fun draw(
        out: MutableList<DrawCommand>,
        name: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: UiColor,
        filled: Boolean = false,
    ) {
        val sketch = Sketch(out, cx, cy, size, color)
        when (name) {
            "nav" -> sketch.nav()
            "home" -> sketch.home()
            "log" -> sketch.log()
            "copy" -> sketch.copy()
            "settings" -> sketch.settings()
            "download" -> sketch.download()
            "upload" -> sketch.upload()
            "star" -> sketch.star(filled)
            "check" -> sketch.check()
            "close" -> sketch.close()
            "refresh" -> sketch.refresh()
            "link" -> sketch.link()
            "warning" -> sketch.warning()
            "info" -> sketch.info()
            "search" -> sketch.search()
            "add" -> sketch.add()
            "delete" -> sketch.delete()
            "edit" -> sketch.edit()
            "eye" -> sketch.eye(off = false)
            "eyeOff" -> sketch.eye(off = true)
            "chevronLeft" -> sketch.chevron(180f)
            "chevronRight" -> sketch.chevron(0f)
            "chevronDown" -> sketch.chevron(90f)
            "chevronUp" -> sketch.chevron(270f)
            "user" -> sketch.user()
            "globe" -> sketch.globe()
            "volume" -> sketch.volume()
            "mic" -> sketch.mic()
            "bell" -> sketch.bell()
            "play" -> sketch.play()
            "pause" -> sketch.pause()
            "lock" -> sketch.lock(locked = true)
            "unlock" -> sketch.lock(locked = false)
            "menu" -> sketch.menu()
            "image" -> sketch.image()
            else -> sketch.fallbackMark()
        }
    }

    /** 24x24 逻辑网格上的线稿画笔；坐标按 size/24 缩放并平移到中心。 */
    private class Sketch(
        private val out: MutableList<DrawCommand>,
        cx: Float,
        cy: Float,
        size: Float,
        private val color: UiColor,
    ) {
        private val s = size / 24f
        private val ox = cx
        private val oy = cy
        private val stroke = max(1.3f, 1.75f * s)

        private fun px(v: Float): Float = ox + (v - 12f) * s
        private fun py(v: Float): Float = oy + (v - 12f) * s

        fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = stroke) {
            out += DrawCommand.Line(px(x1), py(y1), px(x2), py(y2), color, width)
        }

        fun circle(x: Float, y: Float, r: Float, width: Float = stroke) {
            out += DrawCommand.Circle(px(x), py(y), r * s, border = color, borderWidth = width)
        }

        fun dot(x: Float, y: Float, r: Float) {
            out += DrawCommand.Circle(px(x), py(y), r * s, fill = color)
        }

        fun roundRect(x: Float, y: Float, w: Float, h: Float, r: Float, width: Float = stroke, fill: UiColor = UiColor.Transparent) {
            out += DrawCommand.RoundRect(
                x = px(x),
                y = py(y),
                width = w * s,
                height = h * s,
                radius = r * s,
                fill = fill,
                border = color,
                borderWidth = width,
            )
        }

        fun polyline(points: List<Pair<Float, Float>>, closed: Boolean = false, width: Float = stroke) {
            if (points.size < 2) return
            for (i in 0 until points.size - 1) {
                line(points[i].first, points[i].second, points[i + 1].first, points[i + 1].second, width)
            }
            if (closed) {
                val last = points.last()
                val first = points.first()
                line(last.first, last.second, first.first, first.second, width)
            }
        }

        fun arc(x: Float, y: Float, r: Float, startDeg: Float, sweepDeg: Float, width: Float = stroke, segments: Int = 12) {
            val points = (0..segments).map { i ->
                val angle = (startDeg + sweepDeg * i / segments) * PI / 180.0
                (x + (r * cos(angle)).toFloat()) to (y + (r * sin(angle)).toFloat())
            }
            polyline(points, closed = false, width = width)
        }

        fun fillPolygon(points: List<Pair<Float, Float>>) {
            if (points.size < 3) return
            var minY = Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for ((_, y) in points) {
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
            val abs = points.map { px(it.first) to py(it.second) }
            val step = max(1.0f, 1.35f * s)
            val lineWidth = step * 1.35f
            var y = minY + 0.35f * s
            while (y < maxY) {
                val absY = py(y)
                val xs = ArrayList<Float>(4)
                for (i in abs.indices) {
                    val (x1, y1) = abs[i]
                    val (x2, y2) = abs[(i + 1) % abs.size]
                    if ((y1 <= absY && y2 > absY) || (y2 <= absY && y1 > absY)) {
                        xs += x1 + (absY - y1) * (x2 - x1) / (y2 - y1)
                    }
                }
                xs.sort()
                var i = 0
                while (i + 1 < xs.size) {
                    if (xs[i + 1] - xs[i] > 0.1f) {
                        out += DrawCommand.Line(xs[i], absY, xs[i + 1], absY, color, lineWidth)
                    }
                    i += 2
                }
                y += step / s
            }
        }

        fun nav() {
            roundRect(4f, 4f, 16f, 16f, 3.5f)
            line(9.5f, 4.5f, 9.5f, 19.5f, stroke * 0.9f)
            line(12.5f, 9f, 17f, 9f, stroke * 0.8f)
            line(12.5f, 12.5f, 17f, 12.5f, stroke * 0.8f)
        }

        fun home() {
            polyline(listOf(4f to 11.5f, 12f to 4.8f, 20f to 11.5f))
            polyline(listOf(6.2f to 10.2f, 6.2f to 19f, 17.8f to 19f, 17.8f to 10.2f))
            polyline(listOf(10.2f to 19f, 10.2f to 13.6f, 13.8f to 13.6f, 13.8f to 19f))
        }

        fun log() {
            roundRect(5f, 4f, 14f, 16f, 2.6f)
            line(8f, 8.5f, 16f, 8.5f, stroke * 0.85f)
            line(8f, 12f, 16f, 12f, stroke * 0.85f)
            line(8f, 15.5f, 13f, 15.5f, stroke * 0.85f)
        }

        fun copy() {
            roundRect(8.5f, 4.5f, 11f, 13.5f, 2.4f)
            polyline(listOf(15.5f to 18f, 6.5f to 18f, 5.5f to 17f, 5.5f to 8f, 6.5f to 7f), width = stroke * 0.9f)
        }

        fun settings() {
            circle(12f, 12f, 3.1f)
            for (i in 0 until 8) {
                val angle = i * PI / 4.0
                val x1 = 12f + (5.4f * cos(angle)).toFloat()
                val y1 = 12f + (5.4f * sin(angle)).toFloat()
                val x2 = 12f + (8.5f * cos(angle)).toFloat()
                val y2 = 12f + (8.5f * sin(angle)).toFloat()
                line(x1, y1, x2, y2)
            }
        }

        fun download() {
            line(12f, 4.5f, 12f, 14.5f)
            polyline(listOf(7.8f to 10.6f, 12f to 14.8f, 16.2f to 10.6f))
            polyline(listOf(4.8f to 15.5f, 4.8f to 19f, 19.2f to 19f, 19.2f to 15.5f))
        }

        fun upload() {
            line(12f, 14.5f, 12f, 4.5f)
            polyline(listOf(7.8f to 8.4f, 12f to 4.2f, 16.2f to 8.4f))
            polyline(listOf(4.8f to 15.5f, 4.8f to 19f, 19.2f to 19f, 19.2f to 15.5f))
        }

        fun star(filled: Boolean) {
            val points = ArrayList<Pair<Float, Float>>(10)
            for (i in 0 until 10) {
                val angle = (-90f + i * 36f) * PI / 180.0
                val r = if (i % 2 == 0) 9.2f else 4.2f
                points += (12f + (r * cos(angle)).toFloat()) to (12f + (r * sin(angle)).toFloat())
            }
            if (filled) {
                fillPolygon(points)
                polyline(points, closed = true, width = stroke * 0.75f)
            } else {
                polyline(points, closed = true, width = stroke * 0.85f)
            }
        }

        fun check() {
            polyline(listOf(4.8f to 12.6f, 9.6f to 17.2f, 19.2f to 6.8f), width = stroke * 1.1f)
        }

        fun close() {
            line(6f, 6f, 18f, 18f)
            line(18f, 6f, 6f, 18f)
        }

        fun refresh() {
            arc(12f, 12f, 7.2f, -60f, 300f)
            polyline(listOf(15.4f to 4.2f, 16.8f to 8.4f, 12.4f to 8.2f))
        }

        fun link() {
            roundRect(3.4f, 9.2f, 9.6f, 5.6f, 2.8f)
            roundRect(11f, 9.2f, 9.6f, 5.6f, 2.8f)
            line(9.2f, 12f, 14.8f, 12f, stroke * 0.8f)
        }

        fun warning() {
            polyline(listOf(12f to 4.4f, 20.4f to 19.2f, 3.6f to 19.2f), closed = true)
            line(12f, 9.2f, 12f, 14.4f)
            dot(12f, 16.9f, 1.15f)
        }

        fun info() {
            circle(12f, 12f, 8.2f)
            line(12f, 11f, 12f, 16.4f)
            dot(12f, 7.9f, 1.15f)
        }

        fun search() {
            circle(10.6f, 10.6f, 6.2f)
            line(15.2f, 15.2f, 20f, 20f)
        }

        fun add() {
            line(12f, 5f, 12f, 19f)
            line(5f, 12f, 19f, 12f)
        }

        fun delete() {
            line(4.8f, 7f, 19.2f, 7f)
            polyline(listOf(8f to 7f, 8.6f to 4.8f, 15.4f to 4.8f, 16f to 7f))
            polyline(listOf(6.4f to 7f, 7.6f to 19.4f, 16.4f to 19.4f, 17.6f to 7f))
            line(10.2f, 10.4f, 10.2f, 16.4f, stroke * 0.85f)
            line(13.8f, 10.4f, 13.8f, 16.4f, stroke * 0.85f)
        }

        fun edit() {
            polyline(listOf(4.8f to 19.2f, 5.6f to 14.6f, 15.6f to 4.6f, 19.4f to 8.4f, 9.4f to 18.4f), closed = true)
            line(13.4f, 6.8f, 17.2f, 10.6f, stroke * 0.85f)
        }

        fun eye(off: Boolean) {
            val pts = listOf(3.2f to 12f, 7.4f to 8f, 12f to 6.8f, 16.6f to 8f, 20.8f to 12f, 16.6f to 16f, 12f to 17.2f, 7.4f to 16f)
            polyline(pts, closed = true)
            circle(12f, 12f, 2.8f)
            if (off) line(4.6f, 4.6f, 19.4f, 19.4f, stroke * 1.05f)
        }

        fun chevron(angleDeg: Float) {
            val angle = angleDeg * PI / 180.0
            val cxStep = cos(angle).toFloat()
            val cyStep = sin(angle).toFloat()
            // 以向右为基准，将 ">" 的两条边按角度旋转
            val ax = 8f
            val ay = -6f
            val bx = 10.4f
            val by = 0f
            val cx = 8f
            val cy = 6f
            fun rot(x: Float, y: Float): Pair<Float, Float> =
                (12f + x * cxStep - y * cyStep) to (12f + x * cyStep + y * cxStep)
            polyline(listOf(rot(ax, ay), rot(bx, by), rot(cx, cy)))
        }

        fun menu() {
            line(5f, 7f, 19f, 7f)
            line(5f, 12f, 19f, 12f)
            line(5f, 17f, 19f, 17f)
        }

        fun user() {
            circle(12f, 8.4f, 3.8f)
            polyline(listOf(4.8f to 19.6f, 6.4f to 15.8f, 9f to 14.2f, 15f to 14.2f, 17.6f to 15.8f, 19.2f to 19.6f))
        }

        fun globe() {
            circle(12f, 12f, 8.2f)
            line(4f, 12f, 20f, 12f, stroke * 0.85f)
            arc(12f, 12f, 8.2f, 0f, 360f, stroke * 0.75f, segments = 18)
            val left = listOf(12f to 3.8f, 8.4f to 8f, 8.4f to 16f, 12f to 20.2f)
            polyline(left, width = stroke * 0.8f)
            val right = listOf(12f to 3.8f, 15.6f to 8f, 15.6f to 16f, 12f to 20.2f)
            polyline(right, width = stroke * 0.8f)
        }

        fun volume() {
            polyline(listOf(4.4f to 9.6f, 8.4f to 9.6f, 12.4f to 5.6f, 12.4f to 18.4f, 8.4f to 14.4f, 4.4f to 14.4f), closed = true)
            arc(13.6f, 12f, 3.4f, -55f, 110f, stroke * 0.85f, 6)
            arc(13.6f, 12f, 5.8f, -55f, 110f, stroke * 0.85f, 8)
        }

        fun mic() {
            roundRect(9f, 4f, 6f, 10f, 3f)
            arc(12f, 11.4f, 5.4f, 20f, 140f, stroke * 0.9f, 8)
            line(12f, 16.8f, 12f, 19.6f)
            line(8.6f, 19.6f, 15.4f, 19.6f)
        }

        fun bell() {
            polyline(listOf(6f to 16.8f, 6.8f to 9.6f, 12f to 5.8f, 17.2f to 9.6f, 18f to 16.8f))
            line(4.4f, 16.8f, 19.6f, 16.8f)
            arc(12f, 18.4f, 2f, 0f, 180f, stroke * 0.85f, 6)
        }

        fun play() {
            polyline(listOf(8f to 5.2f, 18.6f to 12f, 8f to 18.8f), closed = true)
        }

        fun pause() {
            line(9f, 5.4f, 9f, 18.6f, stroke * 1.3f)
            line(15f, 5.4f, 15f, 18.6f, stroke * 1.3f)
        }

        fun lock(locked: Boolean) {
            roundRect(5.4f, 10.6f, 13.2f, 9.2f, 2.4f)
            if (locked) {
                arc(12f, 10.6f, 4f, 180f, 180f, segments = 8)
                line(8f, 10.6f, 8f, 8.6f)
                line(16f, 10.6f, 16f, 8.6f)
            } else {
                arc(12f, 10.6f, 4f, 180f, 180f, segments = 8)
                line(16f, 10.6f, 16f, 7f)
            }
            dot(12f, 15.2f, 1.2f)
        }

        fun image() {
            roundRect(4f, 5f, 16f, 14f, 2.6f)
            polyline(listOf(5.4f to 16.8f, 9.4f to 12.2f, 12.4f to 15.2f, 14.8f to 12.8f, 18.6f to 16.8f), width = stroke * 0.85f)
            circle(15.8f, 8.8f, 1.3f)
        }

        fun fallbackMark() {
            circle(12f, 12f, 7.8f)
            dot(12f, 12f, 2f)
        }
    }
}
