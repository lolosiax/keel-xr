package moe.lolosia.keelxr.api

/**
 * 背景源能力描述；Provider 或运行时换代（SteamVR 重启、分辨率切换）时 [generation] 递增。
 * [mayIncludeOwnOverlay] 为真表示背景帧可能包含当前 overlay 自身，需要遮罩或降级处理。
 */
data class BackdropCapabilities(
    val kind: BackdropSourceKind,
    val perEye: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val mayIncludeOwnOverlay: Boolean = false,
    val recommendedFps: Int = 30,
    val generation: Int = 0,
)
