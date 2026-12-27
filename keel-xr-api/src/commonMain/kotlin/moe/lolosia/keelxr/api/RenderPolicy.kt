package moe.lolosia.keelxr.api

/**
 * surface 渲染策略；默认 Mono + Backdrop Off。
 * Auto 仅在存在背景采样材质且 Provider 可用时启用双目与背景采样，见 [resolveStereo]。
 */
data class RenderPolicy(
    val stereo: EyeRenderMode = EyeRenderMode.Mono,
    val backdrop: BackdropMode = BackdropMode.Off,
    val blurScale: Float = 0.5f,
    val maxBackdropFps: Int = 30,
) {
    /**
     * 根据策略与当前能力决定实际渲染模式。
     * 纯色/无背景界面永远保持 Mono；只有需要真实背景且 Provider 支持每眼时才切 Stereo。
     */
    fun resolveStereo(hasBackdropMaterial: Boolean, capabilities: BackdropCapabilities?): EyeRenderMode {
        if (stereo == EyeRenderMode.Stereo) return EyeRenderMode.Stereo
        if (backdrop == BackdropMode.Off || !hasBackdropMaterial || capabilities == null) return EyeRenderMode.Mono
        // Auto/Force 都只在 Provider 支持每眼时切 Stereo；否则降级为单目背景采样
        return if (capabilities.perEye) EyeRenderMode.Stereo else EyeRenderMode.Mono
    }
}
