package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 3D Surface 的朝向策略（设计文档 §6.6.1）。 */
@Serializable
enum class Scene3dBillboard {
    /** 完全正对眼睛（复制 HMD 朝向，Pitch/Roll 一并跟随）。 */
    EYE,
    /** 仅水平对齐（只取 HMD 偏航，保持竖直）。 */
    YAW,
    /** 固定朝向（不随头显旋转）。 */
    FIXED,
}
