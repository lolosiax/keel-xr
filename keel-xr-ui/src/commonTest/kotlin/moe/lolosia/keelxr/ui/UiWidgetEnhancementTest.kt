package moe.lolosia.keelxr.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.ContentAlignment
import moe.lolosia.keelxr.ui.runtime.HorizontalAlignment
import moe.lolosia.keelxr.ui.runtime.HorizontalArrangement
import moe.lolosia.keelxr.ui.runtime.KeyboardType
import moe.lolosia.keelxr.ui.runtime.LayoutBox
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.TextAlign
import moe.lolosia.keelxr.ui.runtime.TextOverflow
import moe.lolosia.keelxr.ui.runtime.UiInteraction
import moe.lolosia.keelxr.ui.runtime.UiNavigator
import moe.lolosia.keelxr.ui.runtime.UiNode
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiStateHolder
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

class UiWidgetEnhancementTest {

    private class LambdaScreen(private val content: (UiScope, UiRuntime) -> Unit) : UiScreen {
        override fun build(ui: UiScope, runtime: UiRuntime) = content(ui, runtime)
    }

    private fun runtime(width: Float, height: Float, content: (UiScope, UiRuntime) -> Unit): UiRuntime =
        UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), LambdaScreen(content)).apply {
            resize(width, height)
        }

    private fun findBox(root: LayoutBox, key: String): LayoutBox? {
        if (root.node.key == key) return root
        for (child in root.children) {
            findBox(child, key)?.let { return it }
        }
        return null
    }

    private fun UiRuntime.clickId(id: String) {
        val target = findInteractive(id) ?: error("未找到交互目标：$id")
        val cx = target.x + target.width / 2f
        val cy = target.y + target.height / 2f
        onPointerMove(cx, cy)
        onPointerDown(cx, cy)
        onPointerUp(cx, cy)
    }

    @Test
    fun textFieldPasswordMaxLengthNumericMultilineAndDisabled() {
        val rt = runtime(480f, 720f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "fields") {
                textField(
                    id = "pw",
                    value = rt.state.text("pw", "secret"),
                    label = "密码",
                    password = true,
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        rt.state.setText("pw", it)
                        rt.invalidate()
                    },
                )
                textField(
                    id = "num",
                    value = rt.state.text("num"),
                    maxLength = 3,
                    numericOnly = true,
                    keyboardType = KeyboardType.Numeric,
                    onChange = {
                        rt.state.setText("num", it)
                        rt.invalidate()
                    },
                )
                textField(
                    id = "multi",
                    value = rt.state.text("multi"),
                    multiline = true,
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        rt.state.setText("multi", it)
                        rt.invalidate()
                    },
                    onSubmit = { rt.state.setFlag("multi.submitted", true) },
                )
                textField(
                    id = "disabled",
                    value = "readonly",
                    enabled = false,
                    onChange = { rt.state.setText("disabled", it) },
                )
            }
        }

        // 密码遮罩：DisplayList 不出现明文
        rt.clickId("pw")
        assertTrue(rt.isTextInputFocused())
        val maskedTexts = rt.displayList().commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(maskedTexts.none { it.contains("secret") }, "密码明文不应进入绘制指令")
        assertTrue(maskedTexts.any { it.contains("••") })
        assertTrue(rt.onKeyChar('x'.code))
        assertEquals("secretx", rt.state.text("pw"))
        val pwNode = rt.findInteractive("pw")!!.node as UiNode.TextField
        rt.clickId(UiInteraction.revealSlotId(pwNode))
        assertTrue(rt.isPasswordRevealed("pw"))
        assertTrue(rt.displayList().commands.filterIsInstance<DrawCommand.Text>().any { it.text == "secretx" })
        val pwNodeAgain = rt.findInteractive("pw")!!.node as UiNode.TextField
        rt.clickId(UiInteraction.revealSlotId(pwNodeAgain))
        assertFalse(rt.isPasswordRevealed("pw"))

        // 数字 + maxLength
        rt.clickId("num")
        assertTrue(rt.onKeyChar('5'.code))
        assertFalse(rt.onKeyChar('a'.code))
        assertTrue(rt.onKeyChar('6'.code))
        assertTrue(rt.onKeyChar('7'.code))
        assertFalse(rt.onKeyChar('8'.code))
        assertEquals("567", rt.state.text("num"))
        assertTrue(rt.onKeyBackspace())
        assertEquals("56", rt.state.text("num"))

        // 多行：Enter 插入换行且保持焦点，不触发 onSubmit
        rt.clickId("multi")
        assertTrue(rt.onKeyChar('a'.code))
        assertTrue(rt.onKeyEnter())
        assertTrue(rt.isTextInputFocused())
        assertTrue(rt.onKeyChar('b'.code))
        assertEquals("a\nb", rt.state.text("multi"))
        assertFalse(rt.state.flag("multi.submitted"))
        assertTrue(rt.onKeyClose())
        assertFalse(rt.isTextInputFocused())

        // 禁用输入框不可交互
        assertNull(rt.findInteractive("disabled"))
    }

    @Test
    fun textTruncationAlignmentLineHeightAndMonospaceRoundTrip() {
        val rt = runtime(400f, 640f) { ui, _ ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 0f, key = "texts") {
                text(
                    text = "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
                    key = "t.single",
                    modifier = Modifier().width(80f),
                    singleLine = true,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                text(
                    text = "hello world hello world hello",
                    key = "t.multi",
                    modifier = Modifier().width(80f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                text(
                    text = "CENTER",
                    key = "t.center",
                    modifier = Modifier().width(200f),
                    textAlign = TextAlign.Center,
                )
                text(
                    text = "RIGHT",
                    key = "t.right",
                    modifier = Modifier().width(200f),
                    textAlign = TextAlign.Right,
                )
                text(
                    text = "line1\nline2",
                    key = "t.line",
                    lineHeight = 20f,
                    monospace = true,
                )
            }
        }
        val root = rt.layoutRoot()
        val single = findBox(root, "t.single")!!
        assertTrue(single.width <= 80.1f)
        assertEquals(1, single.textLines.size)
        assertTrue(single.textLines[0].endsWith("…"))

        val multi = findBox(root, "t.multi")!!
        assertTrue(multi.textLines.size <= 2)
        assertTrue(multi.textLines.last().endsWith("…"))

        val line = findBox(root, "t.line")!!
        assertEquals(2, line.textLines.size)
        assertEquals(40f, line.height, 0.1f)
        assertEquals(20f, line.lineHeight, 0.1f)

        val list = rt.displayList()
        val texts = list.commands.filterIsInstance<DrawCommand.Text>()
        assertTrue(texts.any { it.monospace && it.text == "line1" })
        val fontSize = rt.theme.style.fontSizeBody
        val centerBox = findBox(root, "t.center")!!
        val centerText = texts.first { it.text == "CENTER" }
        val centerW = UiTextMetrics.lineWidth("CENTER", fontSize, 400)
        assertEquals(centerBox.x + (centerBox.width - centerW) / 2f, centerText.x, 0.6f)
        val rightBox = findBox(root, "t.right")!!
        val rightText = texts.first { it.text == "RIGHT" }
        val rightW = UiTextMetrics.lineWidth("RIGHT", fontSize, 400)
        assertEquals(rightBox.x + rightBox.width - rightW, rightText.x, 0.6f)

        // KXDL 往返保留扩展文本（monospace）；当前写出 v2 编码（含图片资源表）
        val encoded = DisplayListCodec.encode(list)
        assertEquals(2, encoded[4].toInt() and 0xFF)
        assertEquals(list, DisplayListCodec.decode(encoded))
    }

    @Test
    fun layoutAlignmentArrangementAndFixedPlusWeight() {
        val rt = runtime(400f, 800f) { ui, _ ->
            ui.column(modifier = Modifier().fillMaxWidth(), key = "layout.root") {
                column(
                    modifier = Modifier().fillMaxWidth(),
                    horizontalAlignment = HorizontalAlignment.Center,
                    key = "col.center",
                ) {
                    box(modifier = Modifier().width(100f).height(20f), key = "col.center.child") {}
                }
                row(
                    modifier = Modifier().fillMaxWidth(),
                    horizontalArrangement = HorizontalArrangement.SpaceBetween,
                    key = "row.between",
                ) {
                    box(modifier = Modifier().width(50f).height(20f), key = "between.a") {}
                    box(modifier = Modifier().width(50f).height(20f), key = "between.b") {}
                }
                row(
                    modifier = Modifier().fillMaxWidth(),
                    horizontalArrangement = HorizontalArrangement.Center,
                    key = "row.center",
                ) {
                    box(modifier = Modifier().width(50f).height(20f), key = "center.a") {}
                }
                row(
                    modifier = Modifier().fillMaxWidth(),
                    horizontalArrangement = HorizontalArrangement.End,
                    key = "row.end",
                ) {
                    box(modifier = Modifier().width(50f).height(20f), key = "end.a") {}
                }
                row(modifier = Modifier().fillMaxWidth(), key = "row.split") {
                    box(modifier = Modifier().width(300f).height(20f), key = "split.left") {}
                    box(modifier = Modifier().weight(1f).height(20f), key = "split.right") {}
                }
                box(
                    modifier = Modifier().width(200f).height(100f),
                    contentAlignment = ContentAlignment.Center,
                    key = "box.center",
                ) {
                    box(modifier = Modifier().width(40f).height(20f), key = "box.center.child") {}
                }
                box(modifier = Modifier().width(200f).height(100f), key = "box.align") {
                    box(
                        modifier = Modifier().width(40f).height(20f).align(ContentAlignment.BottomEnd),
                        key = "box.aligned.child",
                    ) {}
                }
                row(modifier = Modifier().fillMaxWidth().height(200f), key = "row.fillh") {
                    box(modifier = Modifier().width(40f).fillMaxHeight(), key = "fillh.child") {}
                }
            }
        }
        val root = rt.layoutRoot()
        val colCenter = findBox(root, "col.center")!!
        val colChild = findBox(root, "col.center.child")!!
        assertEquals(150f, colChild.x - colCenter.x, 0.6f)

        val between = findBox(root, "row.between")!!
        val ba = findBox(root, "between.a")!!
        val bb = findBox(root, "between.b")!!
        assertEquals(0f, ba.x - between.x, 0.6f)
        assertEquals(350f, bb.x - between.x, 0.6f)

        val centerRow = findBox(root, "row.center")!!
        assertEquals(175f, findBox(root, "center.a")!!.x - centerRow.x, 0.6f)
        val endRow = findBox(root, "row.end")!!
        assertEquals(350f, findBox(root, "end.a")!!.x - endRow.x, 0.6f)

        val left = findBox(root, "split.left")!!
        val right = findBox(root, "split.right")!!
        assertEquals(300f, left.width, 0.6f)
        assertEquals(100f, right.width, 0.6f)
        assertEquals(left.x + left.width, right.x, 0.6f)

        val boxCenter = findBox(root, "box.center")!!
        val boxChild = findBox(root, "box.center.child")!!
        assertEquals(80f, boxChild.x - boxCenter.x, 0.6f)
        assertEquals(40f, boxChild.y - boxCenter.y, 0.6f)

        val boxAlign = findBox(root, "box.align")!!
        val aligned = findBox(root, "box.aligned.child")!!
        assertEquals(160f, aligned.x - boxAlign.x, 0.6f)
        assertEquals(80f, aligned.y - boxAlign.y, 0.6f)

        val fillH = findBox(root, "fillh.child")!!
        assertEquals(200f, fillH.height, 0.6f)
    }

    @Test
    fun weightWorksInNestedCardRowColumnAndIsIgnoredInsideScroll() {
        val rt = runtime(400f, 900f) { ui, _ ->
            ui.column(modifier = Modifier().fillMaxWidth(), key = "weights.root") {
                row(modifier = Modifier().fillMaxWidth(), key = "cards.row") {
                    card(modifier = Modifier().weight(1f), key = "card.a") { text("A") }
                    card(modifier = Modifier().weight(1f), key = "card.b") { text("B") }
                }
                scroll(
                    modifier = Modifier().fillMaxWidth().height(120f),
                    key = "scroll.weight",
                ) {
                    column(modifier = Modifier().fillMaxWidth(), key = "scroll.col") {
                        box(modifier = Modifier().weight(1f).height(30f), key = "scroll.weighted") {}
                        box(modifier = Modifier().height(20f), key = "scroll.footer") {}
                    }
                }
                column(modifier = Modifier().width(400f).height(300f), key = "col.weight.root") {
                    box(modifier = Modifier().weight(1f).width(50f), key = "col.weighted") {}
                    box(modifier = Modifier().width(50f).height(50f), key = "col.fixed") {}
                }
            }
        }
        val root = rt.layoutRoot()
        val cardA = findBox(root, "card.a")!!
        val cardB = findBox(root, "card.b")!!
        assertEquals(200f, cardA.width, 0.6f)
        assertEquals(200f, cardB.width, 0.6f)
        assertEquals(cardA.x + cardA.width, cardB.x, 0.6f)

        // Scroll 内高度无界：weight 不拉伸，内容按自身高度排布且可滚动
        val scrollBox = findBox(root, "scroll.weight")!!
        val weighted = findBox(root, "scroll.weighted")!!
        assertEquals(30f, weighted.height, 0.6f)
        assertEquals(50f, scrollBox.contentHeight, 0.1f)

        // 固定高度 Column 内 weight 拉伸
        val colRoot = findBox(root, "col.weight.root")!!
        val colWeighted = findBox(root, "col.weighted")!!
        val colFixed = findBox(root, "col.fixed")!!
        assertEquals(250f, colWeighted.height, 0.6f)
        assertEquals(50f, colFixed.height, 0.6f)
        assertEquals(colFixed.y, colRoot.y + 250f, 0.6f)
    }

    @Test
    fun clickableModifierSupportsBoxAndTextLinkWithHoverAndKeyboardActivation() {
        val rt = runtime(400f, 500f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "click.root") {
                box(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .height(48f)
                        .background(rt.theme.colors.accentSoft, 10f)
                        .clickable("click.box") {
                            rt.state.setNumber("box.clicks", rt.state.number("box.clicks") + 1f)
                            rt.invalidate()
                        },
                    contentAlignment = ContentAlignment.Center,
                    key = "click.box.node",
                ) {
                    text("可点击 Box")
                }
                box(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .height(48f)
                        .clickable("click.disabled", enabled = false) {
                            rt.state.setNumber("disabled.clicks", 1f)
                        },
                    key = "click.disabled.node",
                ) {}
                text(
                    text = "前往设置",
                    key = "click.link",
                    onClick = {
                        rt.state.setNumber("link.clicks", rt.state.number("link.clicks") + 1f)
                        rt.invalidate()
                    },
                )
            }
        }
        rt.clickId("click.box")
        assertEquals(1f, rt.state.number("box.clicks"))
        assertEquals("click.box", rt.focusedId)
        assertTrue(rt.onKeyEnter())
        assertEquals(2f, rt.state.number("box.clicks"))
        assertNull(rt.findInteractive("click.disabled"))

        rt.clickId("click.link")
        assertEquals(1f, rt.state.number("link.clicks"))
        // 移开指针取消悬停高亮，验证链接默认强调色
        rt.onPointerMove(0f, 0f)
        val linkText = rt.displayList().commands.filterIsInstance<DrawCommand.Text>().first { it.text == "前往设置" }
        assertEquals(rt.theme.colors.accent.argb, linkText.color.argb)
    }

    @Test
    fun tabsSegmentedControlAndNavigationRailSelectItems() {
        val rt = runtime(400f, 720f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "nav.root") {
                tabs(
                    id = "tabs",
                    items = listOf(ChoiceItem("a", "A"), ChoiceItem("b", "B"), ChoiceItem("c", "C")),
                    selected = rt.state.text("tab.selected", "a"),
                    modifier = Modifier().fillMaxWidth(),
                    onSelect = {
                        rt.state.setText("tab.selected", it)
                        rt.state.setNumber("tab.calls", rt.state.number("tab.calls") + 1f)
                        rt.invalidate()
                    },
                )
                segmentedControl(
                    id = "seg",
                    options = listOf(ChoiceItem("x", "X"), ChoiceItem("y", "Y")),
                    selected = rt.state.text("seg.selected", "x"),
                    modifier = Modifier().fillMaxWidth(),
                    onSelect = {
                        rt.state.setText("seg.selected", it)
                        rt.invalidate()
                    },
                )
                navigationRail(
                    id = "nav",
                    items = listOf(
                        ChoiceItem("home", "主页", glyph = "home"),
                        ChoiceItem("log", "输出", glyph = "log", badge = "2"),
                    ),
                    selected = rt.state.text("nav.selected", "home"),
                    onSelect = {
                        rt.state.setText("nav.selected", it)
                        rt.invalidate()
                    },
                )
                tabs(
                    id = "tabs.disabled",
                    items = listOf(ChoiceItem("a", "A")),
                    selected = "a",
                    enabled = false,
                    modifier = Modifier().fillMaxWidth(),
                )
            }
        }
        val tabsBox = findBox(rt.layoutRoot(), "tabs")!!
        assertEquals(3, tabsBox.slots.size)
        assertTrue(tabsBox.slots.all { kotlin.math.abs(it.width - 400f / 3f) < 0.6f })

        rt.clickId(UiInteraction.tabSlotId("tabs", "b"))
        assertEquals("b", rt.state.text("tab.selected"))
        assertEquals(1f, rt.state.number("tab.calls"))
        assertNull(rt.findInteractive(UiInteraction.tabSlotId("tabs.disabled", "a")))

        rt.clickId(UiInteraction.segmentSlotId("seg", "y"))
        assertEquals("y", rt.state.text("seg.selected"))

        rt.clickId(UiInteraction.navSlotId("nav", "log"))
        assertEquals("log", rt.state.text("nav.selected"))
    }

    @Test
    fun ratingReadOnlyAndInteractiveClick() {
        val rt = runtime(360f, 200f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "rating.root") {
                rating(id = "rate.ro", value = 3, readOnly = true)
                rating(
                    id = "rate.edit",
                    value = rt.state.number("rating", 2f).toInt(),
                    readOnly = false,
                    onChange = {
                        rt.state.setNumber("rating", it.toFloat())
                        rt.invalidate()
                    },
                )
            }
        }
        assertNull(rt.findInteractive(UiInteraction.ratingSlotId("rate.ro", 0)))
        val slot = assertNotNull(rt.findInteractive(UiInteraction.ratingSlotId("rate.edit", 3)))
        assertTrue(slot.width >= 32f && slot.height >= 32f)
        rt.clickId(UiInteraction.ratingSlotId("rate.edit", 3))
        assertEquals(4f, rt.state.number("rating"))
    }

    @Test
    fun progressSpinnerIconAndSemanticInfoTone() {
        val rt = runtime(420f, 520f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "status.root") {
                progress(value = 0.5f, label = "同步进度", tone = UiTone.Info, modifier = Modifier().fillMaxWidth())
                progress(value = 0f, label = "连接中", indeterminate = true, key = "progress.indeterminate")
                progress(value = 1f, tone = UiTone.Success, modifier = Modifier().fillMaxWidth())
                spinner(tone = UiTone.Accent, label = "加载中", key = "spinner.main")
                icon(name = "star", color = rt.theme.colors.warning, key = "icon.star")
                badge("提示", tone = UiTone.Info)
            }
        }
        val root = rt.layoutRoot()
        for (key in listOf("progress.indeterminate", "spinner.main", "icon.star")) {
            val box = assertNotNull(findBox(root, key), "缺少节点 $key")
            assertTrue(box.width > 0f && box.height > 0f)
        }
        val list = rt.displayList()
        val texts = list.commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.contains("同步进度"))
        assertTrue(texts.contains("50%"))
        assertTrue(texts.contains("加载中"))
        assertTrue(list.commands.filterIsInstance<DrawCommand.Line>().isNotEmpty(), "Spinner 应使用 Line 弧线绘制")
        val revisionBefore = rt.revision
        val commandsBefore = list.commands
        rt.setAnimationPhase(0.5f)
        val phaseChanged = rt.displayList()
        assertTrue(rt.revision > revisionBefore)
        assertTrue(phaseChanged.commands != commandsBefore)

        // 7 套预设与种子派生均具备 info 语义色
        assertTrue(VrcColorSchemePresets.all.all { it.info.alpha > 0.5f })
        val customLight = moe.lolosia.keelxr.ui.theme.VrcColorScheme.derive(
            moe.lolosia.keelxr.ui.graphics.UiColor.opaque(0x4E7FEA),
            moe.lolosia.keelxr.ui.theme.ThemeMode.Light,
        )
        val customDark = moe.lolosia.keelxr.ui.theme.VrcColorScheme.derive(
            moe.lolosia.keelxr.ui.graphics.UiColor.opaque(0x4E7FEA),
            moe.lolosia.keelxr.ui.theme.ThemeMode.Dark,
        )
        assertTrue(customLight.info.alpha > 0.5f)
        assertTrue(customDark.info.alpha > 0.5f)
    }

    @Test
    fun alertDialogBlocksUnderlyingHitsAndSupportsConfirmCancelEscapeAndSnackbarAction() {
        val rt = runtime(480f, 640f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth(), spacing = 8f, key = "dialog.root") {
                button(
                    id = "under",
                    label = "下层按钮",
                    onClick = {
                        rt.state.setNumber("under.clicks", rt.state.number("under.clicks") + 1f)
                        rt.invalidate()
                    },
                )
                button(
                    id = "open",
                    label = "打开对话框",
                    onClick = {
                        rt.state.setFlag("dialog.open", true)
                        rt.invalidate()
                    },
                )
                if (rt.state.flag("dialog.open", false)) {
                    alertDialog(
                        id = "confirm.dialog",
                        title = "删除预设？",
                        message = "删除后无法恢复。",
                        tone = UiTone.Danger,
                        confirmText = "删除",
                        cancelText = "取消",
                        onConfirm = {
                            rt.state.setFlag("dialog.open", false)
                            rt.state.setNumber("confirm.clicks", rt.state.number("confirm.clicks") + 1f)
                            rt.invalidate()
                        },
                        onCancel = {
                            rt.state.setFlag("dialog.open", false)
                            rt.state.setNumber("cancel.clicks", rt.state.number("cancel.clicks") + 1f)
                            rt.invalidate()
                        },
                    )
                }
            }
            ui.snackbar(
                message = "设置已保存",
                tone = UiTone.Success,
                actionText = "撤销",
                key = "snack",
                onAction = {
                    rt.state.setFlag("snack.undo", true)
                    rt.invalidate()
                },
            )
        }
        rt.clickId("under")
        assertEquals(1f, rt.state.number("under.clicks"))

        rt.clickId("open")
        assertTrue(rt.state.flag("dialog.open"))
        val under = rt.findInteractive("under")!!
        val hit = rt.hitTest(under.x + under.width / 2f, under.y + under.height / 2f)
        assertEquals(UiInteraction.partSlotId("confirm.dialog", "scrim"), hit?.id)
        // 模态阻挡下层：点击原按钮坐标不会触发下层按钮
        val cx = under.x + under.width / 2f
        val cy = under.y + under.height / 2f
        rt.onPointerMove(cx, cy)
        rt.onPointerDown(cx, cy)
        rt.onPointerUp(cx, cy)
        assertEquals(1f, rt.state.number("under.clicks"))

        // 确认按钮
        rt.clickId(UiInteraction.partSlotId("confirm.dialog", "confirm"))
        assertEquals(1f, rt.state.number("confirm.clicks"))
        assertFalse(rt.state.flag("dialog.open"))

        // 重新打开后 Esc 触发 onCancel
        rt.clickId("open")
        assertTrue(rt.onKeyEscape())
        assertEquals(1f, rt.state.number("cancel.clicks"))
        assertFalse(rt.state.flag("dialog.open"))

        // Snackbar 行动作
        rt.clickId(UiInteraction.partSlotId("snack", "action"))
        assertTrue(rt.state.flag("snack.undo"))
    }

    @Test
    fun navigatorKeepsPageAndBackStackInStateHolder() {
        val state = UiStateHolder()
        val navigator = UiNavigator(state, "nav")
        assertEquals("p1", navigator.current("p1"))
        navigator.push("p2")
        navigator.push("p3")
        assertEquals("p3", navigator.current("p1"))
        assertTrue(navigator.back())
        assertEquals("p2", navigator.current("p1"))
        assertTrue(navigator.back())
        assertEquals("p1", navigator.current("p1"))
        assertFalse(navigator.back())
        navigator.select("p4")
        assertTrue(navigator.isSelected("p4"))
        assertFalse(navigator.isSelected("p1"))
    }

    @Test
    fun dropdownOpensScrollableOverlaySelectsAndCloses() {
        val options = listOf(
            ChoiceItem("en", "英语"),
            ChoiceItem("ja", "日语"),
            ChoiceItem("zh", "简体中文"),
        )
        val rt = runtime(480f, 480f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth().padding(16f), spacing = 12f) {
                ui.dropdown(
                    id = "lang",
                    value = rt.state.text("lang", "en"),
                    label = "目标语言",
                    options = options,
                    selected = rt.state.text("lang", "en"),
                    modifier = Modifier().fillMaxWidth(),
                    onSelect = {
                        rt.state.setText("lang", it)
                        rt.invalidate()
                    },
                )
            }
        }
        assertNull(rt.openDropdownId)
        rt.clickId("lang")
        assertEquals("lang", rt.openDropdownId)
        assertNotNull(rt.findInteractive("dropdown.option.lang.ja"))
        assertNotNull(rt.findInteractive("dropdown.option.lang.zh"))
        // 点击选项后回写并关闭覆盖层
        rt.clickId("dropdown.option.lang.ja")
        assertEquals("ja", rt.state.text("lang"))
        assertNull(rt.openDropdownId)
        assertNull(rt.findInteractive("dropdown.option.lang.zh"))
        // 再打开后 Esc 收起
        rt.clickId("lang")
        assertEquals("lang", rt.openDropdownId)
        assertTrue(rt.onKeyEscape())
        assertNull(rt.openDropdownId)
    }

    @Test
    fun tableRendersHeaderRowsAndEmptyState() {
        val rt = runtime(480f, 480f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth().padding(16f), spacing = 12f) {
                ui.table(
                    id = "usage",
                    columns = listOf(
                        UiNode.Table.Column("日期", 1.2f),
                        UiNode.Table.Column("次数", 1f, TextAlign.Right),
                    ),
                    rows = listOf(listOf("2026-12-28", "42"), listOf("2026-12-29", "7")),
                    modifier = Modifier().fillMaxWidth(),
                )
                ui.table(
                    id = "empty",
                    columns = listOf(UiNode.Table.Column("日期")),
                    rows = emptyList(),
                    emptyText = "暂无用量",
                    modifier = Modifier().fillMaxWidth(),
                )
            }
        }
        val texts = rt.displayList().commands.filterIsInstance<DrawCommand.Text>().map { it.text }
        assertTrue(texts.contains("日期"))
        assertTrue(texts.contains("2026-12-28"))
        assertTrue(texts.contains("42"))
        assertTrue(texts.contains("暂无用量"))
        val table = findBox(rt.layoutRoot(), "usage")!!
        val empty = findBox(rt.layoutRoot(), "empty")!!
        assertTrue(table.height > empty.height)
    }

    @Test
    fun datePickerOpensCalendarNavigatesAndSelectsDay() {
        val rt = runtime(480f, 480f) { ui, rt ->
            ui.column(modifier = Modifier().fillMaxWidth().padding(16f), spacing = 12f) {
                ui.datePicker(
                    id = "from",
                    value = rt.state.text("from", "2026-12-29"),
                    label = "开始日期",
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        rt.state.setText("from", it)
                        rt.invalidate()
                    },
                )
            }
        }
        rt.clickId("from")
        assertEquals("from", rt.openDatePickerId)
        assertNotNull(rt.findInteractive("datepick.day.from.2026-12-15"))
        assertNotNull(rt.findInteractive("datepick.from.prev"))
        rt.clickId("datepick.day.from.2026-12-15")
        assertEquals("2026-12-15", rt.state.text("from"))
        assertNull(rt.openDatePickerId)
        // 打开后切到上个月并选择 11 月的一天
        rt.clickId("from")
        rt.clickId("datepick.from.prev")
        assertNotNull(rt.findInteractive("datepick.day.from.2026-11-10"))
        rt.clickId("datepick.day.from.2026-11-10")
        assertEquals("2026-11-10", rt.state.text("from"))
    }
}
