package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.ime.KeyboardControl
import moe.lolosia.keelxr.ui.ime.KeyboardInputTarget
import moe.lolosia.keelxr.ui.ime.SymbolCategory
import moe.lolosia.keelxr.ui.ime.XrKeyboardPopup
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardAction
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardCompositor
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardGeometry
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardHit
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardPage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardState
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant
import moe.lolosia.keelxr.ui.runtime.KeyboardType
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

class ImeDemoTest {

    private class RecordingKeyboardTarget : KeyboardInputTarget {
        val text = StringBuilder()
        override fun insertText(text: String): Boolean {
            this.text.append(text)
            return true
        }
        override fun onKeyBackspace(): Boolean = true
        override fun onKeyEnter(): Boolean = true
        override fun onKeyDelete(): Boolean = true
        override fun focusNextTextField(): Boolean = true
        override fun clearFocus(): Boolean = true
        override fun moveCaret(delta: Int): Boolean = true
    }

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

    private class AffinityScreen : UiScreen {
        override fun build(ui: UiScope, runtime: UiRuntime) {
            ui.column(modifier = Modifier().fillMaxWidth().padding(16f), spacing = 6f) {
                textField(
                    id = "text",
                    value = runtime.state.text("text"),
                    modifier = Modifier().fillMaxWidth(),
                    onChange = { runtime.state.setText("text", it); runtime.invalidate() },
                )
                textField(
                    id = "number",
                    value = runtime.state.text("number"),
                    modifier = Modifier().fillMaxWidth(),
                    keyboardType = KeyboardType.Numeric,
                    onChange = { runtime.state.setText("number", it); runtime.invalidate() },
                )
                textField(
                    id = "password",
                    value = runtime.state.text("password"),
                    modifier = Modifier().fillMaxWidth(),
                    password = true,
                    keyboardType = KeyboardType.Password,
                    onChange = { runtime.state.setText("password", it); runtime.invalidate() },
                )
                textField(
                    id = "email",
                    value = runtime.state.text("email"),
                    modifier = Modifier().fillMaxWidth(),
                    keyboardType = KeyboardType.Email,
                    onChange = { runtime.state.setText("email", it); runtime.invalidate() },
                )
            }
        }
    }

    @Test
    fun inputAffinityAndTabFocusNavigation() {
        val rt = UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), AffinityScreen())
        rt.resize(700f, 500f)
        val textField = rt.findInteractive("text")!!
        rt.onPointerDown(textField.x + 10f, textField.y + textField.height / 2f)
        rt.onPointerUp(textField.x + 10f, textField.y + textField.height / 2f)
        val textAffinity = assertNotNull(rt.currentInputAffinity())
        assertEquals("文本", textAffinity.displayName)
        assertTrue(textAffinity.acceptsChineseIme)
        assertFalse(textAffinity.isNumeric)

        assertTrue(rt.focusNextTextField())
        assertEquals("number", rt.focusedId)
        val numberAffinity = assertNotNull(rt.currentInputAffinity())
        assertEquals("数字", numberAffinity.displayName)
        assertTrue(numberAffinity.isNumeric)
        assertFalse(numberAffinity.acceptsChineseIme)
        assertTrue(rt.insertText("3.14"))
        assertEquals("3.14", rt.state.text("number"))
        assertFalse(rt.insertText("abc"))

        assertTrue(rt.focusNextTextField())
        assertEquals("password", rt.focusedId)
        val passwordAffinity = assertNotNull(rt.currentInputAffinity())
        assertEquals("密码", passwordAffinity.displayName)
        assertTrue(passwordAffinity.isPassword)
        assertFalse(passwordAffinity.acceptsChineseIme)
        assertTrue(rt.insertText("Ab1"))
        assertEquals("Ab1", rt.state.text("password"))
        val masked = rt.displayList().commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(masked.any { it == "•••" })

        assertTrue(rt.focusNextTextField())
        assertEquals("email", rt.focusedId)
        val emailAffinity = assertNotNull(rt.currentInputAffinity())
        assertEquals("邮箱", emailAffinity.displayName)
        assertTrue(emailAffinity.isEmail)
        assertFalse(emailAffinity.acceptsChineseIme)

        assertTrue(rt.focusNextTextField())
        assertEquals("text", rt.focusedId)
        assertTrue(rt.focusNextTextField(reverse = true))
        assertEquals("email", rt.focusedId)
    }

    @Test
    fun numericInputValidatesDraftBeforeInsertWithoutReformatting() {
        val rt = UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), AffinityScreen())
        rt.resize(700f, 500f)
        val numberField = rt.findInteractive("number")!!
        rt.onPointerDown(numberField.x + 10f, numberField.y + numberField.height / 2f)
        rt.onPointerUp(numberField.x + 10f, numberField.y + numberField.height / 2f)
        assertEquals("number", rt.focusedId)

        // 正常负数小数草稿逐字符通过
        assertTrue(rt.insertText("-"))
        assertTrue(rt.insertText("1"))
        assertTrue(rt.insertText("."))
        assertTrue(rt.insertText("2"))
        assertEquals("-1.2", rt.state.text("number"))

        // 第二个小数点、非开头负号在插入前就被拒绝，且不会重格式化已有内容
        assertFalse(rt.insertText("."))
        assertFalse(rt.insertText("-"))
        assertEquals("-1.2", rt.state.text("number"))
        assertEquals(4, rt.caretIndex)

        // 在已有负号前再插负号被拒绝；在负号后插入数字合法
        assertTrue(rt.moveCaretTo(0))
        assertFalse(rt.insertText("-"))
        assertEquals("-1.2", rt.state.text("number"))
        assertTrue(rt.moveCaretTo(1))
        assertTrue(rt.insertText("3"))
        assertEquals("-31.2", rt.state.text("number"))

        // 多字符非法粘贴同样整体拒绝；已有小数时再插入小数点也被拒绝
        assertFalse(rt.insertText("1.2.3"))
        assertFalse(rt.insertText("4-5"))
        assertEquals("-31.2", rt.state.text("number"))
        // 当前 caret 位于负号后、"1"之前，插入小数点会得到 "-3.1.2"（两个点），必须在插入前拒绝
        assertFalse(rt.insertText("."))
        assertEquals("-31.2", rt.state.text("number"))

        // 在无小数点草稿中间插入唯一小数点合法
        val second = UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), AffinityScreen())
        second.resize(700f, 500f)
        val secondField = second.findInteractive("number")!!
        second.onPointerDown(secondField.x + 10f, secondField.y + secondField.height / 2f)
        second.onPointerUp(secondField.x + 10f, secondField.y + secondField.height / 2f)
        assertTrue(second.insertText("12"))
        assertTrue(second.moveCaretTo(1))
        assertTrue(second.insertText("."))
        assertEquals("1.2", second.state.text("number"))
        assertFalse(second.insertText("."))
        assertEquals("1.2", second.state.text("number"))
    }

    @Test
    fun virtualKeyboardGeometryAndHitTesting() {
        val candidates = (0 until 20).map { "候选$it" }
        val state = VirtualKeyboardState(inputMethodLabel = "搜狗")
        val layout = VirtualKeyboardGeometry.layout(1280f, 800f, state, candidates)
        assertEquals(5, layout.keys.groupBy { it.rect.y }.size)
        assertTrue(layout.hasMoreCandidates)
        val q = layout.keys.first { it.key.id == "vk.letter.r1.q" }
        assertEquals("q", q.key.text)
        val qHit = layout.hit(q.rect.centerX, q.rect.centerY)
        assertTrue(qHit is VirtualKeyboardHit.Key)
        assertEquals("vk.letter.r1.q", qHit.key.id)
        // 折叠候选条按候选词宽度动态装入，不再固定数量上限
        assertTrue(layout.collapsedCandidates.size > 6)
        assertTrue(layout.collapsedCandidates.last().rect.right <= layout.topButton.x)
        val candidateHit = layout.hit(
            layout.collapsedCandidates[2].rect.centerX,
            layout.collapsedCandidates[2].rect.centerY,
        )
        assertEquals(VirtualKeyboardHit.Candidate(2), candidateHit)
        // 右上角只保留一个按钮：有文字时可展开，无文字时为收起键盘
        assertEquals(
            VirtualKeyboardHit.Control(KeyboardControl.TOP_BUTTON),
            layout.hit(layout.topButton.centerX, layout.topButton.centerY),
        )
        assertNull(layout.hit(4f, 4f))
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.BACKSPACE })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.ENTER })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SHIFT })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE })
        assertTrue(layout.keys.any { it.key.action == VirtualKeyboardAction.SWITCH_INPUT_METHOD })

        // 左下角固定为符号键；锁定/解锁只在符号页出现，且与符号键交换顺序（符号在左、锁定在右）
        val symbolsKey = layout.keys.first { it.key.id == "vk.symbols" }
        assertEquals(VirtualKeyboardAction.SYMBOLS, symbolsKey.key.action)
        assertEquals("符号", symbolsKey.key.label)
        assertTrue(layout.keys.none { it.key.id == "vk.symbol_lock" })
        val bottomKeys = layout.keys.filter { it.rect.y == symbolsKey.rect.y }.sortedBy { it.rect.x }
        assertEquals("vk.symbols", bottomKeys.first().key.id)
        // 移除语音键；输入法键插在左 Alt 右侧、语言键之前；最右下角为窗口控件切换键
        assertTrue(layout.keys.none { it.key.action == VirtualKeyboardAction.VOICE })
        val keyById = bottomKeys.associateBy { it.key.id }
        assertTrue(keyById.getValue("vk.alt.left").rect.x < keyById.getValue("vk.input_method").rect.x)
        assertTrue(keyById.getValue("vk.input_method").rect.x < keyById.getValue("vk.language").rect.x)
        assertTrue(keyById.getValue("vk.language").rect.x < keyById.getValue("vk.space").rect.x)
        assertTrue(keyById.getValue("vk.arrow.right").rect.x < keyById.getValue("vk.window_chrome").rect.x)
        assertEquals("vk.window_chrome", bottomKeys.last().key.id)

        // Shift 与 CapsLock 都只改变字母输出，不改变键位 id
        val shifted = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(shifted = true), candidates)
        val upperQ = shifted.keys.first { it.key.id == "vk.letter.r1.q" }
        assertEquals("Q", upperQ.key.text)
        val caps = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(capsLocked = true), candidates)
        assertEquals("Q", caps.keys.first { it.key.id == "vk.letter.r1.q" }.key.text)
        assertEquals("1", caps.keys.first { it.key.id == "vk.digit.1" }.key.label)

        // 符号页：候选条变为 Unicode 分类标签，键区为符号网格，符号左、锁定右，底部符号键显示返回提示
        val symbols = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(page = VirtualKeyboardPage.SYMBOLS), candidates)
        assertEquals(SymbolCategory.entries.size, symbols.categoryTabs.size)
        assertTrue(symbols.collapsedCandidates.isEmpty())
        val firstTab = symbols.categoryTabs.first()
        assertEquals(VirtualKeyboardHit.Category(0), symbols.hit(firstTab.rect.centerX, firstTab.rect.centerY))
        assertTrue(symbols.keys.any { it.key.action == VirtualKeyboardAction.CHARACTER && it.key.text == "，" })
        val symbolBottom = symbols.keys.filter { it.rect.y == symbols.keys.first { k -> k.key.id == "vk.symbols" }.rect.y }
            .sortedBy { it.rect.x }
        assertEquals("vk.symbols", symbolBottom[0].key.id)
        assertEquals("vk.symbol_lock", symbolBottom[1].key.id)
        assertEquals(VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK, symbolBottom[1].key.action)
        assertEquals("锁定", symbolBottom[1].key.label)
        assertEquals("返回", symbols.keys.first { it.key.id == "vk.symbols" }.key.hint)
        val lockedLayout = VirtualKeyboardGeometry.layout(
            1280f,
            800f,
            state.copy(page = VirtualKeyboardPage.SYMBOLS, symbolLocked = true),
            candidates,
        )
        assertEquals("解锁", lockedLayout.keys.first { it.key.id == "vk.symbol_lock" }.key.label)
        assertEquals("常用", SymbolCategory.entries.first().title)
        assertTrue(SymbolCategory.entries.all { it.symbols.isNotEmpty() })
    }

    @Test
    fun collapsedCandidatesPackDynamicallyByTextWidth() {
        val state = VirtualKeyboardState(inputMethodLabel = "搜狗")
        val shortCandidates = (0 until 20).map { "好" }
        val longCandidates = (0 until 20).map { "这是一个非常非常长的候选词语" }
        val shortLayout = VirtualKeyboardGeometry.layout(1280f, 800f, state, shortCandidates)
        val longLayout = VirtualKeyboardGeometry.layout(1280f, 800f, state, longCandidates)

        // 第一页 9 个短候选全部显示后仍有空位，几何层应提示可以自动预取下一页
        val firstPageLayout = VirtualKeyboardGeometry.layout(1280f, 800f, state, (0 until 9).map { "好" })
        assertEquals(9, firstPageLayout.collapsedCandidates.size)
        assertTrue(firstPageLayout.collapsedHasRoom)
        // 短候选：数量不设固定上限，按可用宽度尽量装入（会超过旧的 9 个上限）
        assertTrue(shortLayout.collapsedCandidates.size > 9)
        assertTrue(shortLayout.collapsedCandidates.size < shortCandidates.size)
        assertFalse(shortLayout.collapsedHasRoom)
        // 长候选：同样宽度内只能装入更少候选，且槽位更宽、右边界不超出候选条
        assertTrue(longLayout.collapsedCandidates.size in 2..5)
        assertTrue(longLayout.collapsedCandidates.size < shortLayout.collapsedCandidates.size)
        assertTrue(longLayout.collapsedCandidates.first().rect.width > shortLayout.collapsedCandidates.first().rect.width * 2f)
        assertTrue(longLayout.collapsedCandidates.last().rect.right <= longLayout.topButton.x)
        assertTrue(longLayout.hasMoreCandidates)
        // 槽位序号始终从 0 连续，点击与数字键选词索引保持一致
        assertEquals((0 until longLayout.collapsedCandidates.size).toList(), longLayout.collapsedCandidates.map { it.index })
    }

    @Test
    fun xrKeyboardPopupUsesTraditionalLayoutAndPointerInput() {
        val popup = moe.lolosia.keelxr.ui.ime.XrKeyboardPopup(VrcTheme(VrcColorSchemePresets.BlueWhite))
        fun clickKey(id: String) {
            val layout = VirtualKeyboardGeometry.layout(
                popup.surfaceWidthDp,
                popup.surfaceHeightDp,
                popup.state,
                emptyList(),
            )
            val key = layout.keys.first { it.key.id == id }
            val nx = key.rect.centerX / popup.surfaceWidthDp
            val ny = key.rect.centerY / popup.surfaceHeightDp
            popup.onPointerMove(nx, ny)
            assertTrue(popup.onPointerDown(nx, ny))
            assertTrue(popup.onPointerUp(nx, ny, null))
        }
        val initial = VirtualKeyboardGeometry.layout(
            popup.surfaceWidthDp,
            popup.surfaceHeightDp,
            popup.state,
            emptyList(),
        )
        // 复用传统五排布局：存在数字行、QWERTY 与底部功能排
        assertTrue(initial.keys.any { it.key.id == "vk.digit.1" })
        assertTrue(initial.keys.any { it.key.id == "vk.letter.r1.q" })

        // 语言键切到 English
        clickKey("vk.language")
        assertEquals(VirtualKeyboardLanguage.ENGLISH, popup.state.language)

        // 符号页：切到符号页并可用符号键返回
        clickKey("vk.symbols")
        assertEquals(VirtualKeyboardPage.SYMBOLS, popup.state.page)
        clickKey("vk.symbols")
        assertEquals(VirtualKeyboardPage.LETTERS, popup.state.page)

        // Shift 点击：English 布局先切回中文，中文布局再切换上档；渲染输出非空 DisplayList
        clickKey("vk.shift.left")
        assertEquals(VirtualKeyboardLanguage.CHINESE, popup.state.language)
        clickKey("vk.shift.left")
        assertTrue(popup.state.shifted)
        assertTrue(popup.render().commands.isNotEmpty())
        assertTrue(popup.version > 0)
    }

    @Test
    fun xrKeyboardMultiPointerHoldShiftTypesUppercase() {
        val popup = XrKeyboardPopup(VrcTheme(VrcColorSchemePresets.BlueWhite))
        val target = RecordingKeyboardTarget()
        fun keyCenter(id: String): Pair<Float, Float> {
            val layout = VirtualKeyboardGeometry.layout(
                popup.surfaceWidthDp,
                popup.surfaceHeightDp,
                popup.state,
                emptyList(),
            )
            val key = layout.keys.first { it.key.id == id }
            return key.rect.centerX / popup.surfaceWidthDp to key.rect.centerY / popup.surfaceHeightDp
        }
        fun click(id: String, pointer: Int) {
            val (x, y) = keyCenter(id)
            assertTrue(popup.onPointerDown(x, y, pointer))
            assertTrue(popup.onPointerUp(x, y, target, pointer))
        }
        // 先切到英文布局，避免 Shift 轻点切换语言干扰握持上档断言
        click("vk.language", pointer = 0)
        assertEquals(VirtualKeyboardLanguage.ENGLISH, popup.state.language)

        // 指针 1 按住 Shift：立即临时上档
        val (sx, sy) = keyCenter("vk.shift.left")
        assertTrue(popup.onPointerDown(sx, sy, pointer = 1))
        assertTrue(popup.state.shifted)

        // 指针 2 同时按 A：应输出大写 A，且仍保持 Shift 握持状态
        click("vk.letter.r2.a", pointer = 2)
        assertEquals("A", target.text.toString())
        assertTrue(popup.state.shifted)

        // 指针 1 松开 Shift：清理上档，不触发轻点切换语言
        assertTrue(popup.onPointerUp(sx, sy, target, pointer = 1))
        assertFalse(popup.state.shifted)
        assertEquals(VirtualKeyboardLanguage.ENGLISH, popup.state.language)

        // 松开 Shift 后再按 B 恢复小写
        click("vk.letter.r3.b", pointer = 0)
        assertEquals("Ab", target.text.toString())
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

        // 当前以传统五排布局为准：数字行 0.70 高度，跨行基础键宽一致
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

        // 语义按钮：普通页左下只有符号键，锁定/解锁仅在符号页出现；语音键已移除
        val symbolsKey = traditional.keys.first { it.key.action == VirtualKeyboardAction.SYMBOLS }
        val language = traditional.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE }
        val inputMethod = traditional.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_INPUT_METHOD }
        val shift = traditional.keys.first { it.key.action == VirtualKeyboardAction.SHIFT }
        assertTrue(traditional.keys.none { it.key.action == VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK })
        assertTrue(traditional.keys.none { it.key.action == VirtualKeyboardAction.VOICE })
        assertEquals("符号", symbolsKey.key.label)
        assertEquals("中/EN", language.key.label)
        assertEquals("搜狗", inputMethod.key.label)
        assertEquals("中/英", shift.key.hint)
        val arrowRight = traditional.keys.first { it.key.action == VirtualKeyboardAction.MOVE_RIGHT }
        val altLeft = traditional.keys.first { it.key.id == "vk.alt.left" }
        val windowChrome = traditional.keys.first { it.key.action == VirtualKeyboardAction.TOGGLE_WINDOW_CHROME }
        assertTrue(inputMethod.rect.x > altLeft.rect.x)
        assertTrue(inputMethod.rect.x < language.rect.x)
        assertTrue(windowChrome.rect.x > arrowRight.rect.x)
        assertTrue(language.rect.x < traditional.keys.first { it.key.id == "vk.space" }.rect.x)
        val english = VirtualKeyboardGeometry.layout(
            1280f,
            800f,
            state.copy(language = VirtualKeyboardLanguage.ENGLISH),
            emptyList(),
        )
        assertEquals("EN/中", english.keys.first { it.key.action == VirtualKeyboardAction.SWITCH_LANGUAGE }.key.label)

        // 数字亲和页：4×4 大键数字键盘，带 Tab/退格/回车/小数/负号
        val number = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(page = VirtualKeyboardPage.NUMBER), emptyList())
        assertEquals(4, number.keys.groupBy { it.rect.y }.size)
        assertTrue(number.keys.any { it.key.text == "7" })
        assertTrue(number.keys.any { it.key.text == "." })
        assertTrue(number.keys.any { it.key.text == "-" })
        assertTrue(number.keys.any { it.key.action == VirtualKeyboardAction.TAB })
        assertTrue(number.keys.any { it.key.action == VirtualKeyboardAction.BACKSPACE })
        assertTrue(number.keys.any { it.key.action == VirtualKeyboardAction.ENTER })

        // 合成器：不再出现布局切换/收起键盘按钮，保留右上角单按钮箭头；透明背景
        val list = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = state,
            candidates = emptyList(),
            preedit = "la",
            focused = true,
            hasText = true,
        )
        assertEquals(0u, list.backgroundColor.argb)
        val texts = list.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.any { it == "la" }, "键盘左上角气泡应绘制当前预编辑串")
        assertFalse(texts.any { it == "锁定" }, "普通输入页不显示符号页锁定键")
        assertTrue(texts.any { it == "符号" })
        assertTrue(texts.any { it == "中/EN" })
        assertTrue(texts.any { it == "搜狗" })
        assertFalse(texts.any { it.contains("布局") })
        assertFalse(texts.any { it.contains("收起键盘") })
        assertFalse(texts.any { it.contains("更多") })

        // 符号页：顶部分类标签取代候选条，包含“常用”在内的多个分类
        val symbolState = VirtualKeyboardState(page = VirtualKeyboardPage.SYMBOLS, symbolCategory = 0)
        val symbolList = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = symbolState,
            candidates = emptyList(),
            focused = true,
            hasText = true,
        )
        val symbolTexts = symbolList.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(symbolTexts.any { it == "常用" })
        assertTrue(symbolTexts.any { it == "箭头" })
        assertTrue(symbolTexts.any { it == "符号" })
        assertTrue(symbolTexts.any { it == "锁定" })
        assertTrue(symbolTexts.any { it == "返回" })
        assertTrue(symbolList.commands.any { it is DrawCommand.RoundRect })
        // 平板常量仍保留在模型中，但当前 UI 不再暴露切换按钮
        assertNotNull(VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(variant = VirtualKeyboardVariant.TABLET), emptyList()))
    }

    @Test
    fun androidFlatKeyboardLayoutAndControls() {
        val state = VirtualKeyboardState(variant = VirtualKeyboardVariant.ANDROID, inputMethodLabel = "搜狗")
        val layout = VirtualKeyboardGeometry.layout(1280f, 800f, state, emptyList())
        // 10 列 QWERTY，四排：两排字母、一排 Shift/字母/退格、一排手机功能键
        assertEquals(4, layout.keys.groupBy { it.rect.y }.size)
        val row1 = layout.keys.filter { it.key.id.startsWith("vk.letter.r1.") }
        assertEquals(10, row1.size)
        assertTrue(layout.keys.none { it.key.id == "vk.digit.1" })
        val shift = layout.keys.first { it.key.id == "vk.shift.left" }
        assertEquals(VirtualKeyboardAction.SHIFT, shift.key.action)
        val symbol = layout.keys.first { it.key.id == "vk.symbols" }
        assertEquals("符", symbol.key.label)
        val numberPage = layout.keys.first { it.key.id == "vk.android.123" }
        assertEquals(VirtualKeyboardAction.NUMBER_PAGE, numberPage.key.action)
        assertEquals("123", numberPage.key.label)
        val language = layout.keys.first { it.key.id == "vk.language" }
        assertEquals("中/EN", language.key.label)
        val comma = layout.keys.first { it.key.id == "vk.android.comma" }
        assertEquals("，", comma.key.text)
        // 数字页可通过 ABC 返回字母页
        val number = VirtualKeyboardGeometry.layout(
            1280f,
            800f,
            state.copy(page = VirtualKeyboardPage.NUMBER),
            emptyList(),
        )
        assertTrue(number.keys.any { it.key.action == VirtualKeyboardAction.NUMBER_PAGE && it.key.label == "ABC" })
        // 符号页仍复用分类与锁定语义
        val symbols = VirtualKeyboardGeometry.layout(1280f, 800f, state.copy(page = VirtualKeyboardPage.SYMBOLS), emptyList())
        assertEquals(SymbolCategory.entries.size, symbols.categoryTabs.size)
        assertTrue(symbols.keys.any { it.key.id == "vk.symbol_lock" })
        val list = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = VrcTheme(VrcColorSchemePresets.BlueWhite),
            state = state,
            candidates = listOf("你好", "拟好"),
            preedit = "ni",
            focused = true,
        )
        assertEquals(0u, list.backgroundColor.argb)
        assertTrue(list.commands.isNotEmpty())
    }

    @Test
    fun expandedCandidatePanelGeometryAndComposition() {
        val candidates = (0 until 70).map { "词语$it" }
        val state = VirtualKeyboardState(candidateExpanded = true, candidatePage = 1, selectedIndex = 50)
        val layout = VirtualKeyboardGeometry.layout(1280f, 800f, state, candidates)
        val expanded = layout.expandedPanel
        assertNotNull(expanded)
        // 向下展开并铺满候选条以下键盘区域，不再悬浮到键盘上方
        assertTrue(expanded.y >= layout.strip.bottom)
        assertTrue(expanded.y > layout.panel.y)
        assertTrue(expanded.bottom > layout.panel.bottom - 1f)
        assertTrue(expanded.height > 250f)
        assertTrue(layout.expandedCandidates.isNotEmpty())
        assertEquals(moe.lolosia.keelxr.ui.ime.VirtualKeyboardMetrics.EXPANDED_PAGE_SIZE, layout.expandedCandidates.first().index)
        val first = layout.expandedCandidates.first()
        assertEquals(
            VirtualKeyboardHit.Candidate(layout.expandedCandidates.first().index),
            layout.hit(first.rect.centerX, first.rect.centerY),
        )
        // 展开面板覆盖区域内的空白处不穿透命中下方按键
        val keyUnder = layout.keys.first()
        assertTrue(layout.hit(keyUnder.rect.centerX, keyUnder.rect.centerY) == null || keyUnder.rect.y > expanded.bottom)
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
            hasText = true,
        )
        assertTrue(list.commands.isNotEmpty())
        assertEquals(0u, list.backgroundColor.argb)
        val texts = list.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.any { it.startsWith("词语") })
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
