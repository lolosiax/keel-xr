package moe.lolosia.keelxr.api

/**
 * 一帧背景采样描述；[handle] 由原生 Provider 持有并解释，Kotlin 侧只透传。
 * [eye]：-1 表示双眼共享（桌面/外部单帧），0 左眼，1 右眼。
 */
data class BackdropFrame(
    val handle: Long,
    val eye: Int = -1,
    val timestampNanos: Long = 0,
    val generation: Int = 0,
    val dirtyRect: BackdropRect? = null,
)
