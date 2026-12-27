package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 归一化矩形（0~1，左上原点），用于自定义边框功能区声明。 */
@Serializable
data class WindowNormRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
)
