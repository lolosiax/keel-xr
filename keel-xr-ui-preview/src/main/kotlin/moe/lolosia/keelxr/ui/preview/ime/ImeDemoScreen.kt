package moe.lolosia.keelxr.ui.preview.ime

import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle

/** 演示页：一个输入框 + 输入链路状态，键盘与候选条由 [VirtualKeyboardCompositor] 叠加绘制。 */
class ImeDemoScreen(
    private val onRequestFocus: () -> Unit = {},
    private val onExit: () -> Unit = {},
) : UiScreen {

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        val style = MicaStyle
        ui.column(
            modifier = Modifier().fillMaxWidth().fillMaxHeight().padding(24f),
            spacing = 12f,
        ) {
            row(modifier = Modifier().fillMaxWidth(), spacing = 12f, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text("IME 与虚拟键盘演示", fontSize = style.fontSizeDisplay, weight = style.weightSemiBold)
                    text(
                        "微软 Windows 11 OSK 风格传统/平板双布局；系统输入法提供候选与上屏，Shift/语言/输入法按钮由演示链路驱动。",
                        fontSize = style.fontSizeBody,
                        color = colors.textSecondary,
                    )
                }
                button(
                    id = "ime.open",
                    label = "打开键盘",
                    kind = ButtonKind.Secondary,
                    onClick = onRequestFocus,
                )
                button(
                    id = "ime.exit",
                    label = "退出演示",
                    kind = ButtonKind.Ghost,
                    onClick = onExit,
                )
            }
            card(modifier = Modifier().fillMaxWidth(), spacing = 8f) {
                text("输入内容", fontSize = style.fontSizeTitle, weight = style.weightSemiBold)
                textField(
                    id = "ime.input",
                    value = runtime.state.text("ime.text"),
                    placeholder = "点击这里开始输入：实体键盘或鼠标点击下方虚拟键盘…",
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        runtime.state.setText("ime.text", it)
                        runtime.invalidate()
                    },
                    onSubmit = {
                        runtime.state.setText("ime.submitted", it)
                        runtime.invalidate()
                    },
                )
                val submitted = runtime.state.text("ime.submitted")
                text(
                    text = if (submitted.isEmpty()) {
                        "提示：点击输入框唤起键盘；候选条可切换“传统/平板”布局；Shift 切换输入法中英文模式，语言与输入法键独立。"
                    } else {
                        "最近一次回车上屏：$submitted"
                    },
                    fontSize = style.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
            card(modifier = Modifier().fillMaxWidth(), spacing = 8f) {
                text("输入链路状态", fontSize = style.fontSizeTitle, weight = style.weightSemiBold)
                flowRow(modifier = Modifier().fillMaxWidth(), spacing = 8f, runSpacing = 8f) {
                    val nativeReady = runtime.state.flag("ime.nativeReady", false)
                    val focused = runtime.state.flag("ime.nativeFocus", false)
                    val chinese = runtime.state.flag("ime.chinese", false)
                    val composing = runtime.state.flag("ime.composing", false)
                    badge(
                        label = if (nativeReady) "原生宿主：已加载" else "原生宿主：未加载",
                        tone = if (nativeReady) UiTone.Success else UiTone.Warning,
                    )
                    badge(
                        label = if (focused) "焦点：已接管" else "焦点：未接管",
                        tone = if (focused) UiTone.Success else UiTone.Neutral,
                    )
                    badge(
                        label = "输入法：${runtime.state.text("ime.imeName").ifEmpty { "未识别" }}",
                        tone = UiTone.Accent,
                    )
                    badge(
                        label = "键盘：${runtime.state.text("ime.layout").ifEmpty { "传统" }}",
                        tone = UiTone.Info,
                    )
                    badge(
                        label = "语言：${runtime.state.text("ime.language").ifEmpty { "中文" }}",
                        tone = UiTone.Neutral,
                    )
                    badge(
                        label = if (chinese) "模式：中文" else "模式：English",
                        tone = if (chinese) UiTone.Accent else UiTone.Neutral,
                    )
                    badge(
                        label = if (composing) "组合中" else "未组合",
                        tone = if (composing) UiTone.Info else UiTone.Neutral,
                    )
                    badge(
                        label = "候选：${runtime.state.number("ime.candidateCount").toInt()}",
                        tone = UiTone.Neutral,
                    )
                }
                text(
                    text = "预编辑：${runtime.state.text("ime.preedit").ifEmpty { "（无）" }}",
                    fontSize = style.fontSizeBody,
                    color = colors.textPrimary,
                )
                text(
                    text = runtime.state.text("ime.message").ifEmpty {
                        "点击输入框后，从实体键盘或屏幕键盘输入；输入法候选会横向显示在键盘顶部。"
                    },
                    fontSize = style.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
            divider()
            text(
                "演示窗口 1280×800；隐藏 Win32 宿主窗口持有系统 IME 焦点，输入结束后同步归还。",
                fontSize = style.fontSizeCaption,
                color = colors.textSecondary,
            )
        }
    }
}
