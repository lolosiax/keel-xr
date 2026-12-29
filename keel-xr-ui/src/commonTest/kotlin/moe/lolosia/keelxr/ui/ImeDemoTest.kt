package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.ime.KeyboardControl
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardAction
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardCompositor
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardGeometry
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardHit
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardState
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

class ImeDemoTest {

    private class FieldScreen : UiScreen {
        override fun build(ui: UiScope, runtime: UiRuntime) {
            ui.column(modifier = Modifier().fillMaxWidth().padding(24f)) {
                textField(
                    id = "field",
                    value = runtime.state.text("value"),
                    maxLength = runtime.state.number("maxLength").toInt(),
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        runtime.state.setText("value", it)
                        runtime.invalidate()
                    },
                    onSubmit = { runtime.state.setText("submitted", it) },
                )
            }
        }
    }

    private fun runtime(): UiRuntime {
        val rt = UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), FieldScreen())
        rt.resize(600f, 400f)
        val field = rt.findInteractive("field")
        assertNotNull(field)
        rt.onPointerDown(field.x + field.width - 8f, field.y + field.height / 2f)
        rt.onPointerUp(field.x + field.width - 8f, field.y + field.height / 2f)
        assertTrue(rt.isTextInputFocused())
        return rt
    }

    @Test
    fun caretInsertDeleteAndMovement() {
        val rt = runtime()
        assertTrue(rt.onKeyChar('h'.code))
        assertTrue(rt.onKeyChar('i'.code))
        assertEquals("hi", rt.state.text("value"))
        assertTrue(rt.moveCaretTo(1))
        assertTrue(rt.onKeyChar('X'.code))
        assertEquals("hXi", rt.state.text("value"))
        assertEquals(2, rt.caretIndex)
        assertTrue(rt.onKeyDelete())
        assertEquals("hX", rt.state.text("value"))
        assertTrue(rt.onKeyBackspace())
        assertEquals("h", rt.state.text("value"))
        assertEquals(1, rt.caretIndex)
        assertTrue(rt.onKeyHome())
        assertEquals(0, rt.caretIndex)
        assertFalse(rt.onKeyBackspace())
        assertTrue(rt.onKeyEnd())
        assertEquals(1, rt.caretIndex)
    }

    @Test
    fun caretClickPtMovesCursorByPosition() {
        val rt = runtime()
        assertTrue(rt.insertText("abcdef"))
        val field = rt.findInteractive("field")!!
        // 点击输入框最左侧内部区域应把光标放到开头
        rt.onPointerDown(field.x + 2f, field.y + field.height / 2f)
        rt.onPointerUp(field.x + 2f, field.y + field.height / 2f)
        assertEquals(0, rt.caretIndex)
        assertTrue(rt.onKeyChar('0'.code))
        assertEquals("0abcdef", rt.state.text("value"))
    }

    @Test
    fun compositionDisplayAndCommitAtCaret() {
        val rt = runtime()
        assertTrue(rt.insertText("ab"))
        assertTrue(rt.moveCaretTo(1))
        assertTrue(rt.setImeComposition("nihao", 2))
        assertTrue(rt.isComposing)
        assertEquals("ab", rt.state.text("value"))
        val texts = rt.displayList().commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.any { it == "nihao" }, "预编辑串应作为独立文本 run 绘制")
        assertTrue(texts.any { it == "a" })
        assertTrue(texts.any { it == "b" })
        // Esc 优先取消组合而不清除焦点
        assertTrue(rt.onKeyEscape())
        assertFalse(rt.isComposing)
        assertTrue(rt.isTextInputFocused())
        // 再次组合后提交候选文本
        assertTrue(rt.setImeComposition("ni", 2))
        assertTrue(rt.commitImeText("你"))
        assertFalse(rt.isComposing)
        assertEquals("a你b", rt.state.text("value"))
        assertEquals(2, rt.caretIndex)
    }

    @Test
    fun compositionRespectsMaxLengthAndNumericFilter() {
        val rt = runtime()
        rt.state.setNumber("maxLength", 2f)
        rt.invalidate()
        assertTrue(rt.onKeyChar('1'.code))
        assertTrue(rt.onKeyChar('2'.code))
        assertFalse(rt.onKeyChar('3'.code))
        assertFalse(rt.insertText("3"))
        assertEquals("12", rt.state.text("value"))
    }

    @Test
    fun virtualKeyboardGeometryAndHitTesting() {
        val candidates = (0 until 20).map { "候选$it" }
        val state = VirtualKeyboardState(inputMethodLabel = "搜狗")
        val layout = VirtualKeyboardGeometry.layout(1280f, 800f, state, candidates)
        assertEquals(5, layout.keys.groupBy { it.rect.y }.size)
        assertTrue(layout.hasMoreCandidates)
        assertNotNull(layout.expandButton)
        val q = layout.keys.first { it.key.id == "vk.letter.r1.q" }
        assertEquals("q", q.key.text)
        val qHit = layout.hit(q.rect.centerX, q.rect.centerY)
        assertTrue(qHit is VirtualKeyboardHit.Key)
        assertEquals("vk.letter.r1.q", qHit.key.id)
        assertEquals(6, layout.collapsedCandidates.size)
        val candidateHit = layout.hit(
            layout.collapsedCandidates[2].rect.centerX,
            layout.collapsedCandidates[2].rect.centerY,
        )
        assertEquals(VirtualKeyboardHit.Candidate(2), candidateHit)
        val expand = assertNotNull(layout.expandButton)
        assertEquals(
            VirtualKeyboardHit.Control(KeyboardControl.EXPAND_CANDIDATES),
            layout.hit(expand.centerX, expand.centerY),
        )
        assertEquals(
            VirtualKeyboardHit.Control(KeyboardControl.TOGGLE_LAYOUT),
            layout.hit(layout.layoutButton.centerX, layout.layoutButton.centerY),
        )
        assertEquals(
            VirtualKeyboardHit.Control(KeyboardControl.HIDE_KEYBOARD),
            layout.hit(layout.hideButton.centerX, layout.hideButton.centerY),
        )
        assertNull(layout.hit(4f, 4f))
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.BACKSPACE })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.ENTER })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SHIFT })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_INPUT_METHOD })

        // Shift 切换只改变字母输出，不改变键位 id
        val shifted = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(shifted = true), candidates)
        val upperQ = shifted.keys.first { it.key.id == "vk.letter.r1.q" }
        assertEquals("Q", upperQ.key.text)
        // 符号页提供数字与返回字母入口
        val symbols = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(page = moe.lolosia.keelxr.ui.ime.VirtualKeyboardPage.SYMBOLS), candidates)
        assertTrue(symbols.keys.any { it.key.text == "1" })
        assertTrue(symbols.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_PAGE && it.key.label == "ABC" })
    }

    @Test
    fun textMetricsProviderOverridesHeuristicForWideGlyphs() {
        val previous = UiTextMetrics.widthProvider
        try {
            UiTextMetrics.widthProvider = { text, _, _, _ -> text.length * 13.5f }
            assertEquals(40.5f, UiTextMetrics.lineWidth("mmm", 16f, 400))
        } finally {
            UiTextMetrics.widthProvider = previous
        }
        // 未安装平台回调时仍使用启发式宽度
        assertTrue(UiTextMetrics.lineWidth("mmm", 16f, 400) > 0f)
    }

    @Test
    fun modernMicrosoftLayoutsAndExtraKeys() {
        val state = VirtualKeyboardState(inputMethodLabel = "搜狗")
        val traditional = VirtualKeyboardGeometry.layout(1280f, 800f, state, emptyList())
        val tablet = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(variant = VirtualKeyboardVariant.TABLET), emptyList())

        // 传统：五排方形键，数字行高度约 0.70，且跨行基础键宽一致
        assertEquals(5, traditional.keys.groupBy { it.rect.y }.size)
        val q = traditional.keys.first { it.key.id == "vk.letter.r1.q" }
        val a = traditional.keys.first { it.key.id == "vk.letter.r2.a" }
        val one = traditional.keys.first { it.key.id == "vk.digit.1" }
        val tab = traditional.keys.first { it.key.id == "vk.tab" }
        assertTrue(kotlin.math.abs(q.rect.width - a.rect.width) < 0.5f)
        assertTrue(kotlin.math.abs(one.rect.height - q.rect.height * 0.70f) < 0.5f)
        assertTrue(tab.rect.width > q.rect.width * 1.4f)
        assertEquals("1", one.key.label)
        assertEquals("!", one.key.hint)
        assertFalse(one.key.hintCorner)

        // 平板：四排触屏键，键更宽更高，数字为字母角标
        assertEquals(4, tablet.keys.groupBy { it.rect.y }.size)
        val tabletQ = tablet.keys.first { it.key.id == "vk.letter.r1.q" }
        assertTrue(tabletQ.rect.width > q.rect.width * 1.2f)
        assertEquals("1", tabletQ.key.hint)
        assertTrue(tabletQ.key.hintCorner)
        assertTrue(tablet.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_PAGE && it.key.label == "&123" })

        // 三个新增语义按钮：语言、输入法、Shift（中/英模式提示）
        val language = tablet.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE }
        val inputMethod = tablet.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_INPUT_METHOD }
        val shift = tablet.keys.first { it.key.action == VirtualKeyboardAction.SHIFT }
        assertEquals("中/EN", language.key.label)
        assertEquals("搜狗", inputMethod.key.label)
        assertEquals("中/英", shift.key.hint)
        val english = VirtualKeyboardGeometry.layout(
            1280f,
            800f,
            state.copy(language = moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage.ENGLISH),
            emptyList(),
        )
        assertEquals("EN/中", english.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE }.key.label)

        // 合成器输出两套布局控件文案，并保持透明背景
        val list = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = state.copy(variant = VirtualKeyboardVariant.TABLET),
            candidates = emptyList(),
            focused = true,
        )
        assertEquals(0u, list.backgroundColor.argb)
        val texts = list.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.any { it == "平板布局" })
        assertTrue(texts.any { it == "中/EN" })
        assertTrue(texts.any { it == "搜狗" })
    }

    @Test
    fun expandedCandidatePanelGeometryAndComposition() {
        val candidates = (0 until 40).map { "词语$it" }
        val state = VirtualKeyboardState(candidateExpanded = true, candidatePage = 1, selectedIndex = 35)
        val layout = VirtualKeyboardGeometry.layout(1280f, 800f, state, candidates)
        val expanded = layout.expandedPanel
        assertNotNull(expanded)
        assertTrue(expanded.y < layout.panel.y)
        assertTrue(layout.expandedCandidates.isNotEmpty())
        assertEquals(32, layout.expandedCandidates.first().index)
        val first = layout.expandedCandidates.first()
        assertEquals(
            VirtualKeyboardHit.Candidate(32),
            layout.hit(first.rect.centerX, first.rect.centerY),
        )
        val pagerPrev = assertNotNull(layout.pagerPrev)
        assertNotNull(layout.pagerNext)
        assertEquals(
            VirtualKeyboardHit.Control(KeyboardControl.CANDIDATE_PREV),
            layout.hit(pagerPrev.centerX, pagerPrev.centerY),
        )
        val list = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = state,
            candidates = candidates,
            preedit = "ciyu",
            chineseMode = true,
            focused = true,
        )
        assertTrue(list.commands.isNotEmpty())
        assertEquals(0u, list.backgroundColor.argb)
        val texts = list.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.any { it == "词语32" })
        assertTrue(texts.any { it == "候选词" })
        // 收起/隐藏时不产生按键与候选面板指令
        val hidden = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = state,
            candidates = candidates,
            visible = false,
        )
        assertTrue(hidden.commands.isEmpty())
    }
}
