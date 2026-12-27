package moe.lolosia.keelxr.ui.gallery

import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.SizeClass
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets

/**
 * 基础控件库画廊：展示首版按钮/输入/指示/列表组件与主题切换，
 * JVM 预览与 SteamVR 插件共用同一份页面定义。
 */
class WidgetGalleryScreen : UiScreen {

    override fun build(ui: UiScope, runtime: UiRuntime) {
        ui.scroll(modifier = Modifier().fillMaxWidth(), key = "gallery") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space24), spacing = MicaStyle.space20) {
                header(runtime)
                themeCard(runtime)
                if (runtime.sizeClass == SizeClass.Expanded) {
                    row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space20) {
                        column(modifier = Modifier().weight(1f), spacing = MicaStyle.space20) {
                            buttonsCard(runtime)
                            inputsCard(runtime)
                        }
                        column(modifier = Modifier().weight(1f), spacing = MicaStyle.space20) {
                            indicatorsCard(runtime)
                            materialsCard(runtime)
                            listCard(runtime)
                        }
                    }
                } else {
                    buttonsCard(runtime)
                    inputsCard(runtime)
                    indicatorsCard(runtime)
                    materialsCard(runtime)
                    listCard(runtime)
                }
                text(
                    "Keel XR UI · 预览与真机共用同一份 DisplayList",
                    fontSize = MicaStyle.fontSizeCaption,
                    modifier = Modifier().padding(MicaStyle.space8),
                )
            }
        }
    }

    private fun UiScope.header(runtime: UiRuntime) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            iconButton("header.refresh", "≡") {
                runtime.state.setNumber("clicks", runtime.state.number("clicks") + 1f)
                runtime.invalidate()
            }
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                text("Keel XR UI", fontSize = MicaStyle.fontSizeDisplay, weight = MicaStyle.weightSemiBold)
                text("基础控件库 · ${runtime.theme.colors.displayName}", fontSize = MicaStyle.fontSizeCaption)
            }
            badge("浅色云母", tone = UiTone.Accent)
            badge(runtime.sizeClass.name)
        }
    }

    private fun UiScope.themeCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("主题", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space8, runSpacing = MicaStyle.space8) {
                for (preset in VrcColorSchemePresets.all) {
                    chip(
                        id = "theme.${preset.id}",
                        label = preset.displayName,
                        selected = runtime.theme.colors.id == preset.id,
                        onClick = {
                            runtime.setTheme(preset)
                            runtime.invalidate()
                        },
                    )
                }
            }
            flowRow(spacing = MicaStyle.space8, runSpacing = MicaStyle.space8) {
                val transparent = runtime.state.flag("transparentBg", false)
                chip(
                    id = "bg.transparent",
                    label = "透明背板",
                    selected = transparent,
                    onClick = {
                        val next = !transparent
                        runtime.state.setFlag("transparentBg", next)
                        runtime.setBackgroundOverride(if (next) UiColor.Transparent else null)
                        runtime.invalidate()
                    },
                )
            }
        }
    }

    private fun UiScope.materialsCard(runtime: UiRuntime) {
        val colors = runtime.theme.colors
        val transparent = runtime.state.flag("transparentBg", false)
        card(modifier = Modifier().fillMaxWidth()) {
            text("材质透明度", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space12) {
                for ((label, alpha) in listOf("云母 85%" to 0.85f, "玻璃 55%" to 0.55f, "轻纱 25%" to 0.25f)) {
                    box(
                        modifier = Modifier()
                            .width(128f)
                            .height(52f)
                            .background(colors.surface.withAlpha(alpha), 12f)
                            .border(colors.outline, 1f, 12f)
                            .padding(MicaStyle.space12),
                    ) {
                        text(label, fontSize = MicaStyle.fontSizeCaption, color = colors.textPrimary)
                    }
                }
            }
            text(
                if (transparent) {
                    "透明背板已开启：背景透出 3D 场景，半透明卡片按 alpha 合成"
                } else {
                    "打开“透明背板”后，可验证半透明控件与 3D 场景的合成"
                },
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
        }
    }

    private fun UiScope.buttonsCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("按钮与操作", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space12, runSpacing = MicaStyle.space12) {
                button(
                    id = "btn.primary",
                    label = "主要操作",
                    onClick = {
                        runtime.state.setNumber("clicks", runtime.state.number("clicks") + 1f)
                        runtime.invalidate()
                    },
                )
                button(
                    id = "btn.secondary",
                    label = "次要操作",
                    kind = ButtonKind.Secondary,
                    onClick = {
                        runtime.state.setNumber("clicks", runtime.state.number("clicks") + 1f)
                        runtime.invalidate()
                    },
                )
                button(
                    id = "btn.ghost",
                    label = "文字按钮",
                    kind = ButtonKind.Ghost,
                    onClick = {
                        runtime.state.setNumber("clicks", runtime.state.number("clicks") + 1f)
                        runtime.invalidate()
                    },
                )
                button(id = "btn.disabled", label = "不可用", enabled = false)
                iconButton("ic.plus", "＋") {
                    runtime.state.setNumber("clicks", runtime.state.number("clicks") + 1f)
                    runtime.invalidate()
                }
            }
            text(
                "点击次数：${runtime.state.number("clicks").toInt()}",
                fontSize = MicaStyle.fontSizeCaption,
            )
        }
    }

    private fun UiScope.inputsCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("输入控件", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            textField(
                id = "field.nickname",
                value = runtime.state.text("nickname"),
                placeholder = "输入昵称…",
                modifier = Modifier().fillMaxWidth(),
                onChange = {
                    runtime.state.setText("nickname", it)
                    runtime.invalidate()
                },
            )
            flowRow(spacing = MicaStyle.space16, runSpacing = MicaStyle.space8) {
                checkbox(
                    id = "opt.notify",
                    label = "接收通知",
                    checked = runtime.state.flag("notify", true),
                    onChange = {
                        runtime.state.setFlag("notify", it)
                        runtime.invalidate()
                    },
                )
                switch(
                    id = "opt.auto",
                    label = "自动适应",
                    checked = runtime.state.flag("auto", true),
                    onChange = {
                        runtime.state.setFlag("auto", it)
                        runtime.invalidate()
                    },
                )
            }
            val strength = runtime.state.number("strength", 0.6f)
            column(spacing = 2f) {
                text("界面强度 ${(strength * 100).toInt()}%", fontSize = MicaStyle.fontSizeCaption)
                slider(
                    id = "slider.strength",
                    value = strength,
                    modifier = Modifier().fillMaxWidth(),
                    onChange = {
                        runtime.state.setNumber("strength", it)
                        runtime.invalidate()
                    },
                )
            }
        }
    }

    private fun UiScope.indicatorsCard(runtime: UiRuntime) {
        card(modifier = Modifier().fillMaxWidth()) {
            text("指示与状态", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            flowRow(spacing = MicaStyle.space8, runSpacing = MicaStyle.space8) {
                badge("默认")
                badge("精选", tone = UiTone.Accent)
                badge("已连接", tone = UiTone.Success)
                badge("待处理", tone = UiTone.Warning)
                badge("错误", tone = UiTone.Danger)
            }
            val progressValue = (0.35f + runtime.state.number("strength", 0.6f) * 0.55f).coerceIn(0f, 1f)
            column(spacing = MicaStyle.space8) {
                text("同步进度 ${(progressValue * 100).toInt()}%", fontSize = MicaStyle.fontSizeCaption)
                progress(value = progressValue, modifier = Modifier().fillMaxWidth())
            }
            divider()
        }
    }

    private fun UiScope.listCard(runtime: UiRuntime) {
        val items = listOf(
            Triple("item.translate", "翻译字幕", "悬浮字幕与多语言行"),
            Triple("item.wheel", "语音轮盘", "八扇区快捷操作"),
            Triple("item.quick", "快捷面板", "常用开关与状态"),
        )
        card(modifier = Modifier().fillMaxWidth()) {
            text("列表", fontSize = MicaStyle.fontSizeTitle, weight = MicaStyle.weightSemiBold)
            column(spacing = MicaStyle.space8) {
                for ((id, title, subtitle) in items) {
                    val selected = runtime.state.text("list.selected", "item.translate") == id
                    listItem(
                        id = id,
                        title = title,
                        subtitle = subtitle,
                        trailing = if (selected) "已选中" else "查看",
                        selected = selected,
                        modifier = Modifier().fillMaxWidth(),
                        onClick = {
                            runtime.state.setText("list.selected", id)
                            runtime.invalidate()
                        },
                    )
                }
            }
        }
    }
}
