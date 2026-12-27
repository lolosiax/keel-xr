package moe.lolosia.keelxr.ui.gizmo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiTextMetrics
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 坐标轴 Gizmo 合成器：把假 3D 投影后的三轴（红 X/绿 Y/蓝 Z）、三环、刻度、
 * 中心方块与数值 HUD 合成为 360×360dp 的显示列表，跟随系统主题。
 *
 * 背景保持完全透明（alpha=0），只绘制矢量线条/刻度和局部 HUD：Overlay 合成阶段按像素 alpha 混合，
 * 透明区不会遮挡目标窗口的 UI；线条自带深色描边保证在浅色/暗色窗口上都清晰可读。
 */
object GizmoCompositor {

    private val axisX = UiColor.opaque(0xE5484D)
    private val axisY = UiColor.opaque(0x2FA55A)
    private val axisZ = UiColor.opaque(0x3B82F6)
    private val outlineColor = UiColor.opaque(0x0B111C)

    fun compose(gizmo: GizmoController, theme: VrcTheme): DisplayList {
        val colors = theme.colors
        val dark = colors.isDark
        val white = UiColor.opaque(0xFFFFFF)
        val projection = gizmo.projection
        val out = ArrayList<DrawCommand>(360)
        val activeHandle = gizmo.activeHandle

        // 1) 旋转环（三轴各一环，悬停/拖拽时加粗并绘制 15°/5° 刻度）
        drawRing(out, gizmo, projection, GizmoHandle.RING_X, Vec3(0f, 1f, 0f), Vec3(0f, 0f, 1f), axisX, activeHandle)
        drawRing(out, gizmo, projection, GizmoHandle.RING_Y, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f), axisY, activeHandle)
        drawRing(out, gizmo, projection, GizmoHandle.RING_Z, Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f), axisZ, activeHandle)

        // 2) 平移轴（红 X / 绿 Y / 蓝 Z，带 0.10m/0.01m 刻度与箭头）
        drawAxis(out, gizmo, projection, GizmoHandle.X_AXIS, 1f, 0f, 0f, axisX, activeHandle)
        drawAxis(out, gizmo, projection, GizmoHandle.Y_AXIS, 0f, 1f, 0f, axisY, activeHandle)
        drawAxis(out, gizmo, projection, GizmoHandle.Z_AXIS, 0f, 0f, 1f, axisZ, activeHandle)

        // 3) 中心方块（屏幕平行，命中优先；仅 24dp 小方块，不遮挡窗口 UI）
        val origin = projection.project(0f, 0f, 0f)
        val half = GizmoMetrics.CENTER_BOX_DP / 2f
        val centerActive = activeHandle == GizmoHandle.CENTER
        out += DrawCommand.RoundRect(
            x = origin.x - half,
            y = origin.y - half,
            width = half * 2f,
            height = half * 2f,
            radius = 6f,
            fill = when {
                centerActive -> colors.accent
                dark -> colors.surfaceAlt.withAlpha(0.94f)
                else -> white.withAlpha(0.94f)
            },
            border = if (centerActive) white.withAlpha(0.92f) else colors.textPrimary.withAlpha(0.42f),
            borderWidth = if (centerActive) 1.8f else 1.4f,
        )
        // 中心十字（屏幕平面 XY）
        val cross = if (centerActive) colors.onAccent.withAlpha(0.92f) else colors.textPrimary.withAlpha(0.42f)
        out += DrawCommand.Line(origin.x - 5.5f, origin.y, origin.x + 5.5f, origin.y, cross, 1.4f)
        out += DrawCommand.Line(origin.x, origin.y - 5.5f, origin.x, origin.y + 5.5f, cross, 1.4f)

        // 4) 顶部数值 HUD（仅悬停/拖拽时显示，空闲不占用目标窗口区域）
        drawHud(out, gizmo, colors)

        return DisplayList(
            width = GizmoMetrics.SURFACE_SIZE_DP,
            height = GizmoMetrics.SURFACE_SIZE_DP,
            backgroundColor = UiColor.Transparent,
            commands = out,
        )
    }

    private fun drawAxis(
        out: MutableList<DrawCommand>,
        gizmo: GizmoController,
        projection: GizmoProjection,
        handle: GizmoHandle,
        ax: Float,
        ay: Float,
        az: Float,
        color: UiColor,
        activeHandle: GizmoHandle,
    ) {
        val highlighted = activeHandle == handle
        val origin = projection.project(0f, 0f, 0f)
        val tip = projection.project(
            ax * GizmoMetrics.AXIS_LENGTH_UNITS,
            ay * GizmoMetrics.AXIS_LENGTH_UNITS,
            az * GizmoMetrics.AXIS_LENGTH_UNITS,
        )
        val dx = tip.x - origin.x
        val dy = tip.y - origin.y
        val length = sqrt(dx * dx + dy * dy)
        if (length < 2f) return
        val dirX = dx / length
        val dirY = dy / length
        val perpX = -dirY
        val perpY = dirX
        val lineAlpha = if (highlighted) 1f else 0.90f
        val lineWidth = if (highlighted) 4.4f else 3.2f
        val outlineAlpha = if (highlighted) 0.62f else 0.42f

        // 轴段：先画深色底描边（透明背景上的对比度保证），再画轴色；不铺底盘，避免遮挡背面 UI
        out += DrawCommand.Line(origin.x, origin.y, tip.x, tip.y, outlineColor.withAlpha(outlineAlpha), lineWidth + 2.4f)
        out += DrawCommand.Line(origin.x, origin.y, tip.x, tip.y, color.withAlpha(lineAlpha), lineWidth)

        // 刻度：0.01m 小刻度 + 0.10m 大刻度（沿世界轴投影到屏幕）
        val minorCount = (GizmoMetrics.AXIS_LENGTH_UNITS / GizmoMetrics.TRANSLATE_MINOR_UNITS).toInt()
        for (i in 1 until minorCount) {
            val pos = i * GizmoMetrics.TRANSLATE_MINOR_UNITS
            if (pos > GizmoMetrics.AXIS_LENGTH_UNITS - 0.06f) continue
            val p = projection.project(ax * pos, ay * pos, az * pos)
            val tickLen = if (i % 10 == 0) 6.4f else 3.1f
            val tickWidth = if (i % 10 == 0) 2.2f else 1.25f
            val tickAlpha = if (i % 10 == 0) 0.96f else 0.68f
            out += DrawCommand.Line(
                p.x - perpX * tickLen,
                p.y - perpY * tickLen,
                p.x + perpX * tickLen,
                p.y + perpY * tickLen,
                color.withAlpha(tickAlpha),
                tickWidth,
            )
        }

        // 箭头（V 形两笔，带同样的底描边）
        val backX = tip.x - dirX * 12f
        val backY = tip.y - dirY * 12f
        val headAx = backX + perpX * 5.2f
        val headAy = backY + perpY * 5.2f
        val headBx = backX - perpX * 5.2f
        val headBy = backY - perpY * 5.2f
        out += DrawCommand.Line(tip.x, tip.y, headAx, headAy, outlineColor.withAlpha(outlineAlpha), lineWidth + 2.2f)
        out += DrawCommand.Line(tip.x, tip.y, headBx, headBy, outlineColor.withAlpha(outlineAlpha), lineWidth + 2.2f)
        out += DrawCommand.Line(tip.x, tip.y, headAx, headAy, color.withAlpha(lineAlpha), lineWidth)
        out += DrawCommand.Line(tip.x, tip.y, headBx, headBy, color.withAlpha(lineAlpha), lineWidth)

        // 轴字母标注
        val label = handle.axisName
        val measured = UiTextMetrics.measure(label, 11.5f, 700, 0f)
        out += DrawCommand.Text(
            x = tip.x + dirX * 16f - measured.width / 2f,
            y = tip.y + dirY * 16f - measured.height / 2f,
            text = label,
            fontSize = 11.5f,
            color = color.withAlpha(if (highlighted) 1f else 0.92f),
            weight = 700,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private fun drawRing(
        out: MutableList<DrawCommand>,
        gizmo: GizmoController,
        projection: GizmoProjection,
        handle: GizmoHandle,
        u: Vec3,
        v: Vec3,
        color: UiColor,
        activeHandle: GizmoHandle,
    ) {
        val highlighted = activeHandle == handle
        val radius = GizmoMetrics.RING_RADIUS_UNITS
        val steps = 48
        val alpha = if (highlighted) 0.98f else 0.50f
        val width = if (highlighted) 3.6f else 1.9f
        val points = ArrayList<GizmoPoint>(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps * 2f * PI.toFloat()
            val cx = cos(t) * radius
            val sy = sin(t) * radius
            points += projection.project(u.x * cx + v.x * sy, u.y * cx + v.y * sy, u.z * cx + v.z * sy)
        }
        // 深色底描边 + 环色（透明背景，细线不遮挡背面内容又能看清）
        val outlineAlpha = if (highlighted) 0.56f else 0.30f
        for (i in 0 until steps) {
            val a = points[i]
            val b = points[i + 1]
            out += DrawCommand.Line(a.x, a.y, b.x, b.y, outlineColor.withAlpha(outlineAlpha), width + 2.2f)
        }
        for (i in 0 until steps) {
            val a = points[i]
            val b = points[i + 1]
            out += DrawCommand.Line(a.x, a.y, b.x, b.y, color.withAlpha(alpha), width)
        }
        if (!highlighted) return
        // 高亮环绘制刻度：每 5° 小刻度、每 15° 大刻度
        val tickCount = 72
        for (i in 0 until tickCount) {
            val deg = i * 5f
            val t = deg * PI.toFloat() / 180f
            val dirU = cos(t)
            val dirV = sin(t)
            val major = (i % 3 == 0)
            val inner = radius - if (major) 0.075f else 0.04f
            val outer = radius + if (major) 0.075f else 0.04f
            val p0 = projection.project(
                u.x * dirU * inner + v.x * dirV * inner,
                u.y * dirU * inner + v.y * dirV * inner,
                u.z * dirU * inner + v.z * dirV * inner,
            )
            val p1 = projection.project(
                u.x * dirU * outer + v.x * dirV * outer,
                u.y * dirU * outer + v.y * dirV * outer,
                u.z * dirU * outer + v.z * dirV * outer,
            )
            val ddx = p1.x - p0.x
            val ddy = p1.y - p0.y
            if (ddx * ddx + ddy * ddy < 0.5f) continue
            out += DrawCommand.Line(
                p0.x,
                p0.y,
                p1.x,
                p1.y,
                color.withAlpha(if (major) 0.98f else 0.74f),
                if (major) 2.2f else 1.3f,
            )
        }
    }

    private fun drawHud(out: MutableList<DrawCommand>, gizmo: GizmoController, colors: VrcColorScheme) {
        // 空闲时不画 HUD：Gizmo 只保留轴/环/中心方块，尽量不遮挡目标窗口上的 UI
        if (!gizmo.isDragging && gizmo.hovered == GizmoHandle.NONE) return
        val text = gizmo.hudText()
        val font = 11.5f
        val measured = UiTextMetrics.measure(text, font, 600, 0f)
        val w = (measured.width + 24f).coerceAtMost(GizmoMetrics.SURFACE_SIZE_DP - 24f)
        val h = 26f
        val x = (GizmoMetrics.SURFACE_SIZE_DP - w) / 2f
        val y = 6f
        val dragging = gizmo.isDragging
        out += DrawCommand.RoundRect(
            x = x,
            y = y,
            width = w,
            height = h,
            radius = 9f,
            fill = (if (dragging) UiColor.opaque(0x12213A) else UiColor.opaque(0x0E1624)).withAlpha(0.88f),
            border = colors.accent.withAlpha(if (dragging) 0.55f else 0.26f),
            borderWidth = 1f,
            shadowColor = UiColor.opaque(0x000000).withAlpha(0.32f),
            shadowBlur = 12f,
            shadowOffsetY = 4f,
        )
        out += DrawCommand.Text(
            x = x + (w - measured.width) / 2f,
            y = y + (h - measured.height) / 2f,
            text = text,
            fontSize = font,
            color = UiColor.opaque(0xF2F7FF),
            weight = 600,
            maxWidth = 0f,
            maxHeight = 0f,
        )
    }

    private data class Vec3(val x: Float, val y: Float, val z: Float)
}
