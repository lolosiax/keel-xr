package moe.lolosia.keelxr.ui.graphics

import moe.lolosia.keelxr.ui.runtime.ImageFit

/**
 * DisplayList 的紧凑二进制编码（小端），供 Kotlin 与 C++ 渲染器共享。
 *
 * 布局：magic "KXDL" + u16 version + u16 reserved + f32 width/height + u32 background + u32 commandCount，
 * v2 追加 u32 imageCount 与图片资源表（string id + u32 width/height/byteLen + RGBA8 字节），
 * 随后是逐条指令（u8 opcode + 字段）；颜色按 ARGB u32 写出，字符串为 u32 字节数 + UTF-8。
 * 解码兼容 v1（无资源表）与 v2。
 */
object DisplayListCodec {

    private const val VERSION_V1 = 1
    private const val VERSION = 2
    private const val OP_ROUND_RECT = 1
    private const val OP_TEXT = 2
    private const val OP_LINE = 3
    private const val OP_CIRCLE = 4
    private const val OP_PUSH_CLIP = 5
    private const val OP_POP_CLIP = 6
    private const val OP_TEXT_EXT = 7
    private const val OP_IMAGE = 8
    private const val MAX_IMAGE_DIMENSION = 8192
    private const val MAX_IMAGE_BYTES = 64L * 1024 * 1024

    fun encode(list: DisplayList): ByteArray {
        val out = Sink()
        out.u8('K'.code)
        out.u8('X'.code)
        out.u8('D'.code)
        out.u8('L'.code)
        out.u16(VERSION)
        out.u16(0)
        out.f32(list.width)
        out.f32(list.height)
        out.u32(list.backgroundColor.argb.toLong())
        out.u32(list.commands.size.toLong())
        out.u32(list.images.size.toLong())
        for (image in list.images.values) {
            out.string(image.id)
            out.u32(image.width.toLong())
            out.u32(image.height.toLong())
            out.u32(image.pixels.size.toLong())
            out.bytes(image.pixels)
        }
        for (command in list.commands) {
            when (command) {
                is DrawCommand.RoundRect -> {
                    out.u8(OP_ROUND_RECT)
                    out.f32(command.x)
                    out.f32(command.y)
                    out.f32(command.width)
                    out.f32(command.height)
                    out.f32(command.radius)
                    out.u32(command.fill.argb.toLong())
                    out.u32(command.fillGradientEnd.argb.toLong())
                    out.u32(command.border.argb.toLong())
                    out.f32(command.borderWidth)
                    out.u32(command.shadowColor.argb.toLong())
                    out.f32(command.shadowBlur)
                    out.f32(command.shadowOffsetY)
                }
                is DrawCommand.Text -> {
                    // 只有带扩展属性的文本才用新 opcode，旧帧保持 OP_TEXT 字节布局不变
                    if (command.monospace) {
                        out.u8(OP_TEXT_EXT)
                    } else {
                        out.u8(OP_TEXT)
                    }
                    out.f32(command.x)
                    out.f32(command.y)
                    out.f32(command.fontSize)
                    out.u32(command.weight.toLong())
                    out.u32(command.color.argb.toLong())
                    out.f32(command.maxWidth)
                    out.f32(command.maxHeight)
                    if (command.monospace) {
                        out.u32(1L)
                    }
                    out.string(command.text)
                }
                is DrawCommand.Line -> {
                    out.u8(OP_LINE)
                    out.f32(command.x1)
                    out.f32(command.y1)
                    out.f32(command.x2)
                    out.f32(command.y2)
                    out.f32(command.width)
                    out.u32(command.color.argb.toLong())
                }
                is DrawCommand.Circle -> {
                    out.u8(OP_CIRCLE)
                    out.f32(command.cx)
                    out.f32(command.cy)
                    out.f32(command.radius)
                    out.u32(command.fill.argb.toLong())
                    out.u32(command.border.argb.toLong())
                    out.f32(command.borderWidth)
                }
                is DrawCommand.PushClip -> {
                    out.u8(OP_PUSH_CLIP)
                    out.f32(command.x)
                    out.f32(command.y)
                    out.f32(command.width)
                    out.f32(command.height)
                    out.f32(command.radius)
                }
                DrawCommand.PopClip -> out.u8(OP_POP_CLIP)
                is DrawCommand.Image -> {
                    out.u8(OP_IMAGE)
                    out.f32(command.x)
                    out.f32(command.y)
                    out.f32(command.width)
                    out.f32(command.height)
                    out.f32(command.cornerRadius)
                    out.f32(command.opacity)
                    out.u32(command.fit.ordinal.toLong())
                    out.string(command.imageId)
                }
            }
        }
        return out.toByteArray()
    }

    /** 解码 KXDL 字节；magic/版本/边界任一不合法返回 null（外部插件提交内容帧时使用）。 */
    fun decode(bytes: ByteArray): DisplayList? {
        val src = Source(bytes)
        if (src.u8() != 'K'.code || src.u8() != 'X'.code || src.u8() != 'D'.code || src.u8() != 'L'.code) return null
        val version = src.u16()
        if (version != VERSION_V1 && version != VERSION) return null
        if (src.u16() != 0) return null
        val width = src.f32()
        val height = src.f32()
        val background = UiColor(src.u32().toUInt())
        val count = src.u32().toLong()
        if (!src.ok || count < 0 || count > 1_000_000L) return null
        val images = LinkedHashMap<String, ImageResource>()
        if (version == VERSION) {
            val resourceCount = src.u32().toLong()
            if (!src.ok || resourceCount < 0 || resourceCount > 4096L) return null
            repeat(resourceCount.toInt()) {
                val id = src.string() ?: return null
                val w = src.u32()
                val h = src.u32()
                val len = src.u32()
                if (!src.ok || id.isEmpty() || w <= 0 || h <= 0 || w > MAX_IMAGE_DIMENSION || h > MAX_IMAGE_DIMENSION) return null
                val expected = w * h * 4L
                if (len != expected || len > MAX_IMAGE_BYTES) return null
                val pixels = src.bytes(len.toInt()) ?: return null
                val resource = runCatching { ImageResource(id, w.toInt(), h.toInt(), pixels) }.getOrNull() ?: return null
                images[id] = resource
            }
        }
        val commands = ArrayList<DrawCommand>(count.toInt())
        repeat(count.toInt()) {
            when (val op = src.u8()) {
                OP_ROUND_RECT -> commands += DrawCommand.RoundRect(
                    x = src.f32(),
                    y = src.f32(),
                    width = src.f32(),
                    height = src.f32(),
                    radius = src.f32(),
                    fill = UiColor(src.u32().toUInt()),
                    fillGradientEnd = UiColor(src.u32().toUInt()),
                    border = UiColor(src.u32().toUInt()),
                    borderWidth = src.f32(),
                    shadowColor = UiColor(src.u32().toUInt()),
                    shadowBlur = src.f32(),
                    shadowOffsetY = src.f32(),
                )
                OP_TEXT -> {
                    val x = src.f32()
                    val y = src.f32()
                    val fontSize = src.f32()
                    val weight = src.u32().toInt()
                    val color = UiColor(src.u32().toUInt())
                    val maxWidth = src.f32()
                    val maxHeight = src.f32()
                    val text = src.string() ?: return null
                    commands += DrawCommand.Text(
                        x = x,
                        y = y,
                        text = text,
                        fontSize = fontSize,
                        color = color,
                        weight = weight,
                        maxWidth = maxWidth,
                        maxHeight = maxHeight,
                    )
                }
                OP_TEXT_EXT -> {
                    val x = src.f32()
                    val y = src.f32()
                    val fontSize = src.f32()
                    val weight = src.u32().toInt()
                    val color = UiColor(src.u32().toUInt())
                    val maxWidth = src.f32()
                    val maxHeight = src.f32()
                    val flags = src.u32()
                    val text = src.string() ?: return null
                    commands += DrawCommand.Text(
                        x = x,
                        y = y,
                        text = text,
                        fontSize = fontSize,
                        color = color,
                        weight = weight,
                        maxWidth = maxWidth,
                        maxHeight = maxHeight,
                        monospace = (flags and 1L) != 0L,
                    )
                }
                OP_LINE -> {
                    val x1 = src.f32()
                    val y1 = src.f32()
                    val x2 = src.f32()
                    val y2 = src.f32()
                    val width = src.f32()
                    val color = UiColor(src.u32().toUInt())
                    commands += DrawCommand.Line(
                        x1 = x1,
                        y1 = y1,
                        x2 = x2,
                        y2 = y2,
                        color = color,
                        width = width,
                    )
                }
                OP_CIRCLE -> commands += DrawCommand.Circle(
                    cx = src.f32(),
                    cy = src.f32(),
                    radius = src.f32(),
                    fill = UiColor(src.u32().toUInt()),
                    border = UiColor(src.u32().toUInt()),
                    borderWidth = src.f32(),
                )
                OP_PUSH_CLIP -> commands += DrawCommand.PushClip(
                    x = src.f32(),
                    y = src.f32(),
                    width = src.f32(),
                    height = src.f32(),
                    radius = src.f32(),
                )
                OP_POP_CLIP -> commands += DrawCommand.PopClip
                OP_IMAGE -> {
                    val x = src.f32()
                    val y = src.f32()
                    val w = src.f32()
                    val h = src.f32()
                    val radius = src.f32()
                    val opacity = src.f32()
                    val fitOrdinal = src.u32()
                    val imageId = src.string() ?: return null
                    val fit = ImageFit.entries.getOrNull(fitOrdinal.toInt()) ?: return null
                    commands += DrawCommand.Image(
                        x = x,
                        y = y,
                        width = w,
                        height = h,
                        imageId = imageId,
                        fit = fit,
                        cornerRadius = radius,
                        opacity = opacity,
                    )
                }
                else -> {
                    @Suppress("UNUSED_EXPRESSION")
                    op
                    return null
                }
            }
            if (!src.ok) return null
        }
        if (!src.ok) return null
        return DisplayList(width, height, background, commands, images)
    }

    private class Source(private val data: ByteArray) {
        private var pos = 0
        var ok: Boolean = true
            private set

        private fun need(count: Int): Boolean {
            if (!ok || count < 0 || pos + count > data.size) {
                ok = false
                return false
            }
            return true
        }

        fun bytes(length: Int): ByteArray? {
            if (!need(length)) return null
            val out = data.copyOfRange(pos, pos + length)
            pos += length
            return out
        }

        fun u8(): Int {
            if (!need(1)) return 0
            return data[pos++].toInt() and 0xFF
        }

        fun u16(): Int {
            if (!need(2)) return 0
            val a = data[pos++].toInt() and 0xFF
            val b = data[pos++].toInt() and 0xFF
            return a or (b shl 8)
        }

        fun u32(): Long {
            if (!need(4)) return 0L
            var value = 0L
            for (i in 0 until 4) {
                value = value or ((data[pos++].toLong() and 0xFFL) shl (8 * i))
            }
            return value
        }

        fun f32(): Float = Float.fromBits(u32().toInt())

        fun string(): String? {
            val length = u32()
            if (!ok || length < 0 || length > 1_000_000L) return null
            val len = length.toInt()
            if (!need(len)) return null
            val text = data.decodeToString(pos, pos + len)
            pos += len
            return text
        }
    }

    private class Sink {
        private var buffer = ByteArray(2048)
        private var size = 0

        private fun ensure(extra: Int) {
            if (size + extra <= buffer.size) return
            var next = buffer.size * 2
            while (next < size + extra) next *= 2
            buffer = buffer.copyOf(next)
        }

        fun u8(value: Int) {
            ensure(1)
            buffer[size++] = (value and 0xFF).toByte()
        }

        fun u16(value: Int) {
            ensure(2)
            buffer[size++] = (value and 0xFF).toByte()
            buffer[size++] = ((value shr 8) and 0xFF).toByte()
        }

        fun u32(value: Long) {
            ensure(4)
            for (i in 0 until 4) buffer[size++] = ((value shr (8 * i)) and 0xFF).toByte()
        }

        fun f32(value: Float) {
            u32(value.toRawBits().toLong() and 0xFFFFFFFFL)
        }

        fun string(text: String) {
            val bytes = text.encodeToByteArray()
            u32(bytes.size.toLong())
            ensure(bytes.size)
            bytes.copyInto(buffer, size)
            size += bytes.size
        }

        fun bytes(data: ByteArray) {
            ensure(data.size)
            data.copyInto(buffer, size)
            size += data.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }
}
