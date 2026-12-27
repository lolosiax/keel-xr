package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics

/**
 * 系统默认轮盘合成器（浅色云母，跟随系统主题）：采用 vrc-panel 双层盘面布局（8 主扇区 + 16 外层子项），
 * 视觉保持 keel-xr 的玻璃圆盘、白色圆角卡片、中心轮毂与指针光标。
 */
object WheelCompositor {

    fun compose(manager: WheelManager, nowMs: Long): DisplayList {
        val colors = manager.theme.colors
        val dark = colors.isDark
        val out = ArrayList<DrawCommand>(320)
        val cx = WheelDefaults.CENTER
        val cy = WheelDefaults.CENTER
        val white = UiColor.opaque(0xFFFFFF)

        val roots = manager.rootSlots()
        val outerParent = manager.activeOuterParent()
        val outer = manager.outerSlots()
        val hoveredRoot = manager.rootHoveredSlot
        val hoveredOuter = manager.outerHoveredSlot

        // 1) 玻璃底盘：有外层子项时显示大圆盘，否则只显示内盘
        if (outerParent != null) {
            drawDisk(out, cx, cy, WheelDefaults.BACKDROP_RADIUS, dark, colors, white)
            drawDisk(out, cx, cy, WheelDefaults.INNER_PLATE_RADIUS, dark, colors, white)
        } else {
            drawDisk(out, cx, cy, WheelDefaults.INNER_PLATE_RADIUS, dark, colors, white)
        }

        // 2) 参考环与刻度
        val guideColor = colors.textPrimary.withAlpha(if (dark) 0.16f else 0.10f)
        out += DrawCommand.Circle(cx, cy, WheelDefaults.HUB_RADIUS + 10f, border = guideColor, borderWidth = 1.4f)
        out += DrawCommand.Circle(
            cx,
            cy,
            WheelDefaults.SLOT_RADIUS + WheelDefaults.ROOT_CARD_HEIGHT * 0.5f + 10f,
            border = guideColor.withAlpha(guideColor.alpha * 0.8f),
            borderWidth = 1.2f,
        )
        if (outerParent != null) {
            out += DrawCommand.Circle(
                cx,
                cy,
                WheelDefaults.OUTER_RADIUS - WheelDefaults.OUTER_CARD_HEIGHT * 0.42f,
                border = guideColor.withAlpha(guideColor.alpha * 0.9f),
                borderWidth = 1.2f,
            )
            out += DrawCommand.Circle(
                cx,
                cy,
                WheelDefaults.OUTER_RADIUS + WheelDefaults.OUTER_CARD_HEIGHT * 0.45f,
                border = guideColor.withAlpha(guideColor.alpha * 0.7f),
                borderWidth = 1.2f,
            )
        }
        for (i in 0 until 8) {
            val rad = (i * 45f) * kotlin.math.PI.toFloat() / 180f
            val dx = kotlin.math.cos(rad)
            val dy = -kotlin.math.sin(rad)
            val inner = WheelDefaults.HUB_RADIUS + 14f
            val outerEnd = if (outerParent != null) WheelDefaults.BACKDROP_RADIUS - 18f else WheelDefaults.INNER_PLATE_RADIUS - 12f
            out += DrawCommand.Line(
                cx + dx * inner,
                cy + dy * inner,
                cx + dx * outerEnd,
                cy + dy * outerEnd,
                guideColor.withAlpha(guideColor.alpha * 0.45f),
                1f,
            )
        }
        if (outerParent != null) {
            for (i in 0 until 16) {
                val rad = (i * 22.5f) * kotlin.math.PI.toFloat() / 180f
                val dx = kotlin.math.cos(rad)
                val dy = -kotlin.math.sin(rad)
                val inner = WheelDefaults.OUTER_RADIUS - WheelDefaults.OUTER_CARD_HEIGHT * 0.55f
                val outerEnd = WheelDefaults.OUTER_RADIUS + WheelDefaults.OUTER_CARD_HEIGHT * 0.55f
                out += DrawCommand.Line(
                    cx + dx * inner,
                    cy + dy * inner,
                    cx + dx * outerEnd,
                    cy + dy * outerEnd,
                    guideColor.withAlpha(guideColor.alpha * 0.4f),
                    1f,
                )
            }
        }

        // 3) 外层子项卡片（带子项的根槽位悬停或滑入外层时常驻）
        if (outerParent != null) {
            for ((index, slot) in outer) {
                val sx = WheelGeometry.outerCenterX(index)
                val sy = WheelGeometry.outerCenterY(index)
                drawCard(
                    out = out,
                    slot = slot,
                    centerX = sx,
                    centerY = sy,
                    width = WheelDefaults.OUTER_CARD_WIDTH,
                    height = WheelDefaults.OUTER_CARD_HEIGHT,
                    corner = WheelDefaults.OUTER_CARD_CORNER,
                    hovered = hoveredOuter?.id == slot.id,
                    fontSize = WheelDefaults.OUTER_TITLE_FONT,
                    iconSize = 18f,
                    dark = dark,
                    colors = colors,
                    white = white,
                )
            }
        }

        // 4) 内层 8 主扇区卡片
        for (slot in roots) {
            drawCard(
                out = out,
                slot = slot,
                centerX = WheelGeometry.slotCenterX(slot),
                centerY = WheelGeometry.slotCenterY(slot),
                width = WheelDefaults.ROOT_CARD_WIDTH,
                height = WheelDefaults.ROOT_CARD_HEIGHT,
                corner = WheelDefaults.ROOT_CARD_CORNER,
                hovered = hoveredRoot?.id == slot.id,
                fontSize = WheelDefaults.SLOT_TITLE_FONT,
                iconSize = 22f,
                dark = dark,
                colors = colors,
                white = white,
            )
        }

        // 5) 指针光标：槽位之上、轮毂之下
        if (manager.pointerPresent) {
            val px = manager.pointerNormX * WheelDefaults.SURFACE_WIDTH_DP
            val py = manager.pointerNormY * WheelDefaults.SURFACE_HEIGHT_DP
            out += DrawCommand.Circle(
                cx = px,
                cy = py,
                radius = 14f,
                fill = white.withAlpha(0.96f),
                border = colors.accent,
                borderWidth = 3f,
            )
            out += DrawCommand.Circle(cx = px, cy = py, radius = 4.5f, fill = colors.accent)
        }

        // 6) 中心轮毂
        val hubFill = if (dark) colors.surfaceAlt.withAlpha(0.94f) else white.withAlpha(0.94f)
        val hubBorder = colors.accent.withAlpha(if (hoveredOuter != null || hoveredRoot != null) 0.6f else 0.28f)
        out += DrawCommand.Circle(
            cx = cx,
            cy = cy,
            radius = WheelDefaults.HUB_RADIUS,
            fill = hubFill,
            border = hubBorder,
            borderWidth = if (hoveredOuter != null || hoveredRoot != null) 2.2f else 1.4f,
        )
        val primary = hoveredOuter?.title?.ifBlank { null }
            ?: hoveredRoot?.title?.ifBlank { null }
            ?: outerParent?.title?.ifBlank { null }
            ?: "轮盘"
        val primaryMeasure = UiTextMetrics.measure(primary, WheelDefaults.HUB_TITLE_FONT, 600, 0f)
        out += DrawCommand.Text(
            x = cx - primaryMeasure.width / 2f,
            y = cy - WheelDefaults.HUB_RADIUS * 0.26f - primaryMeasure.height / 2f,
            text = primary,
            fontSize = WheelDefaults.HUB_TITLE_FONT,
            color = if (hoveredOuter != null || hoveredRoot != null) colors.accent else colors.textPrimary,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val hint = when {
            hoveredOuter != null -> "松开 / X 确认"
            hoveredRoot?.children?.isNotEmpty() == true -> "向外滑动展开子项"
            hoveredRoot != null -> "松开 / X 确认"
            outerParent != null -> "选择外层子项"
            else -> "移动手柄选择"
        }
        val hintMeasure = UiTextMetrics.measure(hint, WheelDefaults.HINT_FONT, 500, 0f)
        out += DrawCommand.Text(
            x = cx - hintMeasure.width / 2f,
            y = cy + WheelDefaults.HUB_RADIUS * 0.18f,
            text = hint,
            fontSize = WheelDefaults.HINT_FONT,
            color = colors.textSecondary,
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )

        // 7) 底部操作提示
        val footer = "按住 X 展开 · 移动手柄选择 · 松开确认"
        val footerMeasure = UiTextMetrics.measure(footer, 10.5f, 500, 0f)
        out += DrawCommand.Text(
            x = cx - footerMeasure.width / 2f,
            y = WheelDefaults.SURFACE_HEIGHT_DP - 22f,
            text = footer,
            fontSize = 10.5f,
            color = colors.textSecondary.withAlpha(0.78f),
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )

        return DisplayList(
            width = WheelDefaults.SURFACE_WIDTH_DP,
            height = WheelDefaults.SURFACE_HEIGHT_DP,
            backgroundColor = UiColor.Transparent,
            commands = out,
        )
    }

    private fun drawDisk(
        out: MutableList<DrawCommand>,
        cx: Float,
        cy: Float,
        radius: Float,
        dark: Boolean,
        colors: moe.lolosia.keelxr.ui.theme.VrcColorScheme,
        white: UiColor,
    ) {
        val top = if (dark) colors.surface.withAlpha(0.90f) else white.withAlpha(0.86f)
        val bottom = if (dark) colors.surfaceAlt.withAlpha(0.88f) else colors.surfaceAlt.withAlpha(0.82f)
        val border = if (dark) colors.inkStrong.withAlpha(0.24f) else white.withAlpha(0.92f)
        val shadow = colors.shadow.withAlpha(colors.shadow.alpha.coerceAtLeast(if (dark) 0.42f else 0.30f))
        out += DrawCommand.RoundRect(
            x = cx - radius,
            y = cy - radius,
            width = radius * 2f,
            height = radius * 2f,
            radius = radius,
            fill = top,
            fillGradientEnd = bottom,
            border = border,
            borderWidth = 1.6f,
            shadowColor = shadow,
            shadowBlur = 30f,
            shadowOffsetY = 10f,
        )
    }

    private fun drawCard(
        out: MutableList<DrawCommand>,
        slot: WheelSlot,
        centerX: Float,
        centerY: Float,
        width: Float,
        height: Float,
        corner: Float,
        hovered: Boolean,
        fontSize: Float,
        iconSize: Float,
        dark: Boolean,
        colors: moe.lolosia.keelxr.ui.theme.VrcColorScheme,
        white: UiColor,
    ) {
        val fill = when {
            hovered -> colors.accent
            !slot.enabled -> colors.surface.withAlpha(if (dark) 0.55f else 0.62f)
            dark -> colors.surfaceAlt.withAlpha(0.92f)
            else -> white.withAlpha(0.94f)
        }
        val border = when {
            hovered -> white.withAlpha(0.92f)
            !slot.enabled -> colors.textSecondary.withAlpha(0.18f)
            else -> colors.accent.withAlpha(if (dark) 0.30f else 0.22f)
        }
        out += DrawCommand.RoundRect(
            x = centerX - width / 2f,
            y = centerY - height / 2f,
            width = width,
            height = height,
            radius = corner,
            fill = fill,
            border = border,
            borderWidth = if (hovered) 1.8f else 1.1f,
            shadowColor = if (hovered) colors.accent.withAlpha(0.32f) else colors.shadow.withAlpha(colors.shadow.alpha * 0.7f),
            shadowBlur = if (hovered) 16f else 10f,
            shadowOffsetY = if (hovered) 6f else 4f,
        )
        val iconColor = when {
            hovered -> colors.onAccent
            !slot.enabled -> colors.textSecondary.withAlpha(0.45f)
            dark -> colors.accent.withAlpha(0.95f)
            else -> colors.accent
        }
        val iconX = centerX - width / 2f + iconSize * 0.72f + 4f
        WheelIcons.draw(out, slot.iconId, iconX, centerY, iconColor, iconSize)
        val textColor = when {
            hovered -> colors.onAccent
            !slot.enabled -> colors.textSecondary.withAlpha(0.55f)
            else -> colors.textPrimary
        }
        val textLeft = iconX + iconSize * 0.6f + 6f
        val maxTextWidth = width - (textLeft - (centerX - width / 2f)) - 10f
        val title = fitSingleLine(
            slot.title.ifBlank { slot.action.ifBlank { slot.id } },
            fontSize,
            600,
            maxTextWidth,
        )
        val measured = UiTextMetrics.measure(title, fontSize, 600, 0f)
        out += DrawCommand.Text(
            x = textLeft,
            y = centerY - measured.height / 2f,
            text = title,
            fontSize = fontSize,
            color = textColor,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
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
}
