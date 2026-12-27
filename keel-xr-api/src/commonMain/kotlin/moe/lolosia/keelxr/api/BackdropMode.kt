package moe.lolosia.keelxr.api

/** 背景采样策略：Off 不采样；Auto 仅在存在采样材质且 Provider 可用时开启；Force 强制尝试。 */
enum class BackdropMode {
    Off,
    Auto,
    Force,
}
