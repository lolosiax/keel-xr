package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.SizeClass
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

class UiCoreTest {

    private fun runtime(width: Float = 760f, height: Float = 960f): UiRuntime =
        UiRuntime(VrcTheme(VrcColorSchemePresets.default), WidgetGalleryScreen()).apply {
            resize(width, height)
        }

    @Test
    fun displayListEncodesWithValidHeader() {
        val list = runtime().displayList()
        val bytes = DisplayListCodec.encode(list)
        assertTrue(bytes.size > 16)
        assertEquals('K'.code.toByte(), bytes[0])
        assertEquals('X'.code.toByte(), bytes[1])
        assertEquals('D'.code.toByte(), bytes[2])
        assertEquals('L'.code.toByte(), bytes[3])
        assertEquals(2, bytes[4].toInt() and 0xFF)
        assertTrue(list.commands.isNotEmpty())
    }

    @Test
    fun pointerClickTriggersButtonAndRebuilds() {
        val rt = runtime()
        val before = rt.revision
        val target = rt.findInteractive("btn.primary")
        assertNotNull(target)
        rt.onPointerMove(target.x + target.width / 2f, target.y + target.height / 2f)
        rt.onPointerDown(target.x + target.width / 2f, target.y + target.height / 2f)
        rt.onPointerUp(target.x + target.width / 2f, target.y + target.height / 2f)
        assertEquals(1f, rt.state.number("clicks"))
        assertTrue(rt.revision > before)
    }

    @Test
    fun pointerStateIsolatedPerPointer() {
        val rt = runtime()
        val first = rt.findInteractive("btn.primary")
        val second = rt.findInteractive("btn.secondary")
        assertNotNull(first)
        assertNotNull(second)
        // 两个指针同时按下两个按钮，松开其中一个不应影响另一个的按下状态
        val (x1, y1) = (first.x + first.width / 2f) to (first.y + first.height / 2f)
        val (x2, y2) = (second.x + second.width / 2f) to (second.y + second.height / 2f)
        assertTrue(rt.onPointerDown(x1, y1, pointer = 1))
        assertTrue(rt.onPointerDown(x2, y2, pointer = 2))
        assertEquals("btn.secondary", rt.pressedId)
        assertTrue(rt.onPointerUp(x1, y1, pointer = 1))
        assertEquals(1f, rt.state.number("clicks"))
        assertEquals("btn.secondary", rt.pressedId)
        assertTrue(rt.onPointerUp(x2, y2, pointer = 2))
        assertEquals(2f, rt.state.number("clicks"))
        assertEquals(null, rt.pressedId)
    }

    @Test
    fun themeChipSwitchesPalette() {
        val rt = runtime(960f, 760f)
        val target = rt.findInteractive("theme.purple-white")
        assertNotNull(target)
        rt.onPointerDown(target.x + target.width / 2f, target.y + target.height / 2f)
        rt.onPointerUp(target.x + target.width / 2f, target.y + target.height / 2f)
        assertEquals(VrcColorSchemePresets.PurpleWhite.id, rt.theme.colors.id)
    }

    @Test
    fun breakpointsFollow600And900() {
        val rt = runtime()
        rt.resize(360f, 720f)
        assertEquals(SizeClass.Compact, rt.sizeClass)
        rt.resize(700f, 800f)
        assertEquals(SizeClass.Medium, rt.sizeClass)
        rt.resize(1000f, 760f)
        assertEquals(SizeClass.Expanded, rt.sizeClass)
    }

    @Test
    fun transparentBackgroundOverrideAppliesToDisplayList() {
        val rt = runtime()
        assertEquals(rt.theme.colors.canvas.argb, rt.displayList().backgroundColor.argb)
        rt.setBackgroundOverride(moe.lolosia.keelxr.ui.graphics.UiColor.Transparent)
        assertEquals(0u, rt.displayList().backgroundColor.argb)
        rt.setBackgroundOverride(null)
        assertEquals(rt.theme.colors.canvas.argb, rt.displayList().backgroundColor.argb)
    }

    @Test
    fun customThemeDerivesFromSeed() {
        val seed = moe.lolosia.keelxr.ui.graphics.UiColor.opaque(0xF2763D)
        val light = VrcColorSchemePresets.all.first()
        val custom = moe.lolosia.keelxr.ui.theme.VrcColorScheme.derive(seed, light.mode)
        assertEquals("custom", custom.id)
        assertTrue(custom.accent.argb == seed.argb)
    }

    @Test
    fun textFieldAcceptsKeyboardEventsAndReleasesFocus() {
        val rt = runtime()
        val field = rt.findInteractive("field.nickname")
        assertNotNull(field)
        rt.onPointerDown(field.x + field.width / 2f, field.y + field.height / 2f)
        assertTrue(rt.isTextInputFocused())
        assertTrue(rt.onKeyChar('你'.code))
        assertTrue(rt.onKeyChar('a'.code))
        assertEquals("你a", rt.state.text("nickname"))
        assertTrue(rt.onKeyBackspace())
        assertEquals("你", rt.state.text("nickname"))
        // 系统键盘关闭：仅释放焦点，已输入内容保留
        assertTrue(rt.onKeyClose())
        assertFalse(rt.isTextInputFocused())
        assertFalse(rt.onKeyChar('x'.code))
        assertEquals("你", rt.state.text("nickname"))
        // 重新聚焦后 Enter 提交并收起焦点
        rt.onPointerDown(field.x + field.width / 2f, field.y + field.height / 2f)
        assertTrue(rt.isTextInputFocused())
        assertTrue(rt.onKeyEnter())
        assertFalse(rt.isTextInputFocused())
        assertFalse(rt.onKeyBackspace())
    }
}
