package moe.lolosia.keelxr.ui.preview.ime

import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.KeyboardType
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle

/** 演示页：四个不同亲和性的输入框 + 输入链路状态，键盘与候选条由 [VirtualKeyboardCompositor] 叠加绘制。 */
class ImeDemoScreen(
    private val onRequestFocus: () -> Unit = {},
    private val onExit: () -> Unit = {},
) : UiScreen {

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        val style = MicaStyle
        fun textFieldChange(key: String): (String) -> Unit = {
            runtime.state.setText(key, it)
            runtime.invalidate()
        }
        fun textFieldSubmit(label: String): (String) -> Unit = {
            runtime.state.setText("ime.submitted", "$label：$it")
            runtime.invalidate()
        }
        ui.column(
            modifier = Modifier().fillMaxWidth().fillMaxHeight().padding(20f),
            spacing = 8f,
        ) {
            row(modifier = Modifier().fillMaxWidth(), spacing = 12f, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 1f) {
                    text("IME 与虚拟键盘演示", fontSize = style.fontSizeTitle, weight = style.weightSemiBold)
                    text(
                        "传统布局 · 符号大全 · Shift 中英文 · Tab 切换输入框 · 输入框亲和性（文本/数字/密码/邮箱）",
                        fontSize = style.fontSizeCaption,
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
            card(modifier = Modifier().fillMaxWidth(), spacing = 6f) {
                text("输入内容（Tab 切换到下一个输入框）", fontSize = style.fontSizeBody, weight = style.weightSemiBold)
                textField(
                    id = "ime.input",
                    value = runtime.state.text("ime.text"),
                    placeholder = "普通文本：中文/English 混合输入…",
                    modifier = Modifier().fillMaxWidth(),
                    onChange = textFieldChange("ime.text"),
                    onSubmit = textFieldSubmit("文本"),
                )
                row(modifier = Modifier().fillMaxWidth(), spacing = 8f) {
                    textField(
                        id = "ime.number",
                        value = runtime.state.text("ime.number"),
                        placeholder = "数字：支持小数/负号",
                        modifier = Modifier().weight(1f),
                        keyboardType = KeyboardType.Numeric,
                        onChange = textFieldChange("ime.number"),
                        onSubmit = textFieldSubmit("数字"),
                    )
                    textField(
                        id = "ime.password",
                        value = runtime.state.text("ime.password"),
                        placeholder = "密码：掩码显示",
                        modifier = Modifier().weight(1f),
                        password = true,
                        keyboardType = KeyboardType.Password,
                        onChange = textFieldChange("ime.password"),
                        onSubmit = textFieldSubmit("密码"),
                    )
                    textField(
                        id = "ime.email",
                        value = runtime.state.text("ime.email"),
                        placeholder = "邮箱：ASCII 直输",
                        modifier = Modifier().weight(1f),
                        keyboardType = KeyboardType.Email,
                        onChange = textFieldChange("ime.email"),
                        onSubmit = textFieldSubmit("邮箱"),
                    )
                }
                val submitted = runtime.state.text("ime.submitted")
                text(
                    text = if (submitted.isEmpty()) {
                        "符号按钮在左下角，连续输入符号可切换“锁定/解锁”；密码/数字/邮箱聚焦时自动切到直输键盘，不唤起中文输入法。"
                    } else {
                        "最近一次回车上屏：$submitted"
                    },
                    fontSize = style.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
            card(modifier = Modifier().fillMaxWidth(), spacing = 5f) {
                flowRow(modifier = Modifier().fillMaxWidth(), spacing = 6f, runSpacing = 5f) {
                    val nativeReady = runtime.state.flag("ime.nativeReady", false)
                    val focused = runtime.state.flag("ime.nativeFocus", false)
                    val chinese = runtime.state.flag("ime.chinese", false)
                    val composing = runtime.state.flag("ime.composing", false)
                    val locked = runtime.state.flag("ime.symbolLocked", false)
                    badge(
                        label = if (nativeReady) "原生宿主：已加载" else "原生宿主：未加载",
                        tone = if (nativeReady) UiTone.Success else UiTone.Warning,
                    )
                    badge(
                        label = "亲和：${runtime.state.text("ime.affinity").ifEmpty { "文本" }}",
                        tone = UiTone.Info,
                    )
                    badge(
                        label = "键盘：${runtime.state.text("ime.page").ifEmpty { "中英文" }}",
                        tone = UiTone.Neutral,
                    )
                    if (runtime.state.text("ime.page") == "符号") {
                        badge(
                            label = "分类：${runtime.state.text("ime.symbolCategory").ifEmpty { "常用" }}",
                            tone = UiTone.Neutral,
                        )
                        badge(
                            label = if (locked) "符号页：锁定" else "符号页：解锁",
                            tone = if (locked) UiTone.Accent else UiTone.Neutral,
                        )
                    }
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
                    badge(
                        label = if (focused) "焦点：已接管" else "焦点：未接管",
                        tone = if (focused) UiTone.Success else UiTone.Neutral,
                    )
                }
                text(
                    text = "预编辑：${runtime.state.text("ime.preedit").ifEmpty { "（无）" }}　输入法：${runtime.state.text("ime.imeName").ifEmpty { "未识别" }}",
                    fontSize = style.fontSizeCaption,
                    color = colors.textPrimary,
                )
                text(
                    text = runtime.state.text("ime.message").ifEmpty {
                        "点击输入框后，从实体键盘或屏幕键盘输入；拼音气泡显示在左上角。"
                    },
                    fontSize = style.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
    }
}
