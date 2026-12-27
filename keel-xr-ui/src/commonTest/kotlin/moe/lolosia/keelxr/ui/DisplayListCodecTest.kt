package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor

class DisplayListCodecTest {

    @Test
    fun encodeDecodeRoundTripsAllCommandsAndRejectsCorruptBytes() {
        val list = DisplayList(
            width = 320f,
            height = 240f,
            backgroundColor = UiColor(0x80112233u),
            commands = listOf(
                DrawCommand.RoundRect(
                    1f, 2f, 3f, 4f, 5f,
                    fill = UiColor(0xFF102030u),
                    fillGradientEnd = UiColor(0xFF405060u),
                    border = UiColor(0xFF708090u),
                    borderWidth = 1.5f,
                    shadowColor = UiColor(0x40000000u),
                    shadowBlur = 8f,
                    shadowOffsetY = 3f,
                ),
                DrawCommand.Text(6f, 7f, "你好 KXDL", 12f, UiColor(0xFFFFFFFFu), weight = 600, maxWidth = 100f, maxHeight = 20f),
                DrawCommand.Line(1f, 2f, 3f, 4f, UiColor(0xFF00FF00u), width = 2f),
                DrawCommand.Circle(10f, 11f, 12f, fill = UiColor(0xFF0000FFu), border = UiColor(0xFFFFFFFFu), borderWidth = 1f),
                DrawCommand.PushClip(0f, 0f, 100f, 50f, radius = 6f),
                DrawCommand.PopClip,
            ),
        )
        val encoded = DisplayListCodec.encode(list)
        val decoded = DisplayListCodec.decode(encoded)
        assertEquals(list, decoded)
        assertNull(DisplayListCodec.decode(byteArrayOf(1, 2, 3)))
        assertNull(DisplayListCodec.decode(encoded.copyOf(encoded.size - 3)))
        val badMagic = encoded.copyOf()
        badMagic[0] = 'X'.code.toByte()
        assertNull(DisplayListCodec.decode(badMagic))
    }
}
