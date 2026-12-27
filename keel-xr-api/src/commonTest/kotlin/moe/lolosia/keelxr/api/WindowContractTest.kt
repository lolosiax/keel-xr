package moe.lolosia.keelxr.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowContractTest {

    @Test
    fun defaultDeclarationIsLandscape16x9WithBaselineChrome() {
        val declaration = WindowDeclaration(key = "keel-xr.ui.gallery", title = "画廊")
        assertEquals(WindowAspect.LANDSCAPE_16_9, declaration.aspect)
        assertEquals(1280f, declaration.logicalSizePx.widthDp)
        assertEquals(720f, declaration.logicalSizePx.heightDp)
        assertEquals(WindowBackground.OPAQUE, declaration.background)
        assertEquals(WindowFrame.BASELINE, declaration.frame)
        assertEquals(WindowPlacementMode.WORLD, declaration.placement)
        assertEquals(1.25f, declaration.dpi)
        assertEquals(1.125f, declaration.widthMetersAtDpi1)
        assertTrue(declaration.capabilities.resizable)
        assertTrue(declaration.capabilities.gizmoEnabled)
        assertTrue(declaration.customRegions.isEmpty())
        assertNull(declaration.azimuthDeg)
        assertNull(declaration.radiusMeters)
        assertNull(declaration.heightMeters)
        assertEquals(0f, declaration.yawDeg)
        assertEquals(0f, declaration.pitchDeg)
        assertEquals(0f, declaration.rollDeg)
        assertEquals(1f, declaration.opacity)
    }

    @Test
    fun declarationCarriesOptionalInitialGeometryAndRotation() {
        val declaration = WindowDeclaration(
            key = "vrc-translate.main",
            azimuthDeg = 12f,
            radiusMeters = 1.8f,
            heightMeters = 1.2f,
            yawDeg = 5f,
            pitchDeg = -3f,
            rollDeg = 2f,
            opacity = 0.8f,
        )
        assertEquals(12f, declaration.azimuthDeg)
        assertEquals(1.8f, declaration.radiusMeters)
        assertEquals(1.2f, declaration.heightMeters)
        assertEquals(5f, declaration.yawDeg)
        assertEquals(-3f, declaration.pitchDeg)
        assertEquals(2f, declaration.rollDeg)
        assertEquals(0.8f, declaration.opacity)
    }

    @Test
    fun snapshotCarriesOpacityAndSurvivesWindowEventWireRoundTrip() {
        val defaults = WindowStateSnapshot()
        assertEquals(1f, defaults.opacity)
        val snapshot = WindowStateSnapshot(
            placementMode = WindowPlacementMode.FOLLOW_HEAD,
            logicalSize = WindowSize(1000f, 560f),
            dpi = 1.25f,
            widthMeters = 1.125f,
            opacity = 0.65f,
        )
        val event = WindowEvent(
            type = WindowEventType.CLOSED,
            key = "vrc-translate.main",
            seq = 9L,
            source = WindowEventSource.USER,
            state = snapshot,
        )
        val decoded = XrHostProtocol.decodeWindowEvent(XrHostProtocol.encodeWindowEvent(event))
        assertTrue(decoded != null)
        assertEquals(0.65f, decoded.state.opacity)
        assertEquals(1.25f, decoded.state.dpi)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, decoded.state.placementMode)
    }

    @Test
    fun portraitPresetUses720x1280() {
        val portrait = WindowDeclaration(key = "notes", aspect = WindowAspect.PORTRAIT_9_16)
        val size = WindowDeclaration.defaultLogicalSize(WindowAspect.PORTRAIT_9_16)
        assertEquals(720f, size.widthDp)
        assertEquals(1280f, size.heightDp)
        assertEquals(WindowSize.Portrait9x16, size)
        // 声明缺省尺寸仍是 16:9，由调用方按 aspect 选择预设
        assertEquals(1280f, portrait.logicalSizePx.widthDp)
    }

    @Test
    fun lodConfigDefaultsMatchDesign() {
        val lod = WindowLodConfig()
        assertTrue(lod.enabled)
        assertEquals(listOf(0.5f, 0.75f, 1.0f), lod.tiers.map { it.scale })
        assertEquals(listOf(LodTier.LOW, LodTier.MEDIUM, LodTier.HIGH), lod.tiers.map { it.tier })
        assertEquals(listOf(24f, 48f), lod.angularThresholdsDeg)
        assertEquals(0.15f, lod.hysteresis)
        assertEquals(120, lod.promoteDelayMs)
        assertEquals(600, lod.demoteHoldMs)
        assertEquals(100, lod.evalIntervalMs)
        assertNull(lod.forceTier)
    }

    @Test
    fun capabilitiesCanDisableIndividualInteractions() {
        val caps = WindowCapabilities(resizable = false, dpiAdjustable = false)
        assertFalse(caps.resizable)
        assertFalse(caps.dpiAdjustable)
        assertTrue(caps.movable)
        assertTrue(caps.closable)
    }

    @Test
    fun eventSnapshotCarriesModeLockAndLodState() {
        val snapshot = WindowStateSnapshot(
            operateMode = true,
            activeKey = "keel-xr.ui.gallery",
            locked = true,
            placementMode = WindowPlacementMode.FOLLOW_HEAD,
            logicalSize = WindowSize(1000f, 563f),
            dpi = 1.25f,
            widthMeters = 1.125f,
            lod = WindowLodState(LodTier.HIGH, 1280, 720, 52f, auto = true),
        )
        val event = WindowEvent(
            type = WindowEventType.SIZE_CHANGED,
            key = "keel-xr.ui.gallery",
            seq = 7L,
            source = WindowEventSource.USER,
            state = snapshot,
        )
        assertEquals(WindowEventType.SIZE_CHANGED, event.type)
        assertEquals(7L, event.seq)
        assertEquals(WindowEventSource.USER, event.source)
        assertTrue(event.state.operateMode)
        assertTrue(event.state.locked)
        assertEquals(LodTier.HIGH, event.state.lod.tier)
        assertEquals(1.125f, event.state.widthMeters)
    }

    @Test
    fun scene3dSurfaceDefaultsToEyeBillboardAtWindowAnchor() {
        val surface = Scene3dSurface(key = "keel-xr.gizmo.gallery", title = "坐标轴")
        assertEquals(360f, surface.surfaceWidthDp)
        assertEquals(360f, surface.surfaceHeightDp)
        assertEquals(0.35f, surface.widthMeters)
        assertEquals(Scene3dBillboard.EYE, surface.billboard)
        assertEquals(Scene3dMode.AUTO, Scene3dMode.entries.first())
        assertTrue(surface.forceHighLod)
        assertTrue(surface.receivesPointer)
        assertFalse(surface.stereo)
        assertNull(surface.anchor.windowKey)
        assertEquals(0.055f, surface.anchor.offsetMeters)
        val anchored = Scene3dAnchor(windowKey = "keel-xr.ui.gallery", offsetMeters = 0.06f)
        assertEquals("keel-xr.ui.gallery", anchored.windowKey)
        assertEquals(0.06f, anchored.offsetMeters)
    }

    @Test
    fun customRegionsKeepNormalizedRectsAndCommands() {
        val region = ChromeRegion(
            id = "custom.close",
            kind = ChromeRegionKind.CAPSULE_BUTTON,
            rect = WindowNormRect(0.9f, 0.9f, 1f, 1f),
            tooltip = "关闭",
            iconId = "close",
            command = "window.close",
        )
        assertEquals(ChromeRegionKind.CAPSULE_BUTTON, region.kind)
        assertEquals(0.9f, region.rect.left)
        assertEquals("window.close", region.command)
    }
}
