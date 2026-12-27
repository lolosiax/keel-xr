package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopProtocolTest {

    @Test
    fun declarationDefaultsAndProtocolConstants() {
        val declaration = DesktopPageDeclaration(key = "vrc-panel.main", ownerPluginId = "vrc-panel")
        assertEquals("", declaration.title)
        assertEquals("", declaration.iconId)
        assertEquals(0, declaration.order)
        assertEquals(0f, declaration.widthDp)
        assertEquals(0f, declaration.heightDp)
        assertEquals("keel-xr-desktop", DesktopHostProtocol.HOST_PLUGIN_ID)
        assertEquals("keel-xr/desktop-frame", DesktopHostProtocol.CHANNEL_DESKTOP_FRAME)
        assertEquals("keel-xr/desktop-input", DesktopHostProtocol.CHANNEL_DESKTOP_INPUT)
        assertEquals("keel-xr/desktop-page-event", DesktopHostProtocol.CHANNEL_DESKTOP_PAGE_EVENT)
    }

    @Test
    fun inputEventsRoundTripThroughCborIncludingFilesAndResize() {
        val pointer = DesktopInputEvent(
            pageKey = "vrc-panel.main",
            type = DesktopInputType.POINTER_DOWN,
            x = 0.25f,
            y = 0.75f,
            button = 0,
        )
        assertEquals(pointer, DesktopHostProtocol.decodeDesktopInputEvent(DesktopHostProtocol.encodeDesktopInputEvent(pointer)))

        val wheel = DesktopInputEvent(
            pageKey = "vrc-panel.main",
            type = DesktopInputType.WHEEL,
            x = 0.5f,
            y = 0.5f,
            wheelDelta = -1f,
        )
        assertEquals(wheel, DesktopHostProtocol.decodeDesktopInputEvent(DesktopHostProtocol.encodeDesktopInputEvent(wheel)))

        val drop = DesktopInputEvent(
            pageKey = "vrc-vrcft.main",
            type = DesktopInputType.FILE_DROP,
            files = listOf("C:\\Users\\demo\\module.zip", "D:\\离线包\\模块.zip"),
        )
        assertEquals(drop, DesktopHostProtocol.decodeDesktopInputEvent(DesktopHostProtocol.encodeDesktopInputEvent(drop)))

        val resize = DesktopInputEvent(
            pageKey = "vrc-panel.main",
            type = DesktopInputType.RESIZE,
            widthDp = 1060f,
            heightDp = 800f,
        )
        assertEquals(resize, DesktopHostProtocol.decodeDesktopInputEvent(DesktopHostProtocol.encodeDesktopInputEvent(resize)))

        val key = DesktopInputEvent(
            pageKey = "vrc-panel.main",
            type = DesktopInputType.KEY_CHAR,
            codepoint = '中'.code,
        )
        assertEquals(key, DesktopHostProtocol.decodeDesktopInputEvent(DesktopHostProtocol.encodeDesktopInputEvent(key)))
        assertNull(DesktopHostProtocol.decodeDesktopInputEvent(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun pageEventsRoundTripThroughCbor() {
        for (type in DesktopPageEventType.entries) {
            val event = DesktopPageEvent(
                type = type,
                pageKey = "vrc-translate.main",
                widthDp = 1060f,
                heightDp = 800f,
            )
            assertEquals(event, DesktopHostProtocol.decodeDesktopPageEvent(DesktopHostProtocol.encodeDesktopPageEvent(event)))
        }
        assertNull(DesktopHostProtocol.decodeDesktopPageEvent(byteArrayOf(4, 5)))
    }

    @Test
    fun desktopFrameReusesWindowFrameLayout() {
        val kxdl = ByteArray(512) { index -> (index % 199).toByte() }
        val payload = WindowFramePayload(key = "vrc-vrcft.main", revision = 7, displayList = kxdl)
        val encoded = DesktopHostProtocol.encodeDesktopFrame(payload)
        val decoded = DesktopHostProtocol.decodeDesktopFrame(encoded)
        assertNotNull(decoded)
        assertEquals("vrc-vrcft.main", decoded.key)
        assertEquals(7, decoded.revision)
        assertContentEquals(kxdl, decoded.displayList)
        assertTrue(DesktopHostProtocol.decodeDesktopFrame(byteArrayOf(9, 9)).let { it == null })
    }
}
