package moe.lolosia.keelxr.api

/** 背景源状态事件：丢失后上层回退 FrostedFallback，恢复后重新进入 live 采样。 */
sealed interface BackdropEvent {
    val source: BackdropSourceKind
    val generation: Int

    data class Lost(
        override val source: BackdropSourceKind,
        override val generation: Int,
        val reason: String = "",
    ) : BackdropEvent

    data class Restored(
        override val source: BackdropSourceKind,
        override val generation: Int,
    ) : BackdropEvent
}
