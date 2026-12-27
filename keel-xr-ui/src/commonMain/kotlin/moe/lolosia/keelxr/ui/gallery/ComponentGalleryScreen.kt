package moe.lolosia.keelxr.ui.gallery

import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.ContentAlignment
import moe.lolosia.keelxr.ui.runtime.HorizontalAlignment
import moe.lolosia.keelxr.ui.runtime.HorizontalArrangement
import moe.lolosia.keelxr.ui.runtime.ImageFit
import moe.lolosia.keelxr.ui.runtime.KeyboardType
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.TextAlign
import moe.lolosia.keelxr.ui.runtime.TextOverflow
import moe.lolosia.keelxr.ui.runtime.UiNavigator
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle

/**
 * 扩展控件展示页：覆盖文本排版、增强输入框、布局对齐、通用 clickable、导航/分段/评分、
 * 图标、进度/Spinner、Snackbar 与 AlertDialog，供预览接触表与迁移页面参考。
 */
class ComponentGalleryScreen : UiScreen {

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val navigator = UiNavigator(runtime.state, "comp.tabs")
        ui.scroll(modifier = Modifier().fillMaxWidth(), key = "components") {
            column(
                modifier = Modifier().fillMaxWidth().padding(MicaStyle.space20),
                spacing = MicaStyle.space16,
            ) {
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space16) {
                    navigationRail(
                        id = "comp.nav",
                        items = listOf(
                            ChoiceItem("home", "主页", glyph = "home"),
                            ChoiceItem("log", "输出", glyph = "log", badge = "3"),
                            ChoiceItem("settings", "设置", glyph = "settings"),
                        ),
                        selected = runtime.state.text("comp.nav.selected", "home"),
                        onSelect = {
                            runtime.state.setText("comp.nav.selected", it)
                            runtime.invalidate()
                        },
                    )
                    column(modifier = Modifier().weight(1f), spacing = MicaStyle.space16) {
                        textLayoutCard(runtime)
                        imageCard(runtime)
                        inputCard(runtime)
                        navigationCard(runtime, navigator)
                        actionsCard(runtime)
                        statusCard(runtime)
                        layoutCard(runtime)
                        iconCard(runtime)
                    }
                }
            }
        }
        if (runtime.state.flag("comp.dialog", false)) {
            ui.alertDialog(
                id = "comp.dialog",
                title = "删除换装预设？",
                message = "删除后该预设的参数回显与绑定关系将无法恢复，确定继续吗？",
                confirmText = "删除",
                cancelText = "取消",
                tone = UiTone.Danger,
                onConfirm = {
                    runtime.state.setFlag("comp.dialog", false)
                    runtime.state.setFlag("comp.deleted", true)
                    runtime.invalidate()
                },
                onCancel = {
                    runtime.state.setFlag("comp.dialog", false)
                    runtime.invalidate()
                },
            )
        }
    }

    private fun UiScope.imageCard(runtime: UiRuntime) {
        val colors = runtime.theme.colors
        card(modifier = Modifier().fillMaxWidth()) {
            text("图片与裁剪", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(
                modifier = Modifier().fillMaxWidth(),
                spacing = MicaStyle.space16,
                runSpacing = MicaStyle.space8,
            ) {
                imageBase64(
                    base64 = demoImageBase64,
                    modifier = Modifier().width(64f).height(64f),
                    contentScale = ImageFit.Cover,
                    cornerRadius = MicaStyle.radiusControl,
                )
                imageBase64(
                    base64 = demoImageBase64,
                    modifier = Modifier().width(96f).height(64f).background(colors.surfaceAlt, MicaStyle.radiusControl),
                    contentScale = ImageFit.Contain,
                    cornerRadius = 8f,
                )
                imageBase64(
                    base64 = "invalid-image-data",
                    modifier = Modifier().width(64f).height(64f),
                    contentScale = ImageFit.Cover,
                    cornerRadius = MicaStyle.radiusControl,
                    placeholderBackground = colors.surfaceAlt,
                )
            }
            text(
                "Base64 / 字节 / data URI 统一由 keel-image 解码（PNG/JPEG/WebP/GIF）",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            text(
                "Cover 裁剪 · Contain 留白 · 解码失败回退占位图标",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
        }
    }

    private fun UiScope.textLayoutCard(runtime: UiRuntime) {
        val colors = runtime.theme.colors
        card(modifier = Modifier().fillMaxWidth()) {
            text("文本排版", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            text(
                text = "单行省略：这是一段很长的中文文本，用来验证 Ellipsis 预截断与右侧对齐效果",
                modifier = Modifier().fillMaxWidth(),
                singleLine = true,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            text(
                text = "居中对齐文本",
                modifier = Modifier().fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            text(
                text = "右对齐 42%",
                modifier = Modifier().fillMaxWidth(),
                textAlign = TextAlign.Right,
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            text(
                text = "08:12:03 [INFO] keel-xr-ui online\n08:12:04 [WARN] latency 42ms",
                modifier = Modifier().fillMaxWidth().background(colors.surfaceAlt.withAlpha(0.6f), 8f).padding(MicaStyle.space8),
                fontSize = MicaStyle.fontSizeCaption,
                lineHeight = 18f,
                monospace = true,
            )
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space4) {
                link(
                    text = "前往设置 / 从官方模块库安装",
                    key = "comp.link.settings",
                    fontSize = MicaStyle.fontSizeCaption,
                    onClick = {
                        runtime.state.setNumber("comp.link.clicks", runtime.state.number("comp.link.clicks") + 1f)
                        runtime.invalidate()
                    },
                )
                val tipKey = "comp.tip.help"
                text(
                    text = "悬停查看提示",
                    key = tipKey,
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                    tooltip = "这是一个悬浮提示（tooltip 数据字段）",
                )
            }
            text(
                "链接点击次数：${runtime.state.number("comp.link.clicks").toInt()}",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            text(
                text = "超长文本限制两行并省略：这一段文字比较长，用来验证 maxLines 与 Ellipsis 组合时在可用宽度内折行并在第二行末尾补省略号，而不是继续溢出卡片边界。",
                modifier = Modifier().fillMaxWidth(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
        }
    }

    private fun UiScope.inputCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("输入框增强", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            textField(
                id = "comp.username",
                value = runtime.state.text("comp.username"),
                label = "账号",
                placeholder = "输入昵称或邮箱…",
                modifier = Modifier().fillMaxWidth(),
                onChange = {
                    runtime.state.setText("comp.username", it)
                    runtime.invalidate()
                },
            )
            textField(
                id = "comp.password",
                value = runtime.state.text("comp.password", "demo-pass"),
                label = "密码",
                placeholder = "输入密码…",
                password = true,
                modifier = Modifier().fillMaxWidth(),
                onChange = {
                    runtime.state.setText("comp.password", it)
                    runtime.invalidate()
                },
            )
            textField(
                id = "comp.error",
                value = runtime.state.text("comp.error"),
                label = "API Key",
                placeholder = "sk-…",
                errorText = "请输入有效的 API Key",
                modifier = Modifier().fillMaxWidth(),
                onChange = {
                    runtime.state.setText("comp.error", it)
                    runtime.invalidate()
                },
            )
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                textField(
                    id = "comp.code",
                    value = runtime.state.text("comp.code"),
                    label = "验证码（最多 6 位）",
                    placeholder = "6 位数字",
                    maxLength = 6,
                    keyboardType = KeyboardType.Numeric,
                    numericOnly = true,
                    modifier = Modifier().weight(1f),
                    onChange = {
                        runtime.state.setText("comp.code", it)
                        runtime.invalidate()
                    },
                )
                textField(
                    id = "comp.port",
                    value = runtime.state.text("comp.port", "9000"),
                    label = "端口",
                    maxLength = 5,
                    numericOnly = true,
                    modifier = Modifier().weight(1f),
                    onChange = {
                        runtime.state.setText("comp.port", it)
                        runtime.invalidate()
                    },
                )
            }
            textField(
                id = "comp.notes",
                value = runtime.state.text("comp.notes", "第一行说明\n第二行备注"),
                label = "多行备注",
                multiline = true,
                modifier = Modifier().fillMaxWidth(),
                onChange = {
                    runtime.state.setText("comp.notes", it)
                    runtime.invalidate()
                },
            )
            textField(
                id = "comp.disabled",
                value = "不可编辑",
                label = "禁用态",
                enabled = false,
                modifier = Modifier().fillMaxWidth(),
            )
        }
    }

    private fun UiScope.navigationCard(runtime: UiRuntime, navigator: UiNavigator) {
        val colors = runtime.theme.colors
        val selectedTab = navigator.current("overview")
        card(modifier = Modifier().fillMaxWidth()) {
            text("页内标签与分段选择", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            tabs(
                id = "comp.tabs",
                items = listOf(
                    ChoiceItem("overview", "概览", glyph = "nav"),
                    ChoiceItem("output", "输出", glyph = "log", badge = "3"),
                    ChoiceItem("settings", "设置", glyph = "settings"),
                ),
                selected = selectedTab,
                modifier = Modifier().fillMaxWidth(),
                onSelect = {
                    navigator.select(it)
                    runtime.invalidate()
                },
            )
            text(
                text = when (selectedTab) {
                    "output" -> "当前页：输出（日志与复制）"
                    "settings" -> "当前页：设置（追踪参数与保存）"
                    else -> "当前页：概览（状态卡与模块图片位）"
                },
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            segmentedControl(
                id = "comp.seg",
                options = listOf(
                    ChoiceItem("auto", "自动", glyph = "refresh"),
                    ChoiceItem("manual", "手动", glyph = "edit"),
                    ChoiceItem("off", "关闭", glyph = "close"),
                ),
                selected = runtime.state.text("comp.seg.selected", "auto"),
                modifier = Modifier().fillMaxWidth(),
                onSelect = {
                    runtime.state.setText("comp.seg.selected", it)
                    runtime.invalidate()
                },
            )
            val rating = runtime.state.number("comp.rating", 3f).toInt().coerceIn(0, 5)
            row(
                modifier = Modifier().fillMaxWidth(),
                spacing = MicaStyle.space12,
                verticalCenter = true,
                horizontalArrangement = HorizontalArrangement.SpaceBetween,
            ) {
                rating(id = "comp.rating.readonly", value = 4, readOnly = true)
                rating(
                    id = "comp.rating",
                    value = rating,
                    readOnly = false,
                    onChange = {
                        runtime.state.setNumber("comp.rating", it.toFloat())
                        runtime.invalidate()
                    },
                )
            }
        }
    }

    private fun UiScope.actionsCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("按钮与列表项", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space12) {
                button(
                    id = "comp.copy",
                    label = "复制日志",
                    kind = ButtonKind.Secondary,
                    leadingGlyph = "copy",
                    onClick = {
                        runtime.state.setNumber("comp.copy.clicks", runtime.state.number("comp.copy.clicks") + 1f)
                        runtime.invalidate()
                    },
                )
                button(
                    id = "comp.install",
                    label = "安装模块",
                    leadingGlyph = "download",
                    onClick = { runtime.state.setFlag("comp.installed", true) },
                )
                iconButton("comp.refresh", "refresh") {
                    runtime.state.setFlag("comp.refreshed", true)
                }
                iconButton("comp.close", "close") {
                    runtime.state.setFlag("comp.closed", true)
                }
            }
            column(spacing = MicaStyle.space8) {
                listItem(
                    id = "comp.list.log",
                    title = "输出日志",
                    subtitle = "等宽字体与可复制文本",
                    trailing = "查看",
                    leadingGlyph = "log",
                    trailingGlyph = "chevronRight",
                    modifier = Modifier().fillMaxWidth(),
                    onClick = { runtime.state.setFlag("comp.list.log", true) },
                )
                listItem(
                    id = "comp.list.module",
                    title = "官方模块库",
                    subtitle = "发现、安装与更新追踪模块",
                    trailingGlyph = "download",
                    leadingGlyph = "download",
                    selected = true,
                    modifier = Modifier().fillMaxWidth(),
                    onClick = { runtime.state.setFlag("comp.list.module", true) },
                )
                listItem(
                    id = "comp.list.disabled",
                    title = "不可用项",
                    subtitle = "禁用态不响应点击",
                    leadingGlyph = "lock",
                    enabled = false,
                    modifier = Modifier().fillMaxWidth(),
                )
            }
        }
    }

    private fun UiScope.statusCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("进度、加载与提示", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            progress(
                value = 0.62f,
                label = "同步进度",
                tone = UiTone.Info,
                modifier = Modifier().fillMaxWidth(),
            )
            progress(
                value = 0f,
                label = "连接中",
                indeterminate = true,
                tone = UiTone.Accent,
                modifier = Modifier().fillMaxWidth(),
            )
            progress(
                value = 1f,
                label = "完成",
                tone = UiTone.Success,
                modifier = Modifier().fillMaxWidth(),
            )
            flowRow(spacing = MicaStyle.space16, runSpacing = MicaStyle.space8) {
                spinner(tone = UiTone.Accent, label = "加载中…")
                spinner(tone = UiTone.Warning, label = "重连…")
                spinner(tone = UiTone.Info)
            }
            flowRow(spacing = MicaStyle.space8, runSpacing = MicaStyle.space8) {
                badge("默认")
                badge("精选", tone = UiTone.Accent)
                badge("已连接", tone = UiTone.Success)
                badge("待处理", tone = UiTone.Warning)
                badge("错误", tone = UiTone.Danger)
                badge("提示", tone = UiTone.Info)
            }
            snackbar(
                message = "设置已保存",
                tone = UiTone.Success,
                actionText = "撤销",
                key = "comp.snack.success",
                onAction = { runtime.state.setFlag("comp.undo", true) },
            )
            snackbar(
                message = "设备连接不稳定，请检查 OSC 端口",
                tone = UiTone.Warning,
                key = "comp.snack.warning",
            )
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space8) {
                button(
                    id = "comp.dialog.open",
                    label = "打开确认对话框",
                    kind = ButtonKind.Ghost,
                    onClick = {
                        runtime.state.setFlag("comp.dialog", true)
                        runtime.invalidate()
                    },
                )
                text(
                    "删除状态：${if (runtime.state.flag("comp.deleted", false)) "已删除" else "未删除"}",
                    fontSize = MicaStyle.fontSizeCaption,
                )
            }
        }
    }

    private fun UiScope.layoutCard(runtime: UiRuntime) {
        val colors = runtime.theme.colors
        card(modifier = Modifier().fillMaxWidth()) {
            text("布局对齐与约束", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            // 固定 120dp + 剩余宽度 weight(1f)
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                box(
                    modifier = Modifier().width(120f).height(40f).background(colors.accentSoft, 10f),
                    contentAlignment = ContentAlignment.Center,
                ) {
                    text("固定 120dp", fontSize = MicaStyle.fontSizeCaption, color = colors.accent)
                }
                box(
                    modifier = Modifier().weight(1f).height(40f).background(colors.surfaceAlt, 10f).border(colors.outline, 1f, 10f),
                    contentAlignment = ContentAlignment.Center,
                ) {
                    text("剩余宽度 weight(1f)", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                }
            }
            // Row horizontalArrangement
            row(
                modifier = Modifier().fillMaxWidth().height(36f),
                spacing = MicaStyle.space8,
                verticalCenter = true,
                horizontalArrangement = HorizontalArrangement.SpaceBetween,
            ) {
                badge("左")
                badge("中", tone = UiTone.Info)
                badge("右", tone = UiTone.Accent)
            }
            // Column horizontalAlignment
            column(
                modifier = Modifier().fillMaxWidth().background(colors.surfaceAlt.withAlpha(0.5f), 10f).padding(MicaStyle.space8),
                spacing = 4f,
                horizontalAlignment = HorizontalAlignment.Center,
            ) {
                text("Column 居中对齐", fontSize = MicaStyle.fontSizeCaption)
                badge("居中", tone = UiTone.Accent)
            }
            // 通用 clickable Modifier
            box(
                modifier = Modifier()
                    .fillMaxWidth()
                    .height(44f)
                    .background(colors.accentSoft.withAlpha(0.6f), 12f)
                    .border(colors.accent.withAlpha(0.4f), 1f, 12f)
                    .clickable("comp.click.box") {
                        runtime.state.setNumber("comp.click.clicks", runtime.state.number("comp.click.clicks") + 1f)
                        runtime.invalidate()
                    },
                contentAlignment = ContentAlignment.Center,
            ) {
                text(
                    "可点击 Box（clickable Modifier）· 点击 ${runtime.state.number("comp.click.clicks").toInt()} 次",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.accent,
                )
            }
        }
    }

    private fun UiScope.iconCard(runtime: UiRuntime) {
        val colors = runtime.theme.colors
        val names = listOf(
            "nav", "home", "log", "copy", "settings", "download", "star", "check",
            "close", "refresh", "link", "warning", "info", "eye", "eyeOff", "search",
            "add", "delete", "edit", "upload", "user", "globe", "volume", "mic", "bell", "lock", "image",
        )
        card(modifier = Modifier().fillMaxWidth()) {
            text("矢量图标库", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space8) {
                for (name in names) {
                    column(
                        modifier = Modifier().width(56f),
                        spacing = 2f,
                        horizontalAlignment = HorizontalAlignment.Center,
                    ) {
                        icon(name = name, color = if (name == "star") colors.warning else colors.textPrimary, size = 22f)
                        text(name, fontSize = 10f, color = colors.textSecondary, singleLine = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            text(
                "图标同时可用于 Button.leadingGlyph、ListItem 首尾图标与 IconButton.glyph",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
        }
    }

    /** 32x32 蓝紫圆形演示图（PNG，仅用于预览接触表与解码自检）。 */
    private val demoImageBase64 = """
        iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAAEeklEQVR42u3XP+veZBQGYL+iQ4cOHQodHDp0KLyGGAhpiIQQAjHE
        QAghEkIIvAoOTpa21BYVq6j4BxU/gpP74/UJ+vpra106nPXh4jzDue+3/vo7hP9z3noDeNkH7t199voAd04/hrunH8K7p+/De6fv
        Qnr6Ntw7PQvvn74J1enr0Jy+Ch+cvgwfnp6+esDt6KdwJwKIACKACCACiAAigAggAogAoqdhjJ68GsCt+JfwTvxzuB0DxAAxQAwQ
        A8QAMUAMEAPEADFADBA/CXP8RfgofvzigJvJr+FWApAAJAAJQAKQACQACUACkAAkAAlAApAAJAAJQPI4bMmjqwNupL+FmylACpAC
        pAApQAqQAqQAKUAKkAKkAClACpACpAApQAqQPgpH+vCKgAwgA8gAMoAMIAPIADKADCADyAAygAwgA8gAMoAMIAPIADKA7AqA6/nv
        4UYOkAPkADlADpAD5AA5QA6QA+QAOUAOkAPkADlADpAD5AA5QP4wfJw/uAy4VvwRrhcABUABUAAUAAVAAVAAFAAFQAFQABQABUAB
        UAAUAAVAAVAAFAAFQPEgfFrcvwAoAUqAEqAEKAFKgBKgBCgBSoASoAQoAUqAEqAEKAFKgBKgBCgBSoASoAQoLwEqgAqgAqgAKoAK
        oAKoACqACqACqAAqgAqgAqgAKoAKoAKoACqACqACqACqS4AaoAaoAWqAGqAGqAFqgBqgBqgBaoAaoAaoAWqAGqAGqAFqgBqgBqgB
        aoD6EqABaAAagAagAWgAGoAGoAFoABqABqABaAAagAagAWgAGoAGoAFoABqABqB5DuDt9s9wrQVoAVqAFqAFaAFagBagBWgBWoAW
        oAVoAVqAFqAFaAFagBagBWgBWoAWoL0fPms/f84GOoAOoAPoADqADqAD6AA6gA6gA+gAOoAOoAPoADqADqAD6AA6gA6gA+gAuktf
        0AP0AD1AD9AD9AA9QA/QA/QAPUAP0AP0AD1AD9AD9AA9QA/QA/QAPUAP0F8CDAADwAAwAAwAA8AAMAAMAAPAADAADAADwAAwAAwA
        A8AAMAAMAAPAADAADJcAI8AIMAKMACPACDACjAAjwAgwAowAI8AIMAKMACPACDACjAAjwAgwAowA4yXABDABTAATwAQwAUwAE8AE
        MAFMABPABDABTAATwAQwAUwAE8AEMAFMABPAdP9f3IIZYAaYAWaAGWAGmAFmgBlgBpgBZoAZYAaYAWaAGWAGmAFmgBlgBpgfXOEa
        LgALwAKwACwAC8ACsAAsAAvAArAALAALwAKwACwAC8ACsAAsVz3HK8AKsAKsACvACrACrAArwAqwAqwAK8AKsAKsACvACrACrADr
        wxdIRBvABrABbAAbwAawAWwAG8AGsAFsABvABrABbAAbwAawPXqJTLgD7AA7wA6wA+wAO8AOsAPsADvADrAD7AA7wA6wP35FqfgA
        OAAOgAPgADgADoAD4AA4AA6AA+B48h/0gjPAGeAMcAY4A5wBzgBngDPAGeD89DU2o0+evSmnLzX/AGsbcak2LKKaAAAAAElFTkSu
        QmCC
    """.trimIndent()
}
