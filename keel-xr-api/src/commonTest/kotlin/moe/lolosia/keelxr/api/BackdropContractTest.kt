package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackdropContractTest {

    private val mirror = BackdropCapabilities(
        kind = BackdropSourceKind.CompositorMirror,
        perEye = true,
        maxWidth = 2016,
        maxHeight = 2240,
        mayIncludeOwnOverlay = true,
    )

    private val desktop = BackdropCapabilities(
        kind = BackdropSourceKind.DesktopDuplication,
        perEye = false,
        maxWidth = 3840,
        maxHeight = 2160,
    )

    @Test
    fun defaultPolicyIsMonoWithoutBackdrop() {
        val policy = RenderPolicy()
        assertEquals(EyeRenderMode.Mono, policy.stereo)
        assertEquals(BackdropMode.Off, policy.backdrop)
        assertEquals(30, policy.maxBackdropFps)
        assertEquals(EyeRenderMode.Mono, policy.resolveStereo(hasBackdropMaterial = true, capabilities = mirror))
    }

    @Test
    fun autoStereoOnlyWhenMaterialAndPerEyeProviderExist() {
        val auto = RenderPolicy(backdrop = BackdropMode.Auto)
        assertEquals(EyeRenderMode.Mono, auto.resolveStereo(hasBackdropMaterial = false, capabilities = mirror))
        assertEquals(EyeRenderMode.Mono, auto.resolveStereo(hasBackdropMaterial = true, capabilities = null))
        assertEquals(EyeRenderMode.Mono, auto.resolveStereo(hasBackdropMaterial = true, capabilities = desktop))
        assertEquals(EyeRenderMode.Stereo, auto.resolveStereo(hasBackdropMaterial = true, capabilities = mirror))
    }

    @Test
    fun explicitStereoFlagOverridesPolicy() {
        val forced = RenderPolicy(stereo = EyeRenderMode.Stereo)
        assertEquals(EyeRenderMode.Stereo, forced.resolveStereo(hasBackdropMaterial = false, capabilities = null))
    }

    @Test
    fun mirrorCapabilitiesFlagOwnOverlayRisk() {
        assertTrue(mirror.mayIncludeOwnOverlay)
        assertTrue(mirror.perEye)
        assertFalse(desktop.perEye)
        assertEquals(BackdropSourceKind.CompositorMirror, mirror.kind)
    }

    @Test
    fun backdropEventsCarrySourceAndGeneration() {
        val lost: BackdropEvent = BackdropEvent.Lost(BackdropSourceKind.CompositorMirror, 3, "device lost")
        val restored: BackdropEvent = BackdropEvent.Restored(BackdropSourceKind.CompositorMirror, 4)
        assertEquals(BackdropSourceKind.CompositorMirror, lost.source)
        assertEquals(3, lost.generation)
        assertEquals(4, restored.generation)
    }
}
