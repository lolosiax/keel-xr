package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 窗口边框架构；本阶段只实现 [BASELINE]（云母云母卡片 + 外部操作控件）。
 * [NONE] 退化为无控件纯表面，[CUSTOM] 由插件声明功能区（渲染留待 P3）。
 */
@Serializable
enum class WindowFrame {
    BASELINE,
    NONE,
    CUSTOM,
}
