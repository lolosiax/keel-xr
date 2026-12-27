package moe.lolosia.keelxr.api

/** 背景采样来源；上层只依赖该枚举与能力描述，不暴露 D3D 类型。 */
enum class BackdropSourceKind {
    CompositorMirror,
    DesktopDuplication,
    SharedTexture,
    Internal,
}
