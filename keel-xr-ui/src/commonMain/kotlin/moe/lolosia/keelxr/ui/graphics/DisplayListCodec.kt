package moe.lolosia.keelxr.ui.graphics

/**
 * DisplayList 的紧凑二进制编码（小端），供 Kotlin 与 C++ 渲染器共享。
 *
 * 布局：magic "KXDL" + u16 version + u16 reserved + f32 width/height + u32 background + u32 commandCount，
 * 随后是逐条指令（u8 opcode + 字段）；颜色按 ARGB u32 写出，字符串为 u32 字节数 + UTF-8。
 */
object DisplayListCodec {

    private const val VERSION = 1
    private const val OP_ROUND_RECT = 1
    private const val OP_TEXT = 2
    private const val OP_LINE = 3
    private const val OP_CIRCLE = 4
    private const val OP_PUSH_CLIP = 5
    private const val OP_POP_CLIP = 6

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
                    out.u8(OP_TEXT)
                    out.f32(command.x)
                    out.f32(command.y)
                    out.f32(command.fontSize)
                    out.u32(command.weight.toLong())
                    out.u32(command.color.argb.toLong())
                    out.f32(command.maxWidth)
                    out.f32(command.maxHeight)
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
            }
        }
        return out.toByteArray()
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

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }
}
