package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 系统级 3D Surface 启用策略（设计文档 §6.6.1）：默认 AUTO，
 * 仅当有 Scene3dSurface 声明（坐标轴开启 / 插件声明 3D 物体）时才创建与渲染，没有 3D 内容零开销。
 */
@Serializable
enum class Scene3dMode {
    /** 按需启用：无声明时不创建 Overlay、不评估位姿、不渲染、不参与拾取。 */
    AUTO,
    /** 永不启用（系统设置关闭 3D 内容）。 */
    NEVER,
    /** 始终启用（调试/强制预览）。 */
    ALWAYS,
}
