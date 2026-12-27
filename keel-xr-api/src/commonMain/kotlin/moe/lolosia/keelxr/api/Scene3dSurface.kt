package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 系统级 3D Surface 声明（设计文档 §6.6.1）：独立 billboard Overlay，
 * 由宿主持有 DisplayList（坐标轴 Gizmo 是系统内置的一个实例，后续 D3D 物体共用同一生命周期）。
 */
@Serializable
data class Scene3dSurface(
    val key: String,
    val title: String = "",
    val surfaceWidthDp: Float = 360f,
    val surfaceHeightDp: Float = 360f,
    val widthMeters: Float = 0.35f,
    val billboard: Scene3dBillboard = Scene3dBillboard.EYE,
    val anchor: Scene3dAnchor = Scene3dAnchor(),
    /** 强制最高档 LOD（坐标轴刻度需要锐利；默认纹理 = dp × dpi × 1.0）。 */
    val forceHighLod: Boolean = true,
    /** 是否接收控制器射线指针事件（不接收时不可被拾取，适合纯展示物体）。 */
    val receivesPointer: Boolean = true,
    val stereo: Boolean = false,
)
