package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics

/**
 * 系统默认轮盘合成器（浅色云母，跟随系统主题）：玻璃圆盘 + 中心轮毂 + 方向槽位卡片 +
 * 悬停高亮/引导线与操作提示。只执行 DisplayList 指令，不含位图与硬编码主题色。
 */
object WheelCompositor {

    fun compose(manager: WheelManager, nowMs: Long): DisplayList {
        val colors = manager.theme.colors
        val dark = colors.isDark
        val out = ArrayList<DrawCommand>(192)
        val cx = WheelDefaults.CENTER
        val cy = WheelDefaults.CENTER
        val white = UiColor.opaque(0xFFFFFF)

        val slots = manager.currentSlots()
        val hovered = slots.firstOrNull { it.id == manager.hoveredSlotId && it.enabled }
        val parentTitle = manager.parentTitle()

        // 1) 玻璃圆盘底盘（云母半透明 + 细描边 + 投影）
        val diskFillTop = if (dark) colors.surface.withAlpha(0.90f) else white.withAlpha(0.86f)
        val diskFillBottom = if (dark) colors.surfaceAlt.withAlpha(0.88f) else colors.surfaceAlt.withAlpha(0.82f)
        val diskBorder = if (dark) colors.inkStrong.withAlpha(0.24f) else white.withAlpha(0.92f)
        val diskShadow = colors.shadow.withAlpha(colors.shadow.alpha.coerceAtLeast(if (dark) 0.42f else 0.30f))
        out += DrawCommand.RoundRect(
            x = cx - WheelDefaults.BACKDROP_RADIUS,
            y = cy - WheelDefaults.BACKDROP_RADIUS,
            width = WheelDefaults.BACKDROP_RADIUS * 2f,
            height = WheelDefaults.BACKDROP_RADIUS * 2f,
            radius = WheelDefaults.BACKDROP_RADIUS,
            fill = diskFillTop,
            fillGradientEnd = diskFillBottom,
            border = diskBorder,
            borderWidth = 1.4f,
            shadowColor = diskShadow,
            shadowBlur = 30f,
            shadowOffsetY = 10f,
        )

        // 2) 内圈参考环与扇区刻度（几何指令，不使用位图）
        val guideColor = colors.textPrimary.withAlpha(if (dark) 0.16f else 0.10f)
        out += DrawCommand.Circle(cx, cy, WheelDefaults.HUB_RADIUS + 14f, border = guideColor, borderWidth = 1.2f)
        out += DrawCommand.Circle(cx, cy, WheelDefaults.OUTER_RADIUS - 8f, border = guideColor.withAlpha(guideColor.alpha * 0.8f), borderWidth = 1f)
        for (sector in moe.lolosia.keelxr.api.WheelSector.entries) {
            val rad = (sector.centerAngleDeg + 22.5f) * kotlin.math.PI.toFloat() / 180f
            val inner = WheelDefaults.HUB_RADIUS + 18f
            val outer = WheelDefaults.OUTER_RADIUS - 12f
            val dx = kotlin.math.cos(rad)
            val dy = kotlin.math.sin(rad)
            out += DrawCommand.Line(
                cx + dx * inner,
                cy + dy * inner,
                cx + dx * outer,
                cy + dy * outer,
                guideColor.withAlpha(guideColor.alpha * 0.55f),
                1f,
            )
        }

        // 3) 悬停高亮引导线：从轮毂边缘指向槽位卡片
        if (hovered != null) {
            val dx = WheelGeometry.directionX(hovered)
            val dy = WheelGeometry.directionY(hovered)
            val startR = WheelDefaults.HUB_RADIUS + 6f
            val endR = WheelDefaults.SLOT_RADIUS - WheelDefaults.SLOT_WIDTH * 0.42f
            out += DrawCommand.Line(
                cx + dx * startR,
                cy + dy * startR,
                cx + dx * endR,
                cy + dy * endR,
                colors.accent.withAlpha(0.72f),
                3f,
            )
        }

        // 4) 槽位卡片
        for (slot in slots) {
            drawSlot(out, slot, hovered?.id == slot.id, dark, colors)
        }

        // 5) 中心轮毂：悬停标题 + 确认提示；空闲时显示「轮盘」
        val hubFill = if (dark) colors.surfaceAlt.withAlpha(0.94f) else white.withAlpha(0.94f)
        val hubBorder = colors.accent.withAlpha(if (hovered != null) 0.55f else 0.26f)
        out += DrawCommand.Circle(
            cx = cx,
            cy = cy,
            radius = WheelDefaults.HUB_RADIUS,
            fill = hubFill,
            border = hubBorder,
            borderWidth = if (hovered != null) 2f else 1.4f,
        )
        val primary = hovered?.title?.ifBlank { null } ?: parentTitle?.ifBlank { null } ?: "轮盘"
        val primaryMeasure = UiTextMetrics.measure(primary, WheelDefaults.HUB_TITLE_FONT, 600, 0f)
        out += DrawCommand.Text(
            x = cx - primaryMeasure.width / 2f,
            y = cy - WheelDefaults.HUB_RADIUS * 0.28f - primaryMeasure.height / 2f,
            text = primary,
            fontSize = WheelDefaults.HUB_TITLE_FONT,
            color = if (hovered != null) colors.accent else colors.textPrimary,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        val hint = when {
            hovered == null && parentTitle != null -> "子菜单 · X 返回"
            hovered == null -> "瞄准方向"
            !hovered.enabled -> "不可用"
            hovered.children.isNotEmpty() -> "松开 / X 进入子菜单"
            else -> "松开 / X 确认"
        }
        val hintMeasure = UiTextMetrics.measure(hint, WheelDefaults.HINT_FONT, 500, 0f)
        out += DrawCommand.Text(
            x = cx - hintMeasure.width / 2f,
            y = cy + WheelDefaults.HUB_RADIUS * 0.18f,
            text = hint,
            fontSize = WheelDefaults.HINT_FONT,
            color = hovered?.let { if (!it.enabled) colors.danger else colors.textSecondary }
                ?: colors.textSecondary,
            weight = 500,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        if (hovered != null && hovered.action.isNotBlank()) {
            val actionText = fitSingleLine(hovered.action, 9.5f, 500, WheelDefaults.HUB_RADIUS * 1.5f)
            val actionMeasure = UiTextMetrics.measure(actionText, 9.5f, 500, 0f)
            out += DrawCommand.Text(
                x = cx - actionMeasure.width / 2f,
                y = cy + WheelDefaults.HUB_RADIUS * 0.42f,
                text = actionText,
                fontSize = 9.5f,
                color = colors.textSecondary.withAlpha(0.78f),
                weight = 500,
                maxWidth = 0f,
                maxHeight = 0f,
            )
        }

        // 6) 底部提示
        val footer = if (parentTitle != null) {
            "X 或在空白处取消返回上一级 · 指向子项后松开或按 X"
        } else {
            "按住轮盘键展开 · 指向扇区后松开或按 X"
        }
        val footerMeasure = UiTextMetrics.measure(footer, WheelDefaults.HINT_FONT, 500, 0f)
        out += DrawCommand.Text(
            x = cx - footerMeasure.width / 2f,
            y = WheelDefaults.SURFACE_HEIGHT_DP - 22f,
            text = footer,
            fontSize = WheelDefaults.HINT_FONT,
            color = colors.textSecondary.withAlpha(0.72f),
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

    private fun drawSlot(
        out: MutableList<DrawCommand>,
        slot: WheelSlot,
        hovered: Boolean,
        dark: Boolean,
        colors: moe.lolosia.keelxr.ui.theme.VrcColorScheme,
    ) {
        val centerX = WheelGeometry.slotCenterX(slot)
        val centerY = WheelGeometry.slotCenterY(slot)
        val width = WheelDefaults.SLOT_WIDTH
        val height = WheelDefaults.SLOT_HEIGHT
        val white = UiColor.opaque(0xFFFFFF)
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
            radius = WheelDefaults.SLOT_CORNER,
            fill = fill,
            border = border,
            borderWidth = if (hovered) 1.6f else 1f,
            shadowColor = if (hovered) colors.accent.withAlpha(0.34f) else colors.shadow.withAlpha(colors.shadow.alpha * 0.7f),
            shadowBlur = if (hovered) 16f else 10f,
            shadowOffsetY = if (hovered) 6f else 4f,
        )
        val iconColor = when {
            hovered -> colors.onAccent
            !slot.enabled -> colors.textSecondary.withAlpha(0.45f)
            dark -> colors.accent.withAlpha(0.95f)
            else -> colors.accent
        }
        WheelIcons.draw(out, slot.iconId, centerX, centerY - 12f, iconColor, 24f)
        // 含子项的槽位在卡片右上角显示小折角标记（›）
        if (slot.children.isNotEmpty()) {
            val markerColor = if (hovered) colors.onAccent.withAlpha(0.9f) else colors.accent.withAlpha(0.85f)
            val mx = centerX + width / 2f - 12f
            val my = centerY - height / 2f + 8f
            out += DrawCommand.Line(mx - 2f, my - 2.5f, mx + 1.5f, my, markerColor, 1.4f)
            out += DrawCommand.Line(mx + 1.5f, my, mx - 2f, my + 2.5f, markerColor, 1.4f)
        }

        val title = fitSingleLine(slot.title.ifBlank { slot.action.ifBlank { slot.id } }, WheelDefaults.SLOT_TITLE_FONT, 600, width - 12f)
        val measured = UiTextMetrics.measure(title, WheelDefaults.SLOT_TITLE_FONT, 600, 0f)
        val textColor = when {
            hovered -> colors.onAccent
            !slot.enabled -> colors.textSecondary.withAlpha(0.55f)
            else -> colors.textPrimary
        }
        out += DrawCommand.Text(
            x = centerX - measured.width / 2f,
            y = centerY + 10f,
            text = title,
            fontSize = WheelDefaults.SLOT_TITLE_FONT,
            color = textColor,
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
        if (!slot.enabled) {
            val badge = "停用"
            val badgeMeasure = UiTextMetrics.measure(badge, 9f, 500, 0f)
            out += DrawCommand.Text(
                x = centerX + width / 2f - badgeMeasure.width - 6f,
                y = centerY - height / 2f + 5f,
                text = badge,
                fontSize = 9f,
                color = colors.textSecondary.withAlpha(0.8f),
                weight = 500,
                maxWidth = 0f,
                maxHeight = 0f,
            )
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
}
