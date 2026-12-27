package moe.lolosia.keelxr.ui.gallery

import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle

/** 9:16 竖屏通知示例页：用于演示多窗口、激活切换与仅激活窗口接收键盘输入。 */
class NotificationScreen : UiScreen {

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space20), spacing = MicaStyle.space16) {
            row(modifier = Modifier().fillMaxWidth(), verticalCenter = true, spacing = MicaStyle.space8) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text("通知", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
                    text("9:16 · 720×1280dp", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                }
                badge("操作模式", tone = UiTone.Accent)
            }
            card(modifier = Modifier().fillMaxWidth()) {
                column(spacing = MicaStyle.space8) {
                    text("系统状态", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                    listItem(
                        id = "notice.ready",
                        title = "窗口系统就绪",
                        subtitle = "操作模式下可切换激活窗口",
                        trailing = "已连接",
                        modifier = Modifier().fillMaxWidth(),
                        onClick = { runtime.invalidate() },
                    )
                    divider()
                    listItem(
                        id = "notice.lod",
                        title = "LOD 自动分档",
                        subtitle = "靠近升高、远离降档，布局不跳变",
                        trailing = "自动",
                        modifier = Modifier().fillMaxWidth(),
                        onClick = { runtime.invalidate() },
                    )
                    divider()
                    listItem(
                        id = "notice.anchor",
                        title = "位置锁定",
                        subtitle = "世界坐标不跟随头显",
                        trailing = "世界",
                        modifier = Modifier().fillMaxWidth(),
                        onClick = { runtime.invalidate() },
                    )
                }
            }
            card(modifier = Modifier().fillMaxWidth()) {
                column(spacing = MicaStyle.space8) {
                    text("快捷输入（仅激活窗口接收键盘）", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                    textField(
                        id = "notice.field",
                        value = runtime.state.text("notice.text"),
                        placeholder = "点击输入…",
                        modifier = Modifier().fillMaxWidth(),
                        onChange = {
                            runtime.state.setText("notice.text", it)
                            runtime.invalidate()
                        },
                    )
                }
            }
            box(
                modifier = Modifier()
                    .fillMaxWidth()
                    .background(colors.surfaceAlt.withAlpha(0.6f), MicaStyle.radiusCard)
                    .padding(MicaStyle.space12),
            ) {
                text(
                    "点击本窗口可切换为激活窗口；退出操作模式后内容冻结。",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
    }
}
