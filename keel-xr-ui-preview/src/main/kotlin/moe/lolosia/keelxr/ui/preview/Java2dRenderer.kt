package moe.lolosia.keelxr.ui.preview

import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.ImageResource
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.ImageFit
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics

/** JVM 预览/接触表用 Java2D 光栅后端；只执行 DisplayList，与原生 D2D 后端语义对齐。 */
object Java2dRenderer {

    private val measureImage = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
    private val measureGraphics: Graphics2D = measureImage.createGraphics()

    /** 让 UiTextMetrics 使用与 Java2D 渲染完全相同的字体度量，避免 m 等宽字符导致光标累计偏移。 */
    fun installTextMeasurement() {
        UiTextMetrics.widthProvider = { text, fontSize, weight, monospace ->
            measureTextWidth(text, fontSize, weight, monospace)
        }
    }

    private fun fontFor(fontSize: Float, weight: Int, monospace: Boolean): Font {
        val style = if (weight >= 600) Font.BOLD else Font.PLAIN
        val family = if (monospace) "Consolas" else "Microsoft YaHei UI"
        return Font(family, style, fontSize.toInt().coerceAtLeast(8))
    }

    private fun measureTextWidth(text: String, fontSize: Float, weight: Int, monospace: Boolean): Float {
        if (text.isEmpty()) return 0f
        synchronized(measureGraphics) {
            measureGraphics.font = fontFor(fontSize, weight, monospace)
            return measureGraphics.fontMetrics.stringWidth(text).toFloat()
        }
    }

    fun render(list: DisplayList, width: Int, height: Int): BufferedImage {
        val image = BufferedImage(max(1, width), max(1, height), BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        prepareGraphics(g)
        g.color = awt(list.backgroundColor)
        g.fillRect(0, 0, width, height)
        execute(g, list)
        g.dispose()
        return image
    }

    /** 把透明/半透明 DisplayList 叠绘到已有图像上（演示里的虚拟键盘/候选条 Overlay 层）。 */
    fun composeInto(target: BufferedImage, list: DisplayList) {
        val g = target.createGraphics()
        prepareGraphics(g)
        val background = awt(list.backgroundColor)
        if (background.alpha > 0) {
            g.color = background
            g.fillRect(0, 0, max(1, list.width.toInt()), max(1, list.height.toInt()))
        }
        execute(g, list)
        g.dispose()
    }

    private fun prepareGraphics(g: Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    }

    private fun execute(g: Graphics2D, list: DisplayList) {
        val clipStack = ArrayDeque<java.awt.Shape?>()
        var currentClip: java.awt.Shape? = null
        val imageCache = HashMap<String, BufferedImage>()
        for (command in list.commands) {
            when (command) {
                is DrawCommand.RoundRect -> drawRoundRect(g, command)
                is DrawCommand.Text -> drawText(g, command)
                is DrawCommand.Line -> {
                    g.color = awt(command.color)
                    g.stroke = BasicStroke(command.width.coerceAtLeast(0.5f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g.draw(Line2D.Float(command.x1, command.y1, command.x2, command.y2))
                }
                is DrawCommand.Circle -> drawCircle(g, command)
                is DrawCommand.PushClip -> {
                    clipStack.addLast(currentClip)
                    val shape = RoundRectangle2D.Float(
                        command.x,
                        command.y,
                        command.width,
                        command.height,
                        command.radius * 2f,
                        command.radius * 2f,
                    )
                    currentClip = if (currentClip == null) shape else java.awt.geom.Area(currentClip).apply { intersect(java.awt.geom.Area(shape)) }
                    g.clip = currentClip
                }
                DrawCommand.PopClip -> {
                    currentClip = if (clipStack.isNotEmpty()) clipStack.removeLast() else null
                    g.clip = currentClip
                }
                is DrawCommand.Image -> drawImage(g, command, list.images, imageCache)
            }
        }
    }

    private fun drawImage(
        g: Graphics2D,
        c: DrawCommand.Image,
        resources: Map<String, ImageResource>,
        cache: MutableMap<String, BufferedImage>,
    ) {
        if (c.width <= 0f || c.height <= 0f || c.opacity <= 0.001f) return
        val resource = resources[c.imageId] ?: return
        val image = cache.getOrPut(resource.id) { toBufferedImage(resource) }
        val iw = image.width.toFloat()
        val ih = image.height.toFloat()
        if (iw <= 0f || ih <= 0f) return
        val dx: Float
        val dy: Float
        val dw: Float
        val dh: Float
        var sx = 0f
        var sy = 0f
        var sw = iw
        var sh = ih
        when (c.fit) {
            ImageFit.Fill -> {
                dx = c.x
                dy = c.y
                dw = c.width
                dh = c.height
            }
            ImageFit.Contain -> {
                val scale = min(c.width / iw, c.height / ih)
                dw = iw * scale
                dh = ih * scale
                dx = c.x + (c.width - dw) / 2f
                dy = c.y + (c.height - dh) / 2f
            }
            ImageFit.Cover -> {
                val scale = max(c.width / iw, c.height / ih)
                sw = min(iw, c.width / scale)
                sh = min(ih, c.height / scale)
                sx = (iw - sw) / 2f
                sy = (ih - sh) / 2f
                dx = c.x
                dy = c.y
                dw = c.width
                dh = c.height
            }
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            if (c.cornerRadius > 0f) {
                val radius = min(c.cornerRadius, min(c.width, c.height) / 2f)
                g2.clip(RoundRectangle2D.Float(c.x, c.y, c.width, c.height, radius * 2f, radius * 2f))
            }
            if (c.opacity < 0.999f) {
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, c.opacity.coerceIn(0f, 1f))
            }
            val transform = AffineTransform()
            transform.translate(dx.toDouble(), dy.toDouble())
            transform.scale((dw / sw).toDouble(), (dh / sh).toDouble())
            transform.translate(-sx.toDouble(), -sy.toDouble())
            g2.drawImage(image, transform, null)
        } finally {
            g2.dispose()
        }
    }

    private fun toBufferedImage(resource: ImageResource): BufferedImage {
        val pixels = resource.pixels
        val stride = resource.width
        val ints = IntArray(stride * resource.height)
        for (i in ints.indices) {
            val offset = i * 4
            val r = pixels[offset].toInt() and 0xFF
            val g = pixels[offset + 1].toInt() and 0xFF
            val b = pixels[offset + 2].toInt() and 0xFF
            val a = pixels[offset + 3].toInt() and 0xFF
            ints[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val image = BufferedImage(stride, resource.height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, stride, resource.height, ints, 0, stride)
        return image
    }

    private fun drawRoundRect(g: Graphics2D, c: DrawCommand.RoundRect) {
        if (c.width <= 0f || c.height <= 0f) return
        val radius = min(c.radius, min(c.width, c.height) / 2f).coerceAtLeast(0f)
        if (c.shadowColor.alpha > 0.001f && c.shadowBlur > 0f) {
            val layers = 4
            for (i in 0 until layers) {
                val spread = c.shadowBlur * (i + 1) / layers
                val alpha = c.shadowColor.alpha * 0.22f * (1f - i * 0.18f)
                g.color = awt(c.shadowColor.withAlpha(alpha.coerceIn(0f, 1f)))
                g.fill(
                    RoundRectangle2D.Float(
                        c.x - spread / 2f,
                        c.y + c.shadowOffsetY - spread / 2f,
                        c.width + spread,
                        c.height + spread,
                        (radius + spread / 2f) * 2f,
                        (radius + spread / 2f) * 2f,
                    ),
                )
            }
        }
        val shape = RoundRectangle2D.Float(c.x, c.y, c.width, c.height, radius * 2f, radius * 2f)
        if (c.fill.alpha > 0.001f) {
            g.paint = if (c.fillGradientEnd.alpha > 0.001f && c.fillGradientEnd != c.fill) {
                GradientPaint(c.x, c.y, awt(c.fill), c.x, c.y + c.height, awt(c.fillGradientEnd))
            } else {
                awt(c.fill)
            }
            g.fill(shape)
        }
        if (c.border.alpha > 0.001f && c.borderWidth > 0f) {
            g.paint = awt(c.border)
            g.stroke = BasicStroke(c.borderWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(shape)
        }
    }

    private fun drawCircle(g: Graphics2D, c: DrawCommand.Circle) {
        val shape = Ellipse2D.Float(c.cx - c.radius, c.cy - c.radius, c.radius * 2f, c.radius * 2f)
        if (c.fill.alpha > 0.001f) {
            g.color = awt(c.fill)
            g.fill(shape)
        }
        if (c.border.alpha > 0.001f && c.borderWidth > 0f) {
            g.color = awt(c.border)
            g.stroke = BasicStroke(c.borderWidth)
            g.draw(shape)
        }
    }

    private fun drawText(g: Graphics2D, c: DrawCommand.Text) {
        if (c.text.isEmpty() || c.fontSize <= 0f || c.color.alpha <= 0.001f) return
        val font = fontFor(c.fontSize, c.weight, c.monospace)
        g.font = font
        g.color = awt(c.color)
        val fm = g.fontMetrics
        val lineHeight = c.fontSize * 1.45f
        val lines = wrapLines(c.text, fm, c.maxWidth)
        val maxLines = if (c.maxHeight > 0f) ceil(c.maxHeight / lineHeight).toInt().coerceAtLeast(1) else lines.size
        val baselineOffset = fm.ascent.toFloat()
        var index = 0
        for (line in lines) {
            if (index >= maxLines) break
            g.drawString(line, c.x, c.y + baselineOffset + index * lineHeight)
            index += 1
        }
    }

    private fun wrapLines(text: String, fm: java.awt.FontMetrics, maxWidth: Float): List<String> {
        val paragraphs = text.split('\n')
        if (maxWidth <= 0f) return paragraphs
        val lines = mutableListOf<String>()
        for (paragraph in paragraphs) {
            if (paragraph.isEmpty()) {
                lines += ""
                continue
            }
            val builder = StringBuilder()
            var i = 0
            while (i < paragraph.length) {
                val cp = paragraph.codePointAt(i)
                val count = Character.charCount(cp)
                val piece = paragraph.substring(i, i + count)
                if (builder.isNotEmpty() && fm.stringWidth(builder.toString() + piece) > maxWidth) {
                    lines += builder.toString()
                    builder.setLength(0)
                    if (piece == " ") {
                        i += count
                        continue
                    }
                }
                builder.append(piece)
                i += count
            }
            if (builder.isNotEmpty()) lines += builder.toString()
        }
        return if (lines.isEmpty()) listOf("") else lines
    }

    private fun awt(color: UiColor): Color =
        Color(color.red, color.green, color.blue, (color.alpha * 255f).toInt().coerceIn(0, 255))
}
