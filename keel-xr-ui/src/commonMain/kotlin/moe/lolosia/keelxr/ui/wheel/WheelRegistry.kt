package moe.lolosia.keelxr.ui.wheel

import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelHostMode
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot

/**
 * 轮盘槽位注册表：合并各插件声明并按扇区冲突规则解析出最终槽位列表（设计文档 §10.3）。
 *
 * - 系统内置 `wheel.operate`（只读模式）固定占用左扇区；
 * - 同一扇区先到先得：系统槽位优先，其余插件按 `pluginId` 字典序、槽位按 `order` 再 `id` 排序；
 * - 显式扇区/角度冲突时后到者被拒绝（记录在 [lastRejected]），不会被挤到别的扇区；
 * - 未指定方向时自动分配空扇区，顺序为 LEFT → UP → DOWN → UP_LEFT → DOWN_LEFT → UP_RIGHT → DOWN_RIGHT；
 * - `visible=false` 的槽位不占位；`enabled=false` 的槽位仍占位但不可触发；
 * - 槽位 `children` 递归解析为二级/多级子菜单，子菜单内部使用独立的一套空扇区分配，不占用根菜单扇区。
 */
class WheelRegistry {

    private val declarations: MutableMap<String, WheelDeclaration> = linkedMapOf()
    private var rejected: List<String> = emptyList()

    var systemOperateEnabled: Boolean = true

    fun update(declaration: WheelDeclaration) {
        declarations[declaration.pluginId] = declaration
    }

    fun remove(pluginId: String) {
        declarations.remove(pluginId)
    }

    fun declaration(pluginId: String): WheelDeclaration? = declarations[pluginId]

    fun declarations(): List<WheelDeclaration> = declarations.values.toList()

    fun externalPluginId(): String? = declarations.values
        .firstOrNull { it.pluginId != WheelDefaults.SYSTEM_PLUGIN_ID && it.mode == WheelHostMode.EXTERNAL }
        ?.pluginId

    /** 最近一次 [resolved] 中被拒绝（扇区冲突/无空位）的槽位 id。 */
    fun lastRejected(): List<String> = rejected

    fun resolved(): List<WheelSlot> {
        val rejectedIds = ArrayList<String>()
        val roots = ArrayList<WheelSlot>()
        val occupiedSectors = mutableSetOf<WheelSector>()
        val occupiedAngles = ArrayList<Float>()
        if (systemOperateEnabled) {
            val operate = WheelDefaults.operateSlot()
            roots += operate
            occupiedSectors += WheelSector.LEFT
            occupiedAngles += WheelSector.LEFT.centerAngleDeg
        }
        val others = declarations.values
            .filter { it.pluginId != WheelDefaults.SYSTEM_PLUGIN_ID }
            .sortedBy { it.pluginId }
        for (declaration in others) {
            resolveInto(declaration.slots, declaration.pluginId, occupiedSectors, occupiedAngles, rejectedIds, roots)
        }
        val out = roots.map { withResolvedChildren(it, rejectedIds) }
        rejected = rejectedIds
        return out
    }

    private fun withResolvedChildren(slot: WheelSlot, rejectedIds: MutableList<String>): WheelSlot {
        if (slot.children.isEmpty()) return slot
        val childOut = ArrayList<WheelSlot>()
        resolveInto(
            slot.children,
            slot.pluginId,
            mutableSetOf(),
            ArrayList(),
            rejectedIds,
            childOut,
        )
        val resolvedChildren = childOut.map { withResolvedChildren(it, rejectedIds) }
        return slot.copy(children = resolvedChildren)
    }

    private fun resolveInto(
        rawSlots: List<WheelSlot>,
        pluginId: String,
        occupiedSectors: MutableSet<WheelSector>,
        occupiedAngles: MutableList<Float>,
        rejectedIds: MutableList<String>,
        out: MutableList<WheelSlot>,
    ) {
        val autoOrder = listOf(
            WheelSector.LEFT,
            WheelSector.UP,
            WheelSector.DOWN,
            WheelSector.UP_LEFT,
            WheelSector.DOWN_LEFT,
            WheelSector.UP_RIGHT,
            WheelSector.DOWN_RIGHT,
        )
        val slots = rawSlots
            .filter { it.visible }
            .sortedWith(compareBy({ it.order }, { it.id }))
        for (raw in slots) {
            val slot = raw.copy(pluginId = pluginId)
            val explicitSector = slot.sector
            val explicitAngle = slot.angleDeg
            val chosen: WheelSlot = when {
                explicitSector != null -> {
                    if (explicitSector in occupiedSectors) {
                        rejectedIds += slot.id
                        continue
                    }
                    occupiedSectors += explicitSector
                    occupiedAngles += explicitSector.centerAngleDeg
                    slot
                }
                explicitAngle != null -> {
                    val angle = WheelSector.normalizeDeg(explicitAngle)
                    if (occupiedAngles.any { WheelSector.angularDistance(it, angle) < 22f }) {
                        rejectedIds += slot.id
                        continue
                    }
                    occupiedAngles += angle
                    slot.copy(angleDeg = angle)
                }
                else -> {
                    val free = autoOrder.firstOrNull { it !in occupiedSectors }
                    if (free == null) {
                        rejectedIds += slot.id
                        continue
                    }
                    occupiedSectors += free
                    occupiedAngles += free.centerAngleDeg
                    slot.copy(sector = free, angleDeg = null)
                }
            }
            out += chosen
        }
    }
}
