package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 轮盘事件（CBOR 热路径）：带单调 [seq] 与归属 [pluginId]。
 * EXTERNAL 模式收到完整开/关/悬停/选择/取消/操作模式切换序列；
 * SYSTEM_SLOTS 模式只接收自己槽位的 [SlotSelected] 与声明更新事件。
 */
@Serializable
sealed interface WheelEvent {
    val seq: Long
    val pluginId: String

    /** 轮盘展开。 */
    @Serializable
    data class Opened(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val nowMs: Long = 0L,
    ) : WheelEvent

    /** 轮盘收起（[reason] = select / cancel / release / close）。 */
    @Serializable
    data class Closed(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val reason: String = "",
        val nowMs: Long = 0L,
    ) : WheelEvent

    /** 悬停槽位变化；[slotId] 为空表示进入死区/空扇区。 */
    @Serializable
    data class Hover(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val slotId: String? = null,
    ) : WheelEvent

    /** 槽位被触发。 */
    @Serializable
    data class SlotSelected(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val slotId: String = "",
        val action: String = "",
        val payload: String = "",
    ) : WheelEvent

    /** 轮盘取消（无选中收起）。 */
    @Serializable
    data class Cancel(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val nowMs: Long = 0L,
    ) : WheelEvent

    /** 操作模式切换请求（X 键在操作模式内退出，或外部宿主同步操作模式）。 */
    @Serializable
    data class OperateToggle(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val enter: Boolean = true,
    ) : WheelEvent

    /** 进入二级（或更深）子菜单；[path] 为自根菜单起的槽位 id 路径（含 [slotId]）。 */
    @Serializable
    data class SubmenuEntered(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val slotId: String = "",
        val path: List<String> = emptyList(),
    ) : WheelEvent

    /** 从子菜单返回上一级；[path] 为返回后的路径（空 = 回到根菜单）。 */
    @Serializable
    data class SubmenuExited(
        override val seq: Long = 0L,
        override val pluginId: String = "",
        val path: List<String> = emptyList(),
    ) : WheelEvent

    /** 插件声明/槽位/显隐更新。 */
    @Serializable
    data class DeclarationUpdated(
        override val seq: Long = 0L,
        override val pluginId: String = "",
    ) : WheelEvent
}
