package moe.lolosia.keelxr.ui.window

/** 基准边框的形态常量（dp / ms）；布局不随主题变化，只随主题取色。 */
object WindowChromeMetrics {
    const val titleHeight: Float = 34f
    const val stripHeight: Float = 46f
    const val dpiColumnWidth: Float = 30f
    const val dpiTrackWidth: Float = 22f
    const val dpiTrackHeight: Float = 128f
    const val capsuleHeight: Float = 38f
    const val capsulePadding: Float = 4f
    const val capsuleGap: Float = 3f
    const val buttonSize: Float = 30f
    const val moveButtonWidth: Float = 118f
    const val extGap: Float = 8f
    const val resizeButtonSize: Float = 30f

    const val cardRadius: Float = 20f
    const val capsuleRadius: Float = 19f
    const val resizeRadius: Float = 10f

    const val minLogicalWidth: Float = 320f
    const val minLogicalHeight: Float = 240f
    const val maxTextureWidth: Float = 2560f
    const val maxTextureHeight: Float = 1600f
    const val sizeSnapDp: Float = 4f

    const val dpiMin: Float = 0.5f
    const val dpiMax: Float = 2.0f
    const val dpiStep: Float = 0.05f

    /** 按钮悬浮约 1 秒显示提示。 */
    const val tooltipDelayMs: Long = 1000L
    /** 悬浮下方操作区 1 秒自动展开完整工具栏。 */
    const val extShowDelayMs: Long = 1000L
    /** 离开操作区约 1.5 秒后收起完整工具栏。 */
    const val extHideDelayMs: Long = 1500L
    /** DPI 竖条与缩放按钮悬浮亮起持续时长。 */
    const val adjusterLightMs: Long = 2600L
    const val tooltipGap: Float = 8f

    /** 默认半透明调整控件（DPI 竖条 / 缩放按钮）透明度。 */
    const val adjusterIdleAlpha: Float = 0.34f
    const val disabledAlpha: Float = 0.32f

    /** 高频拖拽事件合并间隔（≤30Hz）。 */
    const val dragEmitIntervalMs: Long = 33L

    /** 长胶囊极坐标移动：水平→方位角，垂直→半径。 */
    const val moveAzimuthDegPerDp: Float = 0.15f
    const val moveRadiusMetersPerDp: Float = 0.0025f
    const val minRadiusMeters: Float = 0.5f
    const val maxRadiusMeters: Float = 5.0f
    const val minHeightMeters: Float = 0.3f
    const val maxHeightMeters: Float = 3.0f
    const val defaultHeightMeters: Float = 1.15f

    /** 卡片物理宽度上下限（米）；DPI 不再缩放物理尺寸。 */
    const val minPhysicalWidthMeters: Float = 0.2f
    const val maxPhysicalWidthMeters: Float = 3.0f

    /** 基础渲染倍率增益：叠加在 LOD 档位系数上，使标准档位达到可读清晰度。 */
    const val baseRenderGain: Float = 2.0f

    /** 扩展工具栏 3 个按钮的静态总宽（4+30+3+30+3+30+4）。 */
    const val extCapsuleWidth: Float = capsulePadding * 2f + buttonSize * 3f + capsuleGap * 2f
    /** 默认紧凑胶囊总宽（4+30+3+118+3+30+4）。 */
    const val compactCapsuleWidth: Float = capsulePadding * 2f + buttonSize * 2f + moveButtonWidth + capsuleGap * 2f
}
