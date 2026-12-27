package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WheelContractTest {

    @Test
    fun sectorAnglesAndOrderMatchScreenConvention() {
        assertEquals(0f, WheelSector.RIGHT.centerAngleDeg)
        assertEquals(90f, WheelSector.DOWN.centerAngleDeg)
        assertEquals(180f, WheelSector.LEFT.centerAngleDeg)
        assertEquals(270f, WheelSector.UP.centerAngleDeg)
        // 枚举顺序即注入/查询的扇区序号
        assertEquals(WheelSector.UP_RIGHT, WheelSector.fromOrdinal(7))
        assertEquals(8, WheelSector.entries.size)
    }

    @Test
    fun nearestAndAngularDistanceWrapAround() {
        assertEquals(WheelSector.RIGHT, WheelSector.nearest(8f))
        assertEquals(WheelSector.RIGHT, WheelSector.nearest(352f))
        assertEquals(WheelSector.UP_LEFT, WheelSector.nearest(230f))
        assertEquals(10f, WheelSector.angularDistance(355f, 5f), 0.001f)
        assertEquals(0f, WheelSector.normalizeDeg(360f), 0.001f)
        assertEquals(350f, WheelSector.normalizeDeg(-10f), 0.001f)
    }

    @Test
    fun declarationDefaultsToSystemSlotsAndSlotCarriesAction() {
        val slot = WheelSlot(
            id = "vrcp.mute",
            pluginId = "vrc-panel",
            title = "静音",
            sector = WheelSector.LEFT,
            iconId = "speaker",
            action = "toggleMute",
            payload = "1",
        )
        val declaration = WheelDeclaration(pluginId = "vrc-panel", slots = listOf(slot))
        assertEquals(WheelHostMode.SYSTEM_SLOTS, declaration.mode)
        assertTrue(slot.visible)
        assertTrue(slot.enabled)
        assertEquals("toggleMute", declaration.slots.single().action)
        assertEquals(0, declaration.slots.single().order)
    }

    @Test
    fun eventsCarrySequenceAndPayload() {
        val selected = WheelEvent.SlotSelected(
            seq = 3L,
            pluginId = "keel-xr.system",
            slotId = "keel-xr.system.operate",
            action = "window.operate.toggle",
        )
        assertEquals(3L, selected.seq)
        assertEquals("window.operate.toggle", selected.action)
        val exit = WheelEvent.OperateToggle(seq = 4L, pluginId = "keel-xr.system", enter = false)
        assertTrue(!exit.enter)
        val hover = WheelEvent.Hover(seq = 5L, pluginId = "ext", slotId = null)
        assertEquals(null, hover.slotId)
        val external = WheelDeclaration(pluginId = "ext", mode = WheelHostMode.EXTERNAL)
        assertEquals(WheelHostMode.EXTERNAL, external.mode)
    }
}
