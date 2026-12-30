package moe.lolosia.keelxr.ui.window

import kotlin.math.roundToInt
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowCapabilities
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowPlacementMode

/**
 * 单个窗口的可变运行时状态（由 [WindowManager] 权威维护）。
 * 布局/绘制只读本对象，不直接依赖原生后端。
 */
class WindowEntry(
    var declaration: WindowDeclaration,
    initialPose: WindowPose,
    initialLocked: Boolean = false,
    initialOpacity: Float = declaration.opacity,
) {
    val key: String get() = declaration.key

    /** 声明基准下每米物理宽度对应的 dp 数（DPI 改变时保持物理尺寸不变、仅改变界面密度）。 */
    val baseDpPerMeter: Float = run {
        val widthDp = declaration.logicalSizePx.widthDp
        val widthMeters = declaration.widthMetersAtDpi1
        val baseDpi = declaration.dpi.coerceAtLeast(0.01f)
        if (widthDp > 1f && widthMeters > 0.05f) widthDp * baseDpi / widthMeters else 1000f
    }

    var title: String = declaration.title
    var logicalWidthDp: Float = declaration.logicalSizePx.widthDp
    var logicalHeightDp: Float = declaration.logicalSizePx.heightDp
    var dpi: Float = declaration.dpi
        set(value) {
            field = value.coerceIn(WindowChromeMetrics.dpiMin, WindowChromeMetrics.dpiMax)
        }
    var visible: Boolean = true
    var locked: Boolean = initialLocked
    var placement: WindowPlacementMode = declaration.placement
    var follow: FollowSettings = declaration.follow
    var capabilities: WindowCapabilities = declaration.capabilities
    var pose: WindowPose = initialPose
    val initialPose: WindowPose = initialPose
    var widthMetersAtDpi1: Float = declaration.widthMetersAtDpi1
    var opacity: Float = ((initialOpacity.coerceIn(0.3f, 1.0f) * 100f).roundToInt() / 100f).coerceIn(0.3f, 1.0f)
    var axesEnabled: Boolean = false
    var settingsOpen: Boolean = false
    var hoveredSettings: WindowSettingsId? = null
    /** 设置里选择的分档覆盖（null = 自动按张角）；与声明里的 forceTier 共同生效。 */
    var forceLodTierOverride: LodTier? = null

    /** 分辨率倍率：在自动/强制 LOD 计算完成后再乘到最终渲染倍率上（0.5..2.0）。 */
    var resolutionScale: Float = 1.0f

    // 悬停 / 提示 / 工具栏计时状态
    var expandedToolbar: Boolean = false
    var hoveredButton: WindowChromeButton? = null
    var hoverButtonSinceMs: Long = 0L
    var pressedButton: WindowChromeButton? = null
    /** 当前按下窗口按钮 / 拖拽所属的指针身份，多指针同时操作时只允许发起指针驱动状态。 */
    var pressedButtonPointer: Int = 0
    var dragPointer: Int = 0
    var tooltipButton: WindowChromeButton? = null
    var tooltipText: String? = null
    var stripHover: Boolean = false
    var stripHoverSinceMs: Long = 0L
    var stripHideSinceMs: Long = -1L
    var adjusterLitUntilMs: Long = -1L
    var drag: WindowDrag? = null

    // LOD 状态（由管理器刷新）
    val lod: WindowLodEvaluator = WindowLodEvaluator(declaration.lod)
    var lodTier: LodTier = LodTier.MEDIUM
    var lodScale: Float = 0.75f
    var lodAngularDeg: Float = 0f
    var lodTexWidth: Int = 0
    var lodTexHeight: Int = 0

    fun layout(): WindowLayout = WindowLayout.compute(logicalWidthDp, logicalHeightDp)

    fun isAdjusterLit(nowMs: Long): Boolean = nowMs <= adjusterLitUntilMs

    fun isButtonEnabled(button: WindowChromeButton): Boolean = when (button) {
        WindowChromeButton.LOCK -> true
        WindowChromeButton.CLOSE -> capabilities.closable
        WindowChromeButton.SETTINGS -> true
        WindowChromeButton.MOVE -> !locked && capabilities.movable
        WindowChromeButton.PLACEMENT -> !locked
        WindowChromeButton.AXES -> !locked && capabilities.gizmoEnabled
    }

    fun isButtonActive(button: WindowChromeButton): Boolean = when (button) {
        WindowChromeButton.LOCK -> locked
        WindowChromeButton.AXES -> axesEnabled
        WindowChromeButton.PLACEMENT -> placement == WindowPlacementMode.FOLLOW_HEAD
        else -> false
    }
}
