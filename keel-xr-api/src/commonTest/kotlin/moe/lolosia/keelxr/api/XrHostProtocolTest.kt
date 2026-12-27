package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XrHostProtocolTest {

    @Test
    fun wheelEventRoundTripsThroughCborIncludingSubmenu() {
        val entered = WheelEvent.SubmenuEntered(
            seq = 7L,
            pluginId = "vrc-panel",
            slotId = "vrcp.more",
            path = listOf("vrcp.more"),
        )
        val decoded = XrHostProtocol.decodeWheelEvent(XrHostProtocol.encodeWheelEvent(entered))
        assertEquals(entered, decoded)
        val selected = WheelEvent.SlotSelected(
            seq = 8L,
            pluginId = "vrc-panel",
            slotId = "vrcp.more.mute",
            action = "toggleMute",
            payload = "on",
        )
        assertEquals(selected, XrHostProtocol.decodeWheelEvent(XrHostProtocol.encodeWheelEvent(selected)))
        assertNull(XrHostProtocol.decodeWheelEvent(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun windowEventAndInputRoundTripThroughCbor() {
        val snapshot = WindowStateSnapshot(
            operateMode = true,
            activeKey = "vrc-panel.main",
            locked = false,
            placementMode = WindowPlacementMode.WORLD,
            worldTransform = WindowWorldTransform(x = 0.1f, y = 1.15f, z = -1.6f, yawDeg = -3.5f),
            logicalSize = WindowSize(1280f, 720f),
            dpi = 1.25f,
            widthMeters = 1.0f,
            lod = WindowLodState(tier = LodTier.HIGH, texWidth = 1600, texHeight = 900, angularDeg = 42f, auto = true),
        )
        val event = WindowEvent(
            type = WindowEventType.POSITION_CHANGED,
            key = "vrc-panel.main",
            seq = 5L,
            source = WindowEventSource.USER,
            state = snapshot,
        )
        val decoded = XrHostProtocol.decodeWindowEvent(XrHostProtocol.encodeWindowEvent(event))
        assertEquals(event, decoded)

        val input = WindowInputEvent(
            type = WindowInputType.POINTER_DOWN,
            key = "vrc-panel.main",
            seq = 9L,
            x = 0.25f,
            y = 0.75f,
            button = 0,
        )
        assertEquals(input, XrHostProtocol.decodeWindowInputEvent(XrHostProtocol.encodeWindowInputEvent(input)))
        val wheel = WindowInputEvent(type = WindowInputType.WHEEL, key = "vrc-panel.main", x = 0.5f, y = 0.5f, wheelDelta = -120f)
        assertEquals(wheel, XrHostProtocol.decodeWindowInputEvent(XrHostProtocol.encodeWindowInputEvent(wheel)))
        assertNull(XrHostProtocol.decodeWindowInputEvent(byteArrayOf(9, 9)))
    }

    @Test
    fun windowFrameCarriesRawKxdlBytesAndRejectsBadHeader() {
        val kxdl = ByteArray(2048) { index -> (index % 251).toByte() }
        val payload = WindowFramePayload(key = "vrc-panel.main", revision = 42, displayList = kxdl)
        val encoded = XrHostProtocol.encodeWindowFrame(payload)
        assertEquals(8 + "vrc-panel.main".length + kxdl.size, encoded.size)
        val decoded = XrHostProtocol.decodeWindowFrame(encoded)
        assertNotNull(decoded)
        assertEquals("vrc-panel.main", decoded.key)
        assertEquals(42, decoded.revision)
        assertContentEquals(kxdl, decoded.displayList)
        assertNull(XrHostProtocol.decodeWindowFrame(byteArrayOf(2, 0, 0, 0, 0, 0, 1, 0, 65)))
        assertNull(XrHostProtocol.decodeWindowFrame(byteArrayOf(1, 0, 0, 0, 0, 0, 10, 0, 65)))
        assertTrue(XrHostProtocol.HOST_PLUGIN_ID == "keel-xr-ui")
    }
}
