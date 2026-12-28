package moe.lolosia.keelxr.ui.window

import kotlin.math.roundToInt
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 基准边框合成器：把拥有者内容 DisplayList（内容区局部坐标）与窗口卡片/标题/胶囊/DPI 竖条/
 * 缩放按钮/扩展工具栏/tooltip 合成为整张窗口表面（含透明外延操作区）的 DisplayList。
 *
 * 只读态只隐藏控件（卡片与内容区尺寸保持不变）；操作态才绘制边框控件与激活高亮。
 */
object WindowCompositor {

    fun compose(
        manager: WindowManager,
        entry: WindowEntry,
        content: DisplayList,
        nowMs: Long,
    ): DisplayList {
        val declarative = entry.declaration
        val theme = if (declarative.themeId.isNotBlank()) {
            VrcColorSchemePresets.byId(declarative.themeId)?.let { manager.theme.copy(colors = it) } ?: manager.theme
        } else {
            manager.theme
        }
        val colors = theme.colors
        val dark = colors.isDark
        val layout = entry.layout()
        val out = ArrayList<DrawCommand>(content.commands.size + 96)
        val operate = manager.operateMode
        val active = operate && manager.activeKey == entry.key

        val white = UiColor.opaque(0xFFFFFF)
        var cardFillTop: UiColor
        var cardFillBottom: UiColor
        val cardBorder: UiColor
        val cardShadow: UiColor
        val capsuleBg: UiColor
        val capsuleBorder: UiColor
        val capsuleShadow: UiColor
        val hoverBg: UiColor
        val pressedBg: UiColor
        val trackBg: UiColor

        if (declarative.background == moe.lolosia.keelxr.api.WindowBackground.TRANSPARENT) {
            cardFillTop = (if (dark) UiColor.opaque(0x1E2A3E) else white).withAlpha(0.08f)
            cardFillBottom = cardFillTop
            cardBorder = white.withAlpha(0.28f)
            cardShadow = UiColor.opaque(0x000000).withAlpha(0.36f)
            capsuleBg = colors.glassThickest
        } else if (dark) {
            cardFillTop = colors.surface.withAlpha(0.95f)
            cardFillBottom = colors.surfaceAlt.withAlpha(0.95f)
            cardBorder = colors.inkStrong.withAlpha(0.22f)
            cardShadow = colors.shadow.withAlpha(colors.shadow.alpha.coerceAtLeast(0.42f))
            capsuleBg = colors.glassThickest
        } else {
            cardFillTop = colors.surface.withAlpha(0.965f)
            cardFillBottom = colors.surfaceAlt.withAlpha(0.945f)
            cardBorder = white.withAlpha(0.72f)
            cardShadow = colors.shadow.withAlpha(colors.shadow.alpha.coerceAtLeast(0.34f))
            capsuleBg = colors.glassThickest
        }
        // 面板背景不透明度：只调卡片背景填充透明度，不改整体 Overlay 不透明度与控件
        declarative.backgroundOpacity?.let { opacity ->
            val alpha = opacity.coerceIn(0f, 1f)
            cardFillTop = cardFillTop.withAlpha(alpha)
            cardFillBottom = cardFillBottom.withAlpha(alpha)
        }
        capsuleBorder = if (dark) colors.inkStrong.withAlpha(0.22f) else white.withAlpha(0.85f)
        capsuleShadow = colors.shadow.withAlpha(colors.shadow.alpha.coerceAtLeast(0.28f))
        hoverBg = colors.accent.withAlpha(if (dark) 0.18f else 0.10f)
        pressedBg = colors.accent.withAlpha(if (dark) 0.26f else 0.18f)
        trackBg = colors.textPrimary.withAlpha(if (dark) 0.20f else 0.12f)
        val activeBorder = colors.accent.mix(cardBorder, 0.55f).withAlpha(0.9f)

        // 1) 窗口卡片本体（云母渐变 + 边框 + 投影；激活态强调色描边与细光晕）
        out += DrawCommand.RoundRect(
            x = layout.card.x,
            y = layout.card.y,
            width = layout.card.width,
            height = layout.card.height,
            radius = WindowChromeMetrics.cardRadius,
            fill = cardFillTop,
            fillGradientEnd = cardFillBottom,
            border = if (active) activeBorder else cardBorder,
            borderWidth = if (active) 1.6f else 1f,
            shadowColor = cardShadow,
            shadowBlur = 26f,
            shadowOffsetY = 14f,
        )
        if (active) {
            out += DrawCommand.RoundRect(
                x = layout.card.x - 1f,
                y = layout.card.y - 1f,
                width = layout.card.width + 2f,
                height = layout.card.height + 2f,
                radius = WindowChromeMetrics.cardRadius + 1f,
                border = colors.accent.withAlpha(0.20f),
                borderWidth = 2.5f,
            )
        }

        // 2) 标题（居中，单行省略；只读态是否显示由设置决定）
        val showTitle = entry.title.isNotBlank() && (operate || manager.showTitleInReadOnly)
        if (showTitle) {
            val titleFont = 13.5f
            val titleText = fitSingleLine(entry.title, titleFont, 600, layout.card.width - 28f)
            val measured = UiTextMetrics.measure(titleText, titleFont, 600, 0f)
            val titleColor = colors.textPrimary.withAlpha(if (operate) 0.95f else 0.72f)
            out += DrawCommand.Text(
                x = layout.card.centerX - measured.width / 2f,
                y = layout.title.centerY - measured.height / 2f,
                text = titleText,
                fontSize = titleFont,
                color = titleColor,
                weight = 600,
                maxWidth = 0f,
                maxHeight = 0f,
            )
        }

        // 3) 内容区：裁剪到卡片内容矩形，按内容区原点平移
        out += DrawCommand.PushClip(
            x = layout.content.x,
            y = layout.content.y,
            width = layout.content.width,
            height = layout.content.height,
            radius = 0f,
        )
        appendTranslated(out, content.commands, layout.content.x, layout.content.y)
        out += DrawCommand.PopClip

        // 4) 基准边框控件（仅操作模式且 frame=BASELINE）
        if (operate && declarative.frame == moe.lolosia.keelxr.api.WindowFrame.BASELINE) {
            if (!entry.locked) {
                drawDpiColumn(out, layout, entry, colors, dark, trackBg, nowMs)
                drawResizeButton(out, layout, entry, colors, dark, capsuleBg, capsuleBorder, capsuleShadow, nowMs)
            }
            if (entry.expandedToolbar) {
                drawCapsuleBackground(out, layout.extCapsule, capsuleBg, capsuleBorder, capsuleShadow)
                drawCapsuleButton(out, layout, entry, WindowChromeButton.SETTINGS, layout.settingsButton, colors, dark, hoverBg, pressedBg)
                drawCapsuleButton(out, layout, entry, WindowChromeButton.PLACEMENT, layout.placementButton, colors, dark, hoverBg, pressedBg)
                drawCapsuleButton(out, layout, entry, WindowChromeButton.AXES, layout.axesButton, colors, dark, hoverBg, pressedBg)
            }
            drawCapsuleBackground(out, layout.capsule, capsuleBg, capsuleBorder, capsuleShadow)
            drawCapsuleButton(out, layout, entry, WindowChromeButton.LOCK, layout.lockButton, colors, dark, hoverBg, pressedBg)
            drawCapsuleButton(out, layout, entry, WindowChromeButton.MOVE, layout.moveButton, colors, dark, hoverBg, pressedBg)
            drawCapsuleButton(out, layout, entry, WindowChromeButton.CLOSE, layout.closeButton, colors, dark, hoverBg, pressedBg)

            // DPI 拖拽数值气泡
            val drag = entry.drag
            if (drag is WindowDrag.Dpi) {
                drawDpiBubble(out, layout, entry, drag)
            }
            // tooltip
            val tip = entry.tooltipText
            val tipButton = entry.tooltipButton
            if (tip != null && tipButton != null) {
                drawTooltip(out, layout, layout.buttonRect(tipButton), tip)
            }
        }

        // 5) 设置对话框（模态覆盖内容区；操作态下由设置按钮打开）
        if (operate && entry.settingsOpen && declarative.frame == moe.lolosia.keelxr.api.WindowFrame.BASELINE) {
            WindowSettingsCompositor.append(out, manager, entry, colors)
        }

        return DisplayList(
            width = layout.surfaceWidth,
            height = layout.surfaceHeight,
            backgroundColor = UiColor.Transparent,
            commands = out,
            images = content.images,
        )
    }

    private fun drawCapsuleBackground(
        out: MutableList<DrawCommand>,
        rect: WindowRect,
        bg: UiColor,
        border: UiColor,
        shadow: UiColor,
    ) {
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = WindowChromeMetrics.capsuleRadius,
            fill = bg,
            border = border,
            borderWidth = 1f,
            shadowColor = shadow,
            shadowBlur = 14f,
            shadowOffsetY = 5f,
        )
    }

    private fun drawCapsuleButton(
        out: MutableList<DrawCommand>,
        layout: WindowLayout,
        entry: WindowEntry,
        button: WindowChromeButton,
        rect: WindowRect,
        colors: VrcColorScheme,
        dark: Boolean,
        hoverBg: UiColor,
        pressedBg: UiColor,
    ) {
        val enabled = entry.isButtonEnabled(button)
        val active = entry.isButtonActive(button)
        val hovered = entry.hoveredButton == button && enabled
        val pressed = entry.pressedButton == button && enabled
        val alpha = if (enabled) 1f else WindowChromeMetrics.disabledAlpha
        val wide = button == WindowChromeButton.MOVE
        val cx = rect.centerX
        val cy = rect.centerY

        if (wide) {
            val baseFill = colors.accent.withAlpha((if (dark) 0.09f else 0.07f) * alpha)
            val baseBorder = colors.accent.withAlpha((if (dark) 0.22f else 0.18f) * alpha)
            val fill = when {
                pressed -> pressedBg
                hovered -> hoverBg
                else -> baseFill
            }
            out += DrawCommand.RoundRect(
                x = rect.x,
                y = rect.y,
                width = rect.width,
                height = rect.height,
                radius = 15f,
                fill = fill,
                border = baseBorder,
                borderWidth = 1f,
            )
        } else {
            val fill = when {
                active -> colors.accentSoft.withAlpha(if (dark) 0.9f else 0.95f)
                pressed -> pressedBg
                hovered -> hoverBg
                else -> UiColor.Transparent
            }
            if (fill.alpha > 0.001f) {
                out += DrawCommand.Circle(cx, cy, WindowChromeMetrics.buttonSize / 2f, fill = fill)
            }
        }

        val iconColor = when {
            active -> colors.accent.withAlpha(alpha)
            else -> colors.textPrimary.withAlpha(alpha)
        }
        WindowChromeIcons.drawButtonIcon(
            out = out,
            button = button,
            cx = cx,
            cy = cy,
            color = iconColor,
            locked = entry.locked,
            placementFollow = entry.placement == moe.lolosia.keelxr.api.WindowPlacementMode.FOLLOW_HEAD,
            size = 16f,
        )
    }

    private fun drawDpiColumn(
        out: MutableList<DrawCommand>,
        layout: WindowLayout,
        entry: WindowEntry,
        colors: VrcColorScheme,
        dark: Boolean,
        trackBg: UiColor,
        nowMs: Long,
    ) {
        val opacity = if (entry.isAdjusterLit(nowMs)) 1f else WindowChromeMetrics.adjusterIdleAlpha
        val track = layout.dpiTrack
        out += DrawCommand.RoundRect(
            x = track.centerX - 2f,
            y = track.y + 2f,
            width = 4f,
            height = track.height - 4f,
            radius = 2f,
            fill = fade(trackBg, opacity),
        )
        val ratio = ((entry.dpi - WindowChromeMetrics.dpiMin) /
            (WindowChromeMetrics.dpiMax - WindowChromeMetrics.dpiMin)).coerceIn(0f, 1f)
        val thumbY = track.bottom - 2f - ratio * (track.height - 4f)
        val thumbFill = if (dark) UiColor.opaque(0xE6ECF7).withAlpha(opacity) else UiColor.opaque(0xFFFFFF).withAlpha(opacity)
        out += DrawCommand.Circle(
            cx = track.centerX,
            cy = thumbY,
            radius = 7f,
            fill = thumbFill,
            border = colors.accent.withAlpha(opacity),
            borderWidth = 2f,
        )
        val label = formatDpi(entry.dpi)
        val measured = UiTextMetrics.measure(label, 9f, 500, 0f)
        out += DrawCommand.Text(
            x = layout.dpiColumn.centerX - measured.width / 2f,
            y = track.y - 15f,
            text = label,
            fontSize = 9f,
            color = colors.textSecondary.withAlpha(opacity),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun drawResizeButton(
        out: MutableList<DrawCommand>,
        layout: WindowLayout,
        entry: WindowEntry,
        colors: VrcColorScheme,
        dark: Boolean,
        capsuleBg: UiColor,
        capsuleBorder: UiColor,
        capsuleShadow: UiColor,
        nowMs: Long,
    ) {
        val opacity = if (entry.isAdjusterLit(nowMs)) 1f else WindowChromeMetrics.adjusterIdleAlpha
        val rect = layout.resizeButton
        out += DrawCommand.RoundRect(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            radius = WindowChromeMetrics.resizeRadius,
            fill = fade(capsuleBg, opacity),
            border = fade(capsuleBorder, opacity),
            borderWidth = 1f,
            shadowColor = fade(capsuleShadow, opacity * 0.8f),
            shadowBlur = 10f,
            shadowOffsetY = 3f,
        )
        WindowChromeIcons.drawResize(out, rect.x, rect.y, rect.width, colors.textPrimary.withAlpha(opacity))
    }

    private fun drawDpiBubble(
        out: MutableList<DrawCommand>,
        layout: WindowLayout,
        entry: WindowEntry,
        drag: WindowDrag.Dpi,
    ) {
        val text = "DPI ${formatDpi(entry.dpi)}"
        val font = 11f
        val measured = UiTextMetrics.measure(text, font, 500, 0f)
        val w = measured.width + 18f
        val h = 24f
        val ratio = ((entry.dpi - WindowChromeMetrics.dpiMin) /
            (WindowChromeMetrics.dpiMax - WindowChromeMetrics.dpiMin)).coerceIn(0f, 1f)
        val thumbY = drag.track.bottom - 2f - ratio * (drag.track.height - 4f)
        val x = (drag.track.x - w - 8f).coerceAtLeast(layout.card.x + 4f)
        val y = (thumbY - h / 2f).coerceIn(layout.card.y + 4f, layout.card.bottom - h - 4f)
        out += DrawCommand.RoundRect(
            x = x,
            y = y,
            width = w,
            height = h,
            radius = 7f,
            fill = UiColor.opaque(0x0E1626).withAlpha(0.92f),
            border = UiColor.opaque(0x8CB0EA).withAlpha(0.22f),
            borderWidth = 1f,
        )
        out += DrawCommand.Text(
            x = x + 9f,
            y = y + (h - measured.height) / 2f,
            text = text,
            fontSize = font,
            color = UiColor.opaque(0xF2F7FF),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun drawTooltip(
        out: MutableList<DrawCommand>,
        layout: WindowLayout,
        anchor: WindowRect,
        text: String,
    ) {
        val font = 11.5f
        val measured = UiTextMetrics.measure(text, font, 500, 0f)
        val w = measured.width + 20f
        val h = 26f
        val x = (anchor.centerX - w / 2f).coerceIn(4f, (layout.surfaceWidth - w - 4f).coerceAtLeast(4f))
        var y = anchor.y - WindowChromeMetrics.tooltipGap - h
        if (y < 4f) y = anchor.bottom + WindowChromeMetrics.tooltipGap
        out += DrawCommand.RoundRect(
            x = x,
            y = y,
            width = w,
            height = h,
            radius = 8f,
            fill = UiColor.opaque(0x0E1624).withAlpha(0.94f),
            border = UiColor.opaque(0x8CB0EA).withAlpha(0.24f),
            borderWidth = 1f,
            shadowColor = UiColor.opaque(0x000000).withAlpha(0.38f),
            shadowBlur = 14f,
            shadowOffsetY = 6f,
        )
        out += DrawCommand.Text(
            x = x + 10f,
            y = y + (h - measured.height) / 2f,
            text = text,
            fontSize = font,
            color = UiColor.opaque(0xF2F7FF),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun appendTranslated(out: MutableList<DrawCommand>, commands: List<DrawCommand>, dx: Float, dy: Float) {
        for (command in commands) {
            when (command) {
                is DrawCommand.RoundRect -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Text -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Line -> out += command.copy(x1 = command.x1 + dx, y1 = command.y1 + dy, x2 = command.x2 + dx, y2 = command.y2 + dy)
                is DrawCommand.Circle -> out += command.copy(cx = command.cx + dx, cy = command.cy + dy)
                is DrawCommand.PushClip -> out += command.copy(x = command.x + dx, y = command.y + dy)
                is DrawCommand.Image -> out += command.copy(x = command.x + dx, y = command.y + dy)
                DrawCommand.PopClip -> out += DrawCommand.PopClip
            }
        }
    }

    private fun fitSingleLine(text: String, fontSize: Float, weight: Int, maxWidth: Float): String {
        val single = text.replace('\n', ' ')
        if (maxWidth <= 0f) return single
        if (UiTextMetrics.measure(single, fontSize, weight, 0f).width <= maxWidth) return single
        val ellipsis = "…"
        var end = single.length
        while (end > 0) {
            val candidate = single.substring(0, end) + ellipsis
            if (UiTextMetrics.measure(candidate, fontSize, weight, 0f).width <= maxWidth) return candidate
            end -= 1
        }
        return ellipsis
    }

    private fun fade(color: UiColor, opacity: Float): UiColor =
        color.withAlpha((color.alpha * opacity.coerceIn(0f, 1f)).coerceIn(0f, 1f))

    private fun formatDpi(dpi: Float): String {
        val hundredths = (dpi * 100f).roundToInt().coerceAtLeast(0)
        val whole = hundredths / 100
        val frac = (hundredths % 100).toString().padStart(2, '0')
        return "$whole.$frac"
    }
}
