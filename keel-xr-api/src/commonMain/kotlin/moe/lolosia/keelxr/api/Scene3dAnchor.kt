package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 3D Surface 锚点：优先跟随某个窗口的当前世界位姿（[windowKey] 非空时忽略世界坐标），
 * 否则使用固定世界点；最终位置 = 锚点沿视线朝眼睛前移 [offsetMeters]。
 */
@Serializable
data class Scene3dAnchor(
    val windowKey: String? = null,
    val worldX: Float = 0f,
    val worldY: Float = 1.15f,
    val worldZ: Float = -1.6f,
    val offsetMeters: Float = 0.055f,
)
