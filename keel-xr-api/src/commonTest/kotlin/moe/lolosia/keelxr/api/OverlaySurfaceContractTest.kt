package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertEquals

class OverlaySurfaceContractTest {
    @Test
    fun inputModeWireAndCValuesStayCompatible() {
        assertEquals(OverlayInputMode.NONE, OverlayInputMode.fromWire("none"))
        assertEquals(OverlayInputMode.POINTER, OverlayInputMode.fromWire("POINTER"))
        assertEquals(OverlayInputMode.TOUCH, OverlayInputMode.fromCValue(2))
        assertEquals(OverlayInputMode.STEAMVR, OverlayInputMode.fromCValue(3))
        assertEquals(OverlayInputMode.NONE, OverlayInputMode.fromWire("unknown"))
    }

    @Test
    fun defaultTransformMatchesPrelaidSurfaceBaseline() {
        val transform = OverlayTransform()
        assertEquals(0.0, transform.offsetX)
        assertEquals(-0.29, transform.offsetY)
        assertEquals(1.35, transform.distance)
        assertEquals(1.0, transform.scale)
        assertEquals(0.85, transform.opacity)
    }

    @Test
    fun descriptorDefaultsAreNonInteractiveAndHmdAnchored() {
        val descriptor = OverlaySurfaceDescriptor(key = "demo.main")
        assertEquals(640, descriptor.widthPx)
        assertEquals(360, descriptor.heightPx)
        assertEquals(OverlayInputMode.NONE, descriptor.inputMode)
        assertEquals(OverlayReference.HEAD, OverlayReference.fromWire("head"))
        assertEquals(OverlayTouchState.UP, OverlayTouchState.fromCValue(2))
    }
}
