package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 窗口逻辑尺寸（dp）；内容布局始终按 dp 计算，与 DPI/LOD 栅格倍率解耦。 */
@Serializable
data class WindowSize(
    val widthDp: Float = 1280f,
    val heightDp: Float = 720f,
) {
    companion object {
        val Landscape16x9: WindowSize = WindowSize(1280f, 720f)
        val Portrait9x16: WindowSize = WindowSize(720f, 1280f)
    }
}
