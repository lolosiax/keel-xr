package moe.lolosia.keelxr.ui.window

import kotlin.math.roundToInt
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets

/**
 * 设置对话框布局（设计文档 §6.7）：380×约 440dp 居中卡片，两列网格。
 * 显示 / 跟随 / 变换 / 尺寸与密度 / 分辨率分档 + 重置与关闭；锁定位置或能力关闭时字段禁用。
 */
data class WindowSettingsLayout(
    val dialog: WindowRect,
    val title: WindowRect,
    val closeRect: WindowRect,
    val sections: List<Section>,
    val items: List<WindowSettingsItem>,
) {
    data class Section(val label: String, val y: Float)

    fun item(id: WindowSettingsId): WindowSettingsItem? = items.firstOrNull { it.id == id }

    /**
     * 命中控件：右上角关闭按钮优先；步进器区分 -（part=1）与 +（part=2），其余控件 part=0。
     * 禁用控件不可命中（点击无效）。
     */
    fun hit(x: Float, y: Float): Pair<WindowSettingsId, Int>? {
        if (closeRect.contains(x, y)) return WindowSettingsId.CLOSE to 0
        if (!dialog.contains(x, y)) return null
        for (item in items) {
            if (!item.enabled) continue
            if (item.style == WindowSettingsStyle.STEPPER) {
                if (item.minusRect?.contains(x, y) == true) return item.id to 1
                if (item.plusRect?.contains(x, y) == true) return item.id to 2
            } else if (item.rect.contains(x, y)) {
                return item.id to 0
            }
        }
        return null
    }

    companion object {
        const val ROW_HEIGHT = 26f
        const val ROW_GAP = 3f
        const val HEADER_HEIGHT = 14f
        const val TITLE_HEIGHT = 34f
        const val PADDING = 12f
        const val CELL_GAP = 8f
        const val SECTION_GAP = 6f

        fun compute(entry: WindowEntry, manager: WindowManager): WindowSettingsLayout {
            val card = entry.layout().card
            val dialogW = 380f.coerceAtMost((card.width - 24f).coerceAtLeast(320f))
            val rowCounts = listOf(2, 1, 3, 3, 2, 2)
            var total = TITLE_HEIGHT + 4f
            for (rows in rowCounts) {
                total += HEADER_HEIGHT + rows * ROW_HEIGHT + (rows - 1) * ROW_GAP + SECTION_GAP
            }
            total += 30f + 10f
            val dialogH = total
            val dialogX = card.centerX - dialogW / 2f
            val dialogY = (card.centerY - dialogH / 2f).coerceAtLeast(card.y + 6f)
            val dialog = WindowRect(dialogX, dialogY, dialogW, dialogH)
            val title = WindowRect(dialog.x, dialog.y, dialog.width, TITLE_HEIGHT)
            val closeRect = WindowRect(dialog.right - 32f, dialog.y + 6f, 22f, 22f)
            val cellW = (dialog.width - PADDING * 2f - CELL_GAP) / 2f
            val leftX = dialog.x + PADDING
            val rightX = leftX + cellW + CELL_GAP

            val locked = entry.locked
            val caps = entry.capabilities
            val pose = entry.pose
            val world = pose.toWorldTransform()
            val follow = entry.follow
            val placementFollow = entry.placement == WindowPlacementMode.FOLLOW_HEAD

            val items = ArrayList<WindowSettingsItem>(20)
            val sections = ArrayList<Section>()
            var y = dialog.y + TITLE_HEIGHT + 4f

            fun header(label: String) {
                sections += Section(label, y)
                y += HEADER_HEIGHT
            }

            fun toggleRow(
                leftId: WindowSettingsId,
                leftLabel: String,
                leftActive: Boolean,
                leftEnabled: Boolean,
                rightId: WindowSettingsId? = null,
                rightLabel: String = "",
                rightActive: Boolean = false,
                rightEnabled: Boolean = true,
            ) {
                items += WindowSettingsItem(
                    id = leftId,
                    style = WindowSettingsStyle.TOGGLE,
                    label = leftLabel,
                    value = if (leftActive) "开" else "关",
                    rect = WindowRect(leftX, y, cellW, ROW_HEIGHT),
                    active = leftActive,
                    enabled = leftEnabled,
                )
                if (rightId != null) {
                    items += WindowSettingsItem(
                        id = rightId,
                        style = WindowSettingsStyle.TOGGLE,
                        label = rightLabel,
                        value = if (rightActive) "开" else "关",
                        rect = WindowRect(rightX, y, cellW, ROW_HEIGHT),
                        active = rightActive,
                        enabled = rightEnabled,
                    )
                }
                y += ROW_HEIGHT + ROW_GAP
            }

            fun stepperItem(
                id: WindowSettingsId,
                label: String,
                value: String,
                x: Float,
                enabled: Boolean,
            ): WindowSettingsItem {
                val plus = WindowRect(x + cellW - 4f - 20f, y + 2f, 20f, 22f)
                val minus = WindowRect(plus.x - 2f - 20f, y + 2f, 20f, 22f)
                return WindowSettingsItem(
                    id = id,
                    style = WindowSettingsStyle.STEPPER,
                    label = label,
                    value = value,
                    rect = WindowRect(x, y, cellW, ROW_HEIGHT),
                    minusRect = minus,
                    plusRect = plus,
                    enabled = enabled,
                )
            }

            fun stepperRow(
                leftId: WindowSettingsId,
                leftLabel: String,
                leftValue: String,
                leftEnabled: Boolean,
                rightId: WindowSettingsId? = null,
                rightLabel: String = "",
                rightValue: String = "",
                rightEnabled: Boolean = true,
            ) {
                items += stepperItem(leftId, leftLabel, leftValue, leftX, leftEnabled)
                if (rightId != null) {
                    items += stepperItem(rightId, rightLabel, rightValue, rightX, rightEnabled)
                }
                y += ROW_HEIGHT + ROW_GAP
            }

            // 显示
            header("显示")
            toggleRow(
                WindowSettingsId.SHOW_TITLE,
                "只读态显示标题",
                manager.showTitleInReadOnly,
                leftEnabled = true,
                rightId = WindowSettingsId.AUTO_EXPAND,
                rightLabel = "自动展开工具栏",
                rightActive = manager.autoExpandToolbar,
            )
            stepperRow(
                WindowSettingsId.OPACITY,
                "不透明度",
                fixed(entry.opacity, 2),
                leftEnabled = true,
            )

            // 主题
            header("主题")
            run {
                val windowThemeId = entry.declaration.themeId
                items += WindowSettingsItem(
                    id = WindowSettingsId.SYSTEM_THEME,
                    style = WindowSettingsStyle.CYCLE,
                    label = "系统主题",
                    value = manager.systemThemeLabel(),
                    rect = WindowRect(leftX, y, cellW, ROW_HEIGHT),
                    enabled = true,
                )
                items += WindowSettingsItem(
                    id = WindowSettingsId.WINDOW_THEME,
                    style = WindowSettingsStyle.CYCLE,
                    label = "本窗口主题",
                    value = if (windowThemeId.isBlank()) "自动" else {
                        VrcColorSchemePresets.byId(windowThemeId)?.displayName ?: windowThemeId
                    },
                    rect = WindowRect(rightX, y, cellW, ROW_HEIGHT),
                    enabled = true,
                )
                y += ROW_HEIGHT + ROW_GAP
            }

            // 跟随
            header("跟随")
            toggleRow(
                WindowSettingsId.PLACEMENT,
                "跟随视线",
                placementFollow,
                leftEnabled = !locked,
                rightId = WindowSettingsId.KEEP_HORIZON,
                rightLabel = "保持水平",
                rightActive = follow.keepHorizon,
                rightEnabled = !locked,
            )
            items += WindowSettingsItem(
                id = WindowSettingsId.CURVED,
                style = WindowSettingsStyle.TOGGLE,
                label = "弧面贴合",
                value = if (follow.curvedSurface) "开" else "关",
                rect = WindowRect(leftX, y, cellW, ROW_HEIGHT),
                active = follow.curvedSurface,
                enabled = !locked,
            )
            items += stepperItem(
                WindowSettingsId.CURVE_RADIUS,
                "曲率半径",
                fixed(follow.curveRadius, 1) + " m",
                rightX,
                enabled = !locked && follow.curvedSurface,
            )
            y += ROW_HEIGHT + ROW_GAP
            stepperRow(
                WindowSettingsId.FOLLOW_DISTANCE,
                "跟随距离",
                fixed(follow.distance, 2) + " m",
                leftEnabled = !locked,
            )

            // 变换
            header("变换")
            val posEnabled = !locked && caps.movable && !placementFollow
            stepperRow(
                WindowSettingsId.POS_X, "位置 X", signed(world.x, 2) + " m", posEnabled,
                WindowSettingsId.POS_Y, "位置 Y", signed(world.y, 2) + " m", posEnabled,
            )
            stepperRow(
                WindowSettingsId.POS_Z, "位置 Z", signed(world.z, 2) + " m", posEnabled,
                WindowSettingsId.ROT_YAW, "偏航 Yaw", signed(pose.localYawDeg, 0) + "°", !locked,
            )
            stepperRow(
                WindowSettingsId.ROT_PITCH, "俯仰 Pitch", signed(pose.localPitchDeg, 0) + "°", !locked,
                WindowSettingsId.ROT_ROLL, "翻滚 Roll", signed(pose.localRollDeg, 0) + "°", !locked,
            )

            // 尺寸与密度
            header("尺寸与密度")
            val sizeEnabled = !locked && caps.resizable
            stepperRow(
                WindowSettingsId.LOGICAL_WIDTH, "逻辑宽", fixed(entry.logicalWidthDp, 0) + " dp", sizeEnabled,
                WindowSettingsId.LOGICAL_HEIGHT, "逻辑高", fixed(entry.logicalHeightDp, 0) + " dp", sizeEnabled,
            )
            stepperRow(
                WindowSettingsId.WIDTH_METERS, "物理宽", fixed(entry.widthMetersAtDpi1, 2) + " m", !locked,
                WindowSettingsId.DPI, "DPI", fixed(entry.dpi, 2), !locked && caps.dpiAdjustable,
            )

            // 分辨率分档
            header("分辨率分档")
            run {
                val override = entry.forceLodTierOverride
                val tier = override ?: entry.lodTier
                val value = if (override != null) {
                    "强制" + tierLabel(tier)
                } else {
                    "自动 · " + tierLabel(tier) + " @${entry.lodAngularDeg.roundToInt()}°"
                }
                items += WindowSettingsItem(
                    id = WindowSettingsId.LOD_TIER,
                    style = WindowSettingsStyle.CYCLE,
                    label = "分辨率分档",
                    value = value,
                    rect = WindowRect(leftX, y, cellW * 2f + CELL_GAP, ROW_HEIGHT),
                    enabled = true,
                )
                y += ROW_HEIGHT + ROW_GAP
            }
            stepperRow(
                WindowSettingsId.RESOLUTION_SCALE,
                "分辨率倍率",
                fixed(entry.resolutionScale, 2) + "×",
                leftEnabled = !locked,
            )

            // 操作按钮（重置 / 关闭）
            y += 2f
            val actionY = y
            items += WindowSettingsItem(
                id = WindowSettingsId.RESET,
                style = WindowSettingsStyle.ACTION,
                label = "重置默认值",
                value = "",
                rect = WindowRect(leftX, actionY, cellW, 28f),
                enabled = !locked,
            )
            items += WindowSettingsItem(
                id = WindowSettingsId.CLOSE,
                style = WindowSettingsStyle.ACTION,
                label = "关闭",
                value = "",
                rect = WindowRect(rightX, actionY, cellW, 28f),
                enabled = true,
            )

            return WindowSettingsLayout(
                dialog = dialog,
                title = title,
                closeRect = closeRect,
                sections = sections,
                items = items,
            )
        }

        fun tierLabel(tier: LodTier): String = when (tier) {
            LodTier.LOW -> "低"
            LodTier.MEDIUM -> "中"
            LodTier.HIGH -> "高"
        }

        private fun fixed(value: Float, decimals: Int): String {
            val unit = pow10(decimals)
            val scaled = (value * unit).roundToInt()
            val negative = scaled < 0
            val abs = kotlin.math.abs(scaled)
            val whole = abs / unit
            if (decimals <= 0) return (if (negative) "-" else "") + whole
            val frac = (abs % unit).toString().padStart(decimals, '0')
            return (if (negative) "-" else "") + "$whole.$frac"
        }

        private fun signed(value: Float, decimals: Int): String {
            val text = fixed(value, decimals)
            return if (text.startsWith("-")) text else "+$text"
        }

        private fun pow10(decimals: Int): Int {
            var v = 1
            repeat(decimals) { v *= 10 }
            return v
        }
    }
}
