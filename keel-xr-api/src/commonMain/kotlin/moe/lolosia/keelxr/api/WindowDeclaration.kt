package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 窗口声明：拥有者定义标题/材质/边框/默认纵横比/物理宽度与能力，
 * 几何、锁定、操作模式/激活态由运行时权威维护并回推状态快照。
 */
@Serializable
data class WindowDeclaration(
    val key: String,
    val title: String = "",
    val background: WindowBackground = WindowBackground.OPAQUE,
    val frame: WindowFrame = WindowFrame.BASELINE,
    val aspect: WindowAspect = WindowAspect.LANDSCAPE_16_9,
    val logicalSizePx: WindowSize = WindowSize.Landscape16x9,
    val dpi: Float = 1.25f,
    val widthMetersAtDpi1: Float = 1.125f,
    val lod: WindowLodConfig = WindowLodConfig(),
    val placement: WindowPlacementMode = WindowPlacementMode.WORLD,
    val follow: FollowSettings = FollowSettings(),
    val capabilities: WindowCapabilities = WindowCapabilities(),
    val customRegions: List<ChromeRegion> = emptyList(),
    /** 拥有者插件 manifest id（留空表示宿主插件自己）；事件按该 id 经 Messenger 投递。 */
    val ownerPluginId: String = "",
    /** 首次注册且无持久化记录时的初始极坐标位姿；null 表示按宿主默认（半径取 follow.distance）。 */
    val azimuthDeg: Float? = null,
    val radiusMeters: Float? = null,
    val heightMeters: Float? = null,
    /** 首次注册的局部旋转（度，叠加在朝向用户的基础姿态上）。 */
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    /** 初始 Overlay 不透明度（0.3~1.0，宿主夹取）。 */
    val opacity: Float = 1f,
    /** 窗口配色：空串跟随宿主系统主题；否则取 VrcColorSchemePresets 中的配色 id。 */
    val themeId: String = "",
    /** 卡片背景不透明度（0..1）；null 使用默认材质。只影响面板背景，不改变整体 Overlay 不透明度。 */
    val backgroundOpacity: Float? = null,
) {
    companion object {
        /** 生成指定纵横比预设对应的默认逻辑尺寸。 */
        fun defaultLogicalSize(aspect: WindowAspect): WindowSize = when (aspect) {
            WindowAspect.PORTRAIT_9_16 -> WindowSize.Portrait9x16
            WindowAspect.LANDSCAPE_16_9, WindowAspect.FREE -> WindowSize.Landscape16x9
        }
    }
}
