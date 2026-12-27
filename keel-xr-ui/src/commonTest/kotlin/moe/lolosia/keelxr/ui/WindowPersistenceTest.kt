package moe.lolosia.keelxr.ui

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowCapabilities
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowEffect
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPersistedState
import moe.lolosia.keelxr.ui.window.WindowPose
import moe.lolosia.keelxr.ui.window.WindowStatePersistence

class WindowPersistenceTest {

    private val theme = VrcTheme(VrcColorSchemePresets.BlueWhite)

    @Test
    fun addWindowUsesDeclarationInitialGeometryRotationAndOpacity() {
        val follow = FollowSettings(distance = 2.0f, keepHorizon = false, curvedSurface = true, curveRadius = 5f)
        val declaration = WindowDeclaration(
            key = "vrc-translate.main",
            logicalSizePx = WindowSize(1000f, 600f),
            dpi = 1.25f,
            widthMetersAtDpi1 = 1.1f,
            placement = WindowPlacementMode.FOLLOW_HEAD,
            follow = follow,
            azimuthDeg = 20f,
            radiusMeters = 1.9f,
            heightMeters = 1.35f,
            yawDeg = 10f,
            pitchDeg = -5f,
            rollDeg = 3f,
            opacity = 0.75f,
        )
        val manager = WindowManager(theme)
        val entry = manager.addWindow(declaration)

        assertEquals(20f, entry.pose.azimuthDeg)
        assertEquals(1.9f, entry.pose.radiusMeters)
        assertEquals(1.35f, entry.pose.heightMeters)
        assertEquals(10f, entry.pose.localYawDeg)
        assertEquals(-5f, entry.pose.localPitchDeg)
        assertEquals(3f, entry.pose.localRollDeg)
        assertEquals(1000f, entry.logicalWidthDp)
        assertEquals(600f, entry.logicalHeightDp)
        assertEquals(1.25f, entry.dpi)
        assertEquals(1.1f, entry.widthMetersAtDpi1)
        assertEquals(0.75f, entry.opacity)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, entry.placement)
        assertEquals(follow, entry.follow)

        val snapshot = manager.snapshot(entry.key)
        assertNotNull(snapshot)
        assertEquals(0.75f, snapshot.opacity)
        val world = snapshot.worldTransform
        val rad = 20f * kotlin.math.PI.toFloat() / 180f
        assertEquals(1.9f * sin(rad), world.x, 0.001f)
        assertEquals(1.35f, world.y)
        assertEquals(-1.9f * cos(rad), world.z, 0.001f)
        assertEquals(-10f, world.yawDeg)
        assertEquals(-5f, world.pitchDeg)
        assertEquals(3f, world.rollDeg)

        val effects = manager.drainEffects()
        val geometry = effects.filterIsInstance<WindowEffect.Geometry>().single()
        assertEquals(1000f, geometry.cardWidthDp)
        assertEquals(600f, geometry.cardHeightDp)
        assertEquals(1.25f, geometry.dpi)
        assertEquals(1.1f, geometry.widthMetersAtDpi1)
        val poseEffect = effects.filterIsInstance<WindowEffect.Pose>().single()
        assertEquals(entry.pose, poseEffect.pose)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, poseEffect.placement)
        assertEquals(follow, poseEffect.follow)
        assertTrue(effects.any { it is WindowEffect.Lod })
        assertTrue(effects.any { it is WindowEffect.Opacity && it.opacity == 0.75f })
    }

    @Test
    fun addWindowKeepsHistoricalDefaultsAndSupportsExplicitOverrides() {
        val manager = WindowManager(theme)
        val plain = manager.addWindow(WindowDeclaration(key = "plain"))
        assertEquals(WindowPose(), plain.pose)
        assertEquals(1f, plain.opacity)
        assertTrue(manager.drainEffects().none { it is WindowEffect.Opacity })

        val explicitPose = WindowPose(
            azimuthDeg = 5f,
            radiusMeters = 1.7f,
            heightMeters = 1.2f,
            localYawDeg = 7f,
            localPitchDeg = 2f,
            localRollDeg = -1f,
        )
        val custom = manager.addWindow(
            WindowDeclaration(key = "custom", opacity = 0.9f),
            initialPose = explicitPose,
            initialOpacity = 0.55f,
        )
        assertEquals(explicitPose, custom.pose)
        assertEquals(0.55f, custom.opacity)
    }

    @Test
    fun forceSettersBypassLockAndCapabilityGates() {
        val manager = WindowManager(theme)
        val entry = manager.addWindow(
            WindowDeclaration(
                key = "fixed",
                capabilities = WindowCapabilities(resizable = false, dpiAdjustable = false),
            ),
        )
        manager.setLocked(entry.key, true, 0L, WindowEventSource.USER)
        manager.drainEvents()
        manager.drainEffects()

        val target = WindowPose(azimuthDeg = 12f, radiusMeters = 2.0f, heightMeters = 1.3f, localYawDeg = 8f)
        assertEquals(emptyList(), manager.drainEvents())
        assertFalse(manager.setPose(entry.key, target, 10L))
        assertFalse(manager.setLogicalSize(entry.key, 900f, 500f, 10L))
        assertFalse(manager.setDpi(entry.key, 1.5f, 10L))
        assertFalse(manager.setWidthMetersAtDpi1(entry.key, 1.2f, 10L))
        assertFalse(manager.setPlacement(entry.key, WindowPlacementMode.FOLLOW_HEAD, 10L))
        assertFalse(manager.setFollowSettings(entry.key, FollowSettings(distance = 2.2f), 10L))
        assertEquals(WindowPose(), entry.pose)

        assertTrue(manager.setPose(entry.key, target, 20L, WindowEventSource.PLUGIN, force = true))
        assertTrue(manager.setLogicalSize(entry.key, 900f, 500f, 20L, WindowEventSource.PLUGIN, force = true))
        assertTrue(manager.setDpi(entry.key, 1.5f, 20L, WindowEventSource.PLUGIN, force = true))
        assertTrue(manager.setWidthMetersAtDpi1(entry.key, 1.2f, 20L, WindowEventSource.PLUGIN, force = true))
        assertTrue(manager.setPlacement(entry.key, WindowPlacementMode.FOLLOW_HEAD, 20L, WindowEventSource.PLUGIN, force = true))
        assertTrue(manager.setFollowSettings(entry.key, FollowSettings(distance = 2.2f), 20L, WindowEventSource.PLUGIN, force = true))
        assertEquals(target, entry.pose)
        // DPI 改变保持物理宽度并重排 dp；随后改物理宽按比例缩放 dp
        assertEquals(1140f, entry.logicalWidthDp)
        assertEquals(632f, entry.logicalHeightDp)
        assertEquals(1.5f, entry.dpi)
        assertEquals(1.2f, entry.widthMetersAtDpi1)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, entry.placement)
        assertEquals(2.2f, entry.follow.distance)
        val events = manager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.ROTATION_CHANGED && it.source == WindowEventSource.PLUGIN })
        assertTrue(events.any { it.type == WindowEventType.POSITION_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.SIZE_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.DPI_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.PLACEMENT_MODE_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.FOLLOW_SETTINGS_CHANGED })
        val effects = manager.drainEffects()
        assertTrue(effects.any { it is WindowEffect.Pose })
        assertTrue(effects.any { it is WindowEffect.Geometry })
    }

    @Test
    fun captureAndApplyPersistedStateRoundTripsFullWindowState() {
        val manager = WindowManager(theme)
        val entry = manager.addWindow(WindowDeclaration(key = "ext.window"))
        manager.setPose(
            entry.key,
            WindowPose(
                azimuthDeg = -12.5f,
                radiusMeters = 2.25f,
                heightMeters = 1.4f,
                localYawDeg = 15f,
                localPitchDeg = -4f,
                localRollDeg = 2f,
            ),
            1L,
        )
        manager.setDpi(entry.key, 1.4f, 2L)
        manager.setWidthMetersAtDpi1(entry.key, 1.3f, 3L)
        manager.setLogicalSize(entry.key, 960f, 540f, 4L)
        manager.setPlacement(entry.key, WindowPlacementMode.FOLLOW_HEAD, 5L)
        manager.setFollowSettings(entry.key, FollowSettings(1.9f, keepHorizon = false, curvedSurface = true, curveRadius = 7f), 6L)
        manager.setOpacity(entry.key, 0.6f)
        manager.setLodOverride(entry.key, LodTier.LOW, 7L)

        val captured = WindowStatePersistence.capture(manager, entry.key, closed = false)
        assertNotNull(captured)
        assertEquals(-12.5f, captured.azimuthDeg)
        assertEquals(2.25f, captured.radiusMeters)
        assertEquals(1.4f, captured.heightMeters)
        assertEquals(15f, captured.yawDeg)
        assertEquals(-4f, captured.pitchDeg)
        assertEquals(2f, captured.rollDeg)
        assertEquals(960f, captured.logicalWidthDp)
        assertEquals(540f, captured.logicalHeightDp)
        assertEquals(1.4f, captured.dpi)
        // 设置逻辑尺寸会按当前 DPI 反推物理宽度（DPI 不再缩放物理尺寸）
        assertEquals(0.945f, captured.widthMetersAtDpi1 ?: 0f, 0.001f)
        assertEquals(0.6f, captured.opacity)
        assertEquals("FOLLOW_HEAD", captured.placement)
        assertEquals(1.9f, captured.followDistance)
        assertEquals(false, captured.keepHorizon)
        assertEquals(true, captured.curvedSurface)
        assertEquals(7f, captured.curveRadius)
        assertEquals("LOW", captured.lodOverride)
        assertEquals(false, captured.closed)

        // 重启后按声明默认创建，再应用持久化记录（closed=true 也恢复几何并保持 closed 标记由调用方处理）
        val restoredManager = WindowManager(theme)
        val restored = restoredManager.addWindow(
            WindowDeclaration(
                key = "ext.window",
                azimuthDeg = 30f,
                radiusMeters = 2.5f,
                opacity = 0.4f,
            ),
        )
        restoredManager.drainEvents()
        restoredManager.drainEffects()
        assertTrue(
            WindowStatePersistence.apply(
                restoredManager,
                restored.key,
                captured.copy(closed = true),
                nowMs = 100L,
                source = WindowEventSource.PLUGIN,
                force = true,
            ),
        )
        assertEquals(-12.5f, restored.pose.azimuthDeg)
        assertEquals(2.25f, restored.pose.radiusMeters)
        assertEquals(1.4f, restored.pose.heightMeters)
        assertEquals(15f, restored.pose.localYawDeg)
        assertEquals(-4f, restored.pose.localPitchDeg)
        assertEquals(2f, restored.pose.localRollDeg)
        assertEquals(960f, restored.logicalWidthDp)
        assertEquals(540f, restored.logicalHeightDp)
        assertEquals(1.4f, restored.dpi)
        assertEquals(0.945f, restored.widthMetersAtDpi1, 0.001f, "恢复后物理宽度应保持")
        assertEquals(0.6f, restored.opacity)
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, restored.placement)
        assertEquals(1.9f, restored.follow.distance)
        assertFalse(restored.follow.keepHorizon)
        assertTrue(restored.follow.curvedSurface)
        assertEquals(7f, restored.follow.curveRadius)
        assertEquals(LodTier.LOW, restored.forceLodTierOverride)
        val events = restoredManager.drainEvents()
        assertTrue(events.any { it.type == WindowEventType.ROTATION_CHANGED && it.source == WindowEventSource.PLUGIN })
        assertTrue(events.any { it.type == WindowEventType.SIZE_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.DPI_CHANGED })
        assertTrue(events.any { it.type == WindowEventType.LOD_CHANGED })
        val effects = restoredManager.drainEffects()
        assertTrue(effects.any { it is WindowEffect.Pose })
        assertTrue(effects.any { it is WindowEffect.Geometry })
        assertTrue(effects.any { it is WindowEffect.Lod })
        assertTrue(effects.any { it is WindowEffect.Opacity && it.opacity == 0.6f })

        val snapshot = WindowStatePersistence.snapshot(captured.copy(closed = true))
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, snapshot.placementMode)
        assertEquals(960f, snapshot.logicalSize.widthDp)
        assertEquals(540f, snapshot.logicalSize.heightDp)
        assertEquals(1.4f, snapshot.dpi)
        assertEquals(0.945f, snapshot.widthMeters, 0.001f)
        assertEquals(0.6f, snapshot.opacity)
        assertEquals(LodTier.LOW, snapshot.lod.tier)
        assertFalse(snapshot.lod.auto)
    }

    @Test
    fun closeRetainsFinalStateWithOpacityAndEmitsClosedEvent() {
        val manager = WindowManager(theme)
        val entry = manager.addWindow(
            WindowDeclaration(
                key = "ext.closable",
                azimuthDeg = 8f,
                radiusMeters = 1.8f,
                heightMeters = 1.25f,
                yawDeg = 4f,
                opacity = 0.8f,
            ),
        )
        manager.setOperateMode(true, 0L)
        manager.setLogicalSize(entry.key, 1040f, 600f, 1L)
        manager.setLodOverride(entry.key, LodTier.HIGH, 2L)
        manager.drainEvents()
        manager.drainEffects()
        val before = WindowStatePersistence.capture(manager, entry.key)
        assertNotNull(before)
        val layout = entry.layout()
        val close = layout.closeButton
        val nx = close.centerX / layout.surfaceWidth
        val ny = close.centerY / layout.surfaceHeight
        manager.onPointerMove(entry.key, nx, ny, 10L)
        manager.onPointerDown(entry.key, nx, ny, 20L)
        manager.onPointerUp(entry.key, nx, ny, 30L)

        assertNull(manager.window(entry.key))
        val events = manager.drainEvents()
        val closedEvent = events.lastOrNull { it.type == WindowEventType.CLOSED && it.key == entry.key }
        assertNotNull(closedEvent)
        assertEquals(0.8f, closedEvent.state.opacity)
        assertEquals(1040f, closedEvent.state.logicalSize.widthDp)
        assertEquals(600f, closedEvent.state.logicalSize.heightDp)
        assertEquals(LodTier.HIGH, closedEvent.state.lod.tier)
        val effects = manager.drainEffects()
        assertTrue(effects.any { it is WindowEffect.Close && it.windowKey == entry.key })

        val lastClosed = manager.lastClosedState(entry.key)
        assertNotNull(lastClosed)
        assertEquals(before.copy(closed = true), lastClosed)
        assertTrue(lastClosed.closed)
        assertEquals(8f, lastClosed.azimuthDeg)
        assertEquals(0.8f, lastClosed.opacity)
    }

    @Test
    fun lodAndPlacementParsingHandlesAutoEmptyAndCaseInsensitiveValues() {
        assertNull(WindowStatePersistence.parseLodTier(""))
        assertNull(WindowStatePersistence.parseLodTier("auto"))
        assertEquals(LodTier.LOW, WindowStatePersistence.parseLodTier("low"))
        assertEquals(LodTier.MEDIUM, WindowStatePersistence.parseLodTier("Medium"))
        assertEquals(LodTier.HIGH, WindowStatePersistence.parseLodTier("HIGH"))
        assertNull(WindowStatePersistence.parseLodTier("unknown"))
        assertNull(WindowStatePersistence.parsePlacement(""))
        assertEquals(WindowPlacementMode.WORLD, WindowStatePersistence.parsePlacement("world"))
        assertEquals(WindowPlacementMode.FOLLOW_HEAD, WindowStatePersistence.parsePlacement("follow_head"))
        assertNull(WindowStatePersistence.parsePlacement("other"))
    }

    @Test
    fun persistedStateDefaultsMatchLegacyMissingFields() {
        val state = WindowPersistedState()
        assertNull(state.azimuthDeg)
        assertNull(state.radiusMeters)
        assertNull(state.heightMeters)
        assertEquals(0f, state.yawDeg)
        assertEquals(0f, state.pitchDeg)
        assertEquals(0f, state.rollDeg)
        assertNull(state.logicalWidthDp)
        assertNull(state.logicalHeightDp)
        assertNull(state.dpi)
        assertNull(state.widthMetersAtDpi1)
        assertEquals(1f, state.opacity)
        assertEquals("", state.placement)
        assertNull(state.followDistance)
        assertNull(state.keepHorizon)
        assertNull(state.curvedSurface)
        assertNull(state.curveRadius)
        assertEquals("", state.lodOverride)
        assertFalse(state.closed)
        val snapshot = WindowStatePersistence.snapshot(state)
        assertEquals(WindowPlacementMode.WORLD, snapshot.placementMode)
        assertEquals(1f, snapshot.opacity)
        assertTrue(snapshot.lod.auto)
        assertTrue(abs(snapshot.worldTransform.z - (-1.6f)) < 0.001f)
    }
}
