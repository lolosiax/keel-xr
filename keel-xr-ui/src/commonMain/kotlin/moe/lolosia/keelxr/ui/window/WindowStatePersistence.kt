package moe.lolosia.keelxr.ui.window

import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowLodState
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.WindowStateSnapshot

/** 窗口持久化状态的采集、恢复与快照重建（纯逻辑，便于 JVM 单测）。 */
object WindowStatePersistence {

    /** 采集指定窗口的完整状态；窗口未注册返回 null。 */
    fun capture(manager: WindowManager, key: String, closed: Boolean = false): WindowPersistedState? =
        manager.window(key)?.let { capture(it, closed) }

    /** 采集窗口条目的完整状态。 */
    fun capture(entry: WindowEntry, closed: Boolean = false): WindowPersistedState =
        WindowPersistedState(
            azimuthDeg = entry.pose.azimuthDeg,
            radiusMeters = entry.pose.radiusMeters,
            heightMeters = entry.pose.heightMeters,
            yawDeg = entry.pose.localYawDeg,
            pitchDeg = entry.pose.localPitchDeg,
            rollDeg = entry.pose.localRollDeg,
            logicalWidthDp = entry.logicalWidthDp,
            logicalHeightDp = entry.logicalHeightDp,
            dpi = entry.dpi,
            widthMetersAtDpi1 = entry.widthMetersAtDpi1,
            opacity = entry.opacity,
            placement = entry.placement.name,
            followDistance = entry.follow.distance,
            keepHorizon = entry.follow.keepHorizon,
            curvedSurface = entry.follow.curvedSurface,
            curveRadius = entry.follow.curveRadius,
            lodOverride = entry.forceLodTierOverride?.name.orEmpty(),
            resolutionScale = entry.resolutionScale,
            themeId = entry.declaration.themeId,
            closed = closed,
        )

    /**
     * 把持久化状态应用到已注册窗口：位姿/旋转/尺寸/DPI/物理宽/不透明度/放置/跟随/LOD 覆盖。
     * [force] 为 true 时绕过锁定与能力开关（用于注册恢复与插件控制 API）。
     */
    fun apply(
        manager: WindowManager,
        key: String,
        state: WindowPersistedState,
        nowMs: Long = 0L,
        source: WindowEventSource = WindowEventSource.SETTINGS,
        force: Boolean = true,
    ): Boolean {
        val entry = manager.window(key) ?: return false
        val pose = entry.pose.copy(
            azimuthDeg = state.azimuthDeg ?: entry.pose.azimuthDeg,
            radiusMeters = state.radiusMeters ?: entry.pose.radiusMeters,
            heightMeters = state.heightMeters ?: entry.pose.heightMeters,
            localYawDeg = state.yawDeg,
            localPitchDeg = state.pitchDeg,
            localRollDeg = state.rollDeg,
        )
        if (pose != entry.pose) manager.setPose(key, pose, nowMs, source, force)
        state.dpi?.let { manager.setDpi(key, it, nowMs, source, force) }
        state.widthMetersAtDpi1?.let { manager.setWidthMetersAtDpi1(key, it, nowMs, source, force) }
        if (state.logicalWidthDp != null || state.logicalHeightDp != null) {
            manager.setLogicalSize(
                key,
                state.logicalWidthDp ?: entry.logicalWidthDp,
                state.logicalHeightDp ?: entry.logicalHeightDp,
                nowMs,
                source,
                force,
            )
        }
        manager.setOpacity(key, state.opacity)
        when (state.placement.trim().uppercase()) {
            "FOLLOW_HEAD" -> manager.setPlacement(key, WindowPlacementMode.FOLLOW_HEAD, nowMs, source, force)
            "WORLD" -> manager.setPlacement(key, WindowPlacementMode.WORLD, nowMs, source, force)
        }
        val current = manager.window(key) ?: return true
        var follow: FollowSettings = current.follow
        var followChanged = false
        state.followDistance?.let { follow = follow.copy(distance = it); followChanged = true }
        state.keepHorizon?.let { follow = follow.copy(keepHorizon = it); followChanged = true }
        state.curvedSurface?.let { follow = follow.copy(curvedSurface = it); followChanged = true }
        state.curveRadius?.let { follow = follow.copy(curveRadius = it); followChanged = true }
        if (followChanged) manager.setFollowSettings(key, follow, nowMs, source, force)
        manager.setLodOverride(key, parseLodTier(state.lodOverride), nowMs, source)
        manager.setResolutionScale(key, state.resolutionScale, nowMs, source, force)
        manager.setWindowThemeId(key, state.themeId)
        return true
    }

    /** 解析 LOD 覆盖字符串：空/`AUTO` → null，其余大小写不敏感匹配档位。 */
    fun parseLodTier(value: String): LodTier? = when (value.trim().uppercase()) {
        "LOW" -> LodTier.LOW
        "MEDIUM" -> LodTier.MEDIUM
        "HIGH" -> LodTier.HIGH
        else -> null
    }

    /** 解析放置模式字符串；空或未知返回 null。 */
    fun parsePlacement(value: String): WindowPlacementMode? = when (value.trim().uppercase()) {
        "WORLD" -> WindowPlacementMode.WORLD
        "FOLLOW_HEAD" -> WindowPlacementMode.FOLLOW_HEAD
        else -> null
    }

    /** 从未注册窗口的持久化记录重建完整快照（closed 窗口查询/恢复校验用）。 */
    fun snapshot(state: WindowPersistedState): WindowStateSnapshot {
        val follow = FollowSettings(
            distance = state.followDistance ?: FollowSettings().distance,
            keepHorizon = state.keepHorizon ?: FollowSettings().keepHorizon,
            curvedSurface = state.curvedSurface ?: FollowSettings().curvedSurface,
            curveRadius = state.curveRadius ?: FollowSettings().curveRadius,
        )
        val pose = WindowPose(
            azimuthDeg = state.azimuthDeg ?: 0f,
            radiusMeters = state.radiusMeters ?: follow.distance.coerceAtLeast(0.5f),
            heightMeters = state.heightMeters ?: WindowChromeMetrics.defaultHeightMeters,
            localYawDeg = state.yawDeg,
            localPitchDeg = state.pitchDeg,
            localRollDeg = state.rollDeg,
        )
        val dpi = state.dpi ?: 1f
        val widthMetersAtDpi1 = state.widthMetersAtDpi1 ?: 0.9f
        val tier = parseLodTier(state.lodOverride)
        return WindowStateSnapshot(
            placementMode = parsePlacement(state.placement) ?: WindowPlacementMode.WORLD,
            worldTransform = pose.toWorldTransform(),
            logicalSize = WindowSize(
                widthDp = state.logicalWidthDp ?: WindowSize.Landscape16x9.widthDp,
                heightDp = state.logicalHeightDp ?: WindowSize.Landscape16x9.heightDp,
            ),
            dpi = dpi,
            widthMeters = WindowLodMath.physicalWidthMeters(widthMetersAtDpi1, dpi),
            lod = WindowLodState(tier = tier ?: LodTier.MEDIUM, auto = tier == null),
            follow = follow,
            opacity = state.opacity,
        )
    }
}
