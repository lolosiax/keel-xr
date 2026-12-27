package moe.lolosia.keelxr.ui.window

import kotlin.math.roundToInt
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEvent
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowLodState
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.WindowStateSnapshot
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 窗口管理器：全局操作模式 / 唯一激活窗口 / 每窗口的锁定、DPI、尺寸、缩放与极坐标移动、tooltip、
 * 扩展工具栏计时以及 LOD 评估；输出快照事件（[WindowEvent]）与宿主副作用（[WindowEffect]）。
 *
 * 所有时间由调用方传入 `nowMs`，状态机无内部时钟，便于确定性单测与预览。
 */
class WindowManager(initialTheme: VrcTheme = VrcTheme(VrcColorSchemePresets.default)) {

    var theme: VrcTheme = initialTheme
        private set
    var operateMode: Boolean = false
        private set
    var activeKey: String? = null
        private set
    var showTitleInReadOnly: Boolean = true
        private set
    var autoExpandToolbar: Boolean = true
        private set

    private val entries: MutableList<WindowEntry> = mutableListOf()
    private val pendingEvents: MutableList<WindowEvent> = mutableListOf()
    private val pendingEffects: MutableList<WindowEffect> = mutableListOf()
    private var lastActiveKey: String? = null
    private var sequence: Long = 0L
    private var blankDown: Boolean = false

    fun windows(): List<WindowEntry> = entries

    fun window(key: String): WindowEntry? = entries.firstOrNull { it.key == key }

    fun addWindow(
        declaration: WindowDeclaration,
        initialPose: WindowPose = WindowPose(radiusMeters = declaration.follow.distance.coerceAtLeast(0.5f)),
        initialLocked: Boolean = false,
    ): WindowEntry {
        val entry = WindowEntry(declaration, initialPose, initialLocked)
        entries.add(entry)
        refreshLodMetrics(entry)
        pendingEffects += geometryEffect(entry)
        pendingEffects += poseEffect(entry)
        pendingEffects += lodEffect(entry)
        return entry
    }

    fun removeWindow(key: String) {
        val entry = window(key) ?: return
        entries.remove(entry)
        if (activeKey == key) activeKey = null
        if (lastActiveKey == key) lastActiveKey = null
    }

    fun setTheme(value: VrcTheme) {
        theme = value
    }

    fun setShowTitleInReadOnly(value: Boolean) {
        showTitleInReadOnly = value
    }

    fun setAutoExpandToolbar(value: Boolean) {
        autoExpandToolbar = value
        if (!value) {
            for (entry in entries) {
                entry.expandedToolbar = false
                entry.tooltipText = null
                entry.tooltipButton = null
            }
        }
    }

    // ------------------------------------------------------------------ 操作模式 / 激活

    fun setOperateMode(enabled: Boolean, nowMs: Long, source: WindowEventSource = WindowEventSource.USER) {
        if (operateMode == enabled) return
        val oldActive = activeKey
        operateMode = enabled
        blankDown = false
        for (entry in entries) {
            entry.drag = null
            entry.pressedButton = null
            entry.hoveredButton = null
            entry.tooltipText = null
            entry.tooltipButton = null
            entry.expandedToolbar = false
            entry.stripHover = false
            entry.stripHideSinceMs = -1L
            entry.adjusterLitUntilMs = -1L
            if (!enabled) {
                entry.axesEnabled = false
                entry.settingsOpen = false
            }
        }
        if (enabled) {
            val restored = lastActiveKey?.takeIf { key -> entries.any { it.key == key && it.visible } }
            activeKey = restored
        } else {
            activeKey = null
        }
        for (entry in entries) {
            emit(WindowEventType.OPERATE_MODE_CHANGED, entry, source)
        }
        if (oldActive != activeKey) {
            for (entry in entries) {
                emit(WindowEventType.ACTIVE_CHANGED, entry, source)
            }
        }
    }

    fun toggleOperateMode(nowMs: Long, source: WindowEventSource = WindowEventSource.USER) {
        setOperateMode(!operateMode, nowMs, source)
    }

    fun setActiveWindow(key: String?, nowMs: Long, source: WindowEventSource = WindowEventSource.USER): Boolean {
        if (!operateMode) return false
        if (key != null && entries.none { it.key == key && it.visible }) return false
        if (activeKey == key) return false
        activeKey = key
        if (key != null) lastActiveKey = key
        for (entry in entries) {
            entry.tooltipText = null
            entry.tooltipButton = null
            entry.pressedButton = null
        }
        for (entry in entries) {
            emit(WindowEventType.ACTIVE_CHANGED, entry, source)
        }
        return true
    }

    /** 只读态冻结：内容事件与键盘只在操作模式且为激活窗口时路由。 */
    fun canRouteContent(windowKey: String): Boolean =
        operateMode && entries.any { it.key == windowKey && it.visible }

    fun keyboardTargetKey(): String? = if (operateMode) activeKey else null

    // ------------------------------------------------------------------ 每帧计时推进

    /** 推进 tooltip / 扩展工具栏 / 调整控件亮起的计时器；返回视觉状态是否变化。 */
    fun tick(nowMs: Long): Boolean {
        var changed = false
        for (entry in entries) {
            if (!operateMode) {
                if (entry.tooltipText != null || entry.tooltipButton != null || entry.expandedToolbar) {
                    entry.tooltipText = null
                    entry.tooltipButton = null
                    entry.expandedToolbar = false
                    changed = true
                }
                continue
            }
            val hovered = entry.hoveredButton
            val showTooltip = hovered != null && entry.pressedButton == null && entry.drag == null &&
                nowMs - entry.hoverButtonSinceMs >= WindowChromeMetrics.tooltipDelayMs
            val nextText = if (hovered != null && showTooltip) tooltipText(entry, hovered) else null
            val nextButton = if (showTooltip) hovered else null
            if (nextText != entry.tooltipText || nextButton != entry.tooltipButton) {
                entry.tooltipText = nextText
                entry.tooltipButton = nextButton
                changed = true
            }
            if (autoExpandToolbar && entry.stripHover && !entry.expandedToolbar &&
                nowMs - entry.stripHoverSinceMs >= WindowChromeMetrics.extShowDelayMs
            ) {
                entry.expandedToolbar = true
                changed = true
            }
            if (entry.expandedToolbar && !entry.stripHover && entry.stripHideSinceMs >= 0 &&
                nowMs - entry.stripHideSinceMs >= WindowChromeMetrics.extHideDelayMs
            ) {
                entry.expandedToolbar = false
                entry.stripHideSinceMs = -1L
                changed = true
            }
            if (!autoExpandToolbar && entry.expandedToolbar) {
                entry.expandedToolbar = false
                changed = true
            }
            if (entry.adjusterLitUntilMs >= 0L && nowMs > entry.adjusterLitUntilMs) {
                entry.adjusterLitUntilMs = -1L
                changed = true
            }
        }
        return changed
    }

    // ------------------------------------------------------------------ 指针输入

    /** 指针悬停在某窗口上（归一化坐标 0..1，表面左上原点）；windowKey=null 或负坐标表示离开全部窗口。 */
    fun onPointerMove(windowKey: String?, normX: Float, normY: Float, nowMs: Long): WindowPointerAction {
        if (windowKey == null || normX < 0f || normY < 0f) {
            for (entry in entries) leavePointer(entry, nowMs)
            return WindowPointerAction.IGNORE
        }
        val entry = window(windowKey) ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        if (!operateMode) return WindowPointerAction.IGNORE
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val drag = entry.drag
        if (drag != null) {
            updateDrag(entry, drag, layout, normX, normY, nowMs)
            return WindowPointerAction.CHROME
        }
        val hit = layout.hitTest(x, y, entry.expandedToolbar, entry.locked, operate = true)
        val nextHover = hit.button?.takeIf { entry.isButtonEnabled(it) }
        if (nextHover != entry.hoveredButton) {
            entry.hoveredButton = nextHover
            entry.hoverButtonSinceMs = nowMs
            entry.tooltipText = null
            entry.tooltipButton = null
        }
        updateStripHover(entry, layout.strip.contains(x, y), nowMs)
        if (!entry.locked && (hit.kind == WindowHitKind.RESIZE || hit.kind == WindowHitKind.DPI_TRACK ||
                layout.dpiColumn.contains(x, y) || layout.resizeButton.contains(x, y))
        ) {
            entry.adjusterLitUntilMs = nowMs + WindowChromeMetrics.adjusterLightMs
        }
        return if (hit.kind == WindowHitKind.CONTENT) WindowPointerAction.CONTENT else WindowPointerAction.IGNORE
    }

    fun onPointerDown(windowKey: String?, normX: Float, normY: Float, nowMs: Long): WindowPointerAction {
        val entry = windowKey?.let { window(it) } ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        if (!operateMode) return WindowPointerAction.IGNORE
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val hit = layout.hitTest(x, y, entry.expandedToolbar, entry.locked, operate = true)
        if (hit.kind == WindowHitKind.BLANK) {
            blankDown = true
            return WindowPointerAction.BLANK
        }
        blankDown = false
        if (hit.kind == WindowHitKind.NONE) return WindowPointerAction.IGNORE
        activateInternal(entry.key, nowMs, WindowEventSource.USER)
        entry.tooltipText = null
        entry.tooltipButton = null
        when (hit.kind) {
            WindowHitKind.CONTENT -> {
                entry.pressedButton = null
                return WindowPointerAction.CONTENT
            }
            WindowHitKind.CARD -> {
                entry.pressedButton = null
                return WindowPointerAction.CHROME
            }
            WindowHitKind.CAPSULE_BUTTON, WindowHitKind.EXT_BUTTON -> {
                val button = hit.button ?: return WindowPointerAction.CHROME
                if (!entry.isButtonEnabled(button)) {
                    entry.pressedButton = null
                    return WindowPointerAction.CHROME
                }
                if (button == WindowChromeButton.MOVE) {
                    entry.pressedButton = null
                    startMoveDrag(entry, layout, normX, normY, nowMs)
                    return WindowPointerAction.CHROME
                }
                entry.pressedButton = button
                return WindowPointerAction.CHROME
            }
            WindowHitKind.RESIZE -> {
                entry.pressedButton = null
                if (!entry.locked && entry.capabilities.resizable) {
                    entry.drag = WindowDrag.Resize(
                        startNormX = normX,
                        startNormY = normY,
                        startWidthDp = entry.logicalWidthDp,
                        startHeightDp = entry.logicalHeightDp,
                        startSurfaceWidthDp = layout.surfaceWidth,
                        startSurfaceHeightDp = layout.surfaceHeight,
                        lastNormX = normX,
                        lastNormY = normY,
                        lastEmitMs = nowMs,
                    )
                }
                return WindowPointerAction.CHROME
            }
            WindowHitKind.DPI_TRACK -> {
                entry.pressedButton = null
                if (!entry.locked && entry.capabilities.dpiAdjustable) {
                    entry.drag = WindowDrag.Dpi(startDpi = entry.dpi, track = layout.dpiTrack, lastEmitMs = nowMs)
                    applyDpi(entry, dpiFromY(y, layout.dpiTrack), nowMs, emitEvent = false)
                }
                return WindowPointerAction.CHROME
            }
        }
    }

    fun onPointerUp(windowKey: String?, normX: Float, normY: Float, nowMs: Long): WindowPointerAction {
        if (blankDown) {
            blankDown = false
            if (operateMode) setOperateMode(false, nowMs, WindowEventSource.USER)
            return WindowPointerAction.BLANK
        }
        val entry = windowKey?.let { window(it) } ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val drag = entry.drag
        if (drag != null) {
            val latestLayout = entry.layout()
            finishDrag(entry, drag, latestLayout, normX, normY, nowMs)
            return WindowPointerAction.CHROME
        }
        val pressed = entry.pressedButton
        entry.pressedButton = null
        if (!operateMode) return WindowPointerAction.IGNORE
        if (pressed != null) {
            val hit = layout.hitTest(x, y, entry.expandedToolbar, entry.locked, operate = true)
            if ((hit.kind == WindowHitKind.CAPSULE_BUTTON || hit.kind == WindowHitKind.EXT_BUTTON) &&
                hit.button == pressed && entry.isButtonEnabled(pressed)
            ) {
                performButtonClick(entry, pressed, nowMs)
            }
            return WindowPointerAction.CHROME
        }
        return WindowPointerAction.CHROME
    }

    /** 指针在全部窗口之外按下（控制器射线未命中任何窗口）；操作态下抬起即退出操作模式。 */
    fun onOutsidePointerDown(nowMs: Long): WindowPointerAction {
        if (!operateMode) return WindowPointerAction.IGNORE
        blankDown = true
        return WindowPointerAction.BLANK
    }

    fun onOutsidePointerUp(nowMs: Long): WindowPointerAction {
        if (!blankDown) return WindowPointerAction.IGNORE
        blankDown = false
        if (operateMode) setOperateMode(false, nowMs, WindowEventSource.USER)
        return WindowPointerAction.BLANK
    }

    // ------------------------------------------------------------------ 公共状态修改（设置 / 插件）

    fun setLocked(key: String, locked: Boolean, nowMs: Long, source: WindowEventSource = WindowEventSource.USER): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked == locked) return false
        entry.locked = locked
        if (locked) {
            entry.axesEnabled = false
            entry.drag = null
            entry.adjusterLitUntilMs = -1L
        }
        entry.tooltipText = null
        entry.tooltipButton = null
        emit(WindowEventType.LOCK_CHANGED, entry, source)
        return true
    }

    fun setPlacement(key: String, mode: WindowPlacementMode, nowMs: Long, source: WindowEventSource = WindowEventSource.USER): Boolean {
        val entry = window(key) ?: return false
        return setPlacementInternal(entry, mode, source)
    }

    fun setFollowSettings(key: String, settings: FollowSettings, nowMs: Long, source: WindowEventSource = WindowEventSource.SETTINGS): Boolean {
        val entry = window(key) ?: return false
        if (entry.follow == settings) return false
        entry.follow = settings
        emit(WindowEventType.FOLLOW_SETTINGS_CHANGED, entry, source)
        pendingEffects += poseEffect(entry)
        return true
    }

    /**
     * 直接设置窗口位姿（坐标轴 Gizmo 拖拽 / 设置精确输入）。锁定位置时禁用；
     * 位置变化发 [WindowEventType.POSITION_CHANGED]，局部旋转变化额外发 [WindowEventType.ROTATION_CHANGED]。
     */
    fun setPose(key: String, pose: WindowPose, nowMs: Long, source: WindowEventSource = WindowEventSource.USER): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked) return false
        if (entry.pose == pose) return false
        val rotationChanged = entry.pose.localYawDeg != pose.localYawDeg ||
            entry.pose.localPitchDeg != pose.localPitchDeg ||
            entry.pose.localRollDeg != pose.localRollDeg
        entry.pose = pose
        pendingEffects += poseEffect(entry)
        if (rotationChanged) emit(WindowEventType.ROTATION_CHANGED, entry, source)
        emit(WindowEventType.POSITION_CHANGED, entry, source)
        return true
    }

    fun setDpi(key: String, dpi: Float, nowMs: Long, source: WindowEventSource = WindowEventSource.SETTINGS): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked || !entry.capabilities.dpiAdjustable) return false
        return applyDpi(entry, dpi, nowMs, emitEvent = true, source = source)
    }

    fun setLogicalSize(key: String, widthDp: Float, heightDp: Float, nowMs: Long, source: WindowEventSource = WindowEventSource.USER): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked || !entry.capabilities.resizable) return false
        val layout = entry.layout()
        val maxCardW = WindowChromeMetrics.maxTextureWidth / (entry.dpi * entry.lodScale).coerceAtLeast(0.01f) - WindowChromeMetrics.dpiColumnWidth
        val maxCardH = WindowChromeMetrics.maxTextureHeight / (entry.dpi * entry.lodScale).coerceAtLeast(0.01f) - WindowChromeMetrics.stripHeight
        val width = snapSize(widthDp.coerceIn(WindowChromeMetrics.minLogicalWidth, maxCardW.coerceAtLeast(WindowChromeMetrics.minLogicalWidth)))
        val height = snapSize(heightDp.coerceIn(WindowChromeMetrics.minLogicalHeight, maxCardH.coerceAtLeast(WindowChromeMetrics.minLogicalHeight)))
        if (width == entry.logicalWidthDp && height == entry.logicalHeightDp) return false
        entry.logicalWidthDp = width
        entry.logicalHeightDp = height
        refreshLodMetrics(entry)
        pendingEffects += geometryEffect(entry)
        emit(WindowEventType.SIZE_CHANGED, entry, source)
        return true
    }

    /** 引擎测得的窗口对眼睛张角反馈（≤10Hz 评估由 [WindowLodEvaluator] 节流）。 */
    fun updateLod(windowKey: String, angularDeg: Float, nowMs: Long): Boolean {
        val entry = window(windowKey) ?: return false
        val beforeTier = entry.lod.tier
        val beforeW = entry.lodTexWidth
        val beforeH = entry.lodTexHeight
        val changed = entry.lod.update(angularDeg, nowMs)
        entry.lodAngularDeg = angularDeg
        refreshLodMetrics(entry)
        if (changed != null || beforeTier != entry.lodTier || beforeW != entry.lodTexWidth || beforeH != entry.lodTexHeight) {
            emit(WindowEventType.LOD_CHANGED, entry, WindowEventSource.SYSTEM)
            pendingEffects += lodEffect(entry)
            return true
        }
        return false
    }

    fun events(): List<WindowEvent> = pendingEvents

    fun drainEvents(): List<WindowEvent> {
        val copy = pendingEvents.toList()
        pendingEvents.clear()
        return copy
    }

    fun effects(): List<WindowEffect> = pendingEffects

    fun drainEffects(): List<WindowEffect> {
        val copy = pendingEffects.toList()
        pendingEffects.clear()
        return copy
    }

    fun snapshot(key: String): WindowStateSnapshot? = window(key)?.let { snapshotOf(it) }

    /** 视觉状态签名（悬停/提示/工具栏/锁定/DPI/尺寸等）；宿主据此判断是否需要重绘合成帧。 */
    fun visualSignature(): Int {
        var h = operateMode.hashCode()
        h = h * 31 + (activeKey?.hashCode() ?: 0)
        h = h * 31 + showTitleInReadOnly.hashCode()
        h = h * 31 + theme.colors.id.hashCode()
        for (entry in entries) {
            h = h * 31 + entry.key.hashCode()
            h = h * 31 + entry.title.hashCode()
            h = h * 31 + entry.visible.hashCode()
            h = h * 31 + entry.locked.hashCode()
            h = h * 31 + (entry.dpi * 100f).roundToInt()
            h = h * 31 + (entry.logicalWidthDp * 10f).roundToInt()
            h = h * 31 + (entry.logicalHeightDp * 10f).roundToInt()
            h = h * 31 + (entry.hoveredButton?.ordinal ?: -1)
            h = h * 31 + (entry.pressedButton?.ordinal ?: -1)
            h = h * 31 + (entry.tooltipButton?.ordinal ?: -1)
            h = h * 31 + (entry.tooltipText?.hashCode() ?: 0)
            h = h * 31 + entry.expandedToolbar.hashCode()
            h = h * 31 + (entry.drag != null).hashCode()
            h = h * 31 + entry.adjusterLitUntilMs.hashCode()
            h = h * 31 + entry.axesEnabled.hashCode()
            h = h * 31 + entry.placement.hashCode()
            h = h * 31 + entry.lodTier.ordinal
            h = h * 31 + if (entry.drag is WindowDrag.Dpi) 1 else 0
        }
        return h
    }

    // ------------------------------------------------------------------ 内部实现

    private fun activateInternal(key: String, nowMs: Long, source: WindowEventSource) {
        if (activeKey == key) return
        activeKey = key
        lastActiveKey = key
        for (entry in entries) {
            emit(WindowEventType.ACTIVE_CHANGED, entry, source)
        }
    }

    private fun leavePointer(entry: WindowEntry, nowMs: Long) {
        entry.hoveredButton = null
        entry.tooltipText = null
        entry.tooltipButton = null
        entry.pressedButton = null
        if (entry.stripHover) {
            entry.stripHover = false
            entry.stripHideSinceMs = nowMs
        }
    }

    private fun updateStripHover(entry: WindowEntry, inside: Boolean, nowMs: Long) {
        if (inside == entry.stripHover) return
        entry.stripHover = inside
        if (inside) {
            entry.stripHoverSinceMs = nowMs
            entry.stripHideSinceMs = -1L
        } else {
            entry.stripHideSinceMs = nowMs
        }
    }

    private fun tooltipText(entry: WindowEntry, button: WindowChromeButton): String = when (button) {
        WindowChromeButton.SETTINGS -> "设置"
        WindowChromeButton.PLACEMENT -> if (entry.placement == WindowPlacementMode.FOLLOW_HEAD) {
            "跟随视线（点击切到世界坐标）"
        } else {
            "锁定世界坐标（点击切到跟随视线）"
        }
        WindowChromeButton.AXES -> "坐标轴"
        WindowChromeButton.LOCK -> if (entry.locked) "解除锁定" else "锁定位置"
        WindowChromeButton.MOVE -> if (entry.locked) "位置已锁定" else "按住拖动位置"
        WindowChromeButton.CLOSE -> "关闭"
    }

    private fun performButtonClick(entry: WindowEntry, button: WindowChromeButton, nowMs: Long) {
        entry.tooltipText = null
        entry.tooltipButton = null
        when (button) {
            WindowChromeButton.LOCK -> setLocked(entry.key, !entry.locked, nowMs, WindowEventSource.USER)
            WindowChromeButton.CLOSE -> closeWindow(entry, nowMs)
            WindowChromeButton.PLACEMENT -> {
                val next = if (entry.placement == WindowPlacementMode.WORLD) {
                    WindowPlacementMode.FOLLOW_HEAD
                } else {
                    WindowPlacementMode.WORLD
                }
                setPlacementInternal(entry, next, WindowEventSource.USER)
            }
            WindowChromeButton.AXES -> {
                if (entry.locked || !entry.capabilities.gizmoEnabled) return
                entry.axesEnabled = !entry.axesEnabled
                if (entry.axesEnabled && entry.placement == WindowPlacementMode.FOLLOW_HEAD) {
                    setPlacementInternal(entry, WindowPlacementMode.WORLD, WindowEventSource.USER)
                }
            }
            WindowChromeButton.SETTINGS -> entry.settingsOpen = !entry.settingsOpen
            WindowChromeButton.MOVE -> Unit
        }
    }

    private fun setPlacementInternal(entry: WindowEntry, mode: WindowPlacementMode, source: WindowEventSource): Boolean {
        if (entry.placement == mode) return false
        if (entry.locked) return false
        entry.placement = mode
        emit(WindowEventType.PLACEMENT_MODE_CHANGED, entry, source)
        pendingEffects += poseEffect(entry)
        return true
    }

    private fun closeWindow(entry: WindowEntry, nowMs: Long) {
        val key = entry.key
        val snapshot = snapshotOf(entry)
        sequence += 1
        pendingEvents += WindowEvent(
            type = WindowEventType.CLOSED,
            key = key,
            seq = sequence,
            source = WindowEventSource.USER,
            state = snapshot,
        )
        pendingEffects += WindowEffect.Close(key)
        entries.remove(entry)
        if (activeKey == key) {
            activeKey = entries.firstOrNull { it.visible }?.key
            if (activeKey != null) lastActiveKey = activeKey
            for (other in entries) {
                emit(WindowEventType.ACTIVE_CHANGED, other, WindowEventSource.SYSTEM)
            }
        }
        if (lastActiveKey == key) lastActiveKey = activeKey
    }

    // ---- 拖拽 ----

    private fun startMoveDrag(entry: WindowEntry, layout: WindowLayout, normX: Float, normY: Float, nowMs: Long) {
        if (entry.locked || !entry.capabilities.movable) return
        if (entry.placement == WindowPlacementMode.FOLLOW_HEAD) {
            // 跟随视线下按住拖动时先切到世界锁定，避免松手回弹
            entry.placement = WindowPlacementMode.WORLD
            emit(WindowEventType.PLACEMENT_MODE_CHANGED, entry, WindowEventSource.USER)
            pendingEffects += poseEffect(entry)
        }
        entry.drag = WindowDrag.Move(
            startNormX = normX,
            startNormY = normY,
            startPose = entry.pose,
            surfaceWidthDp = layout.surfaceWidth,
            surfaceHeightDp = layout.surfaceHeight,
            lastEmitMs = nowMs,
        )
        entry.stripHover = false
    }

    private fun updateDrag(entry: WindowEntry, drag: WindowDrag, layout: WindowLayout, normX: Float, normY: Float, nowMs: Long) {
        when (drag) {
            is WindowDrag.Move -> {
                val dxDp = (normX - drag.startNormX) * drag.surfaceWidthDp
                val dyDp = (normY - drag.startNormY) * drag.surfaceHeightDp
                val azimuth = drag.startPose.azimuthDeg + dxDp * WindowChromeMetrics.moveAzimuthDegPerDp
                val radius = (drag.startPose.radiusMeters - dyDp * WindowChromeMetrics.moveRadiusMetersPerDp)
                    .coerceIn(WindowChromeMetrics.minRadiusMeters, WindowChromeMetrics.maxRadiusMeters)
                entry.pose = drag.startPose.copy(azimuthDeg = azimuth, radiusMeters = radius)
                if (nowMs - drag.lastEmitMs >= WindowChromeMetrics.dragEmitIntervalMs) {
                    drag.lastEmitMs = nowMs
                    pendingEffects += poseEffect(entry)
                }
            }
            is WindowDrag.Resize -> {
                drag.accumWidthDp += (normX - drag.lastNormX) * drag.startSurfaceWidthDp
                drag.accumHeightDp += (normY - drag.lastNormY) * drag.startSurfaceHeightDp
                drag.lastNormX = normX
                drag.lastNormY = normY
                val maxCardW = WindowChromeMetrics.maxTextureWidth / (entry.dpi * entry.lodScale).coerceAtLeast(0.01f) -
                    WindowChromeMetrics.dpiColumnWidth
                val maxCardH = WindowChromeMetrics.maxTextureHeight / (entry.dpi * entry.lodScale).coerceAtLeast(0.01f) -
                    WindowChromeMetrics.stripHeight
                val width = snapSize(
                    (drag.startWidthDp + drag.accumWidthDp)
                        .coerceIn(WindowChromeMetrics.minLogicalWidth, maxCardW.coerceAtLeast(WindowChromeMetrics.minLogicalWidth)),
                )
                val height = snapSize(
                    (drag.startHeightDp + drag.accumHeightDp)
                        .coerceIn(WindowChromeMetrics.minLogicalHeight, maxCardH.coerceAtLeast(WindowChromeMetrics.minLogicalHeight)),
                )
                if (width != entry.logicalWidthDp || height != entry.logicalHeightDp) {
                    entry.logicalWidthDp = width
                    entry.logicalHeightDp = height
                    refreshLodMetrics(entry)
                    if (nowMs - drag.lastEmitMs >= WindowChromeMetrics.dragEmitIntervalMs) {
                        drag.lastEmitMs = nowMs
                        pendingEffects += geometryEffect(entry)
                    }
                }
            }
            is WindowDrag.Dpi -> {
                val yDp = normY * layout.surfaceHeight
                val target = dpiFromY(yDp, drag.track)
                if (applyDpi(entry, target, nowMs, emitEvent = false, throttle = true)) {
                    drag.lastEmitMs = nowMs
                }
            }
        }
    }

    private fun finishDrag(entry: WindowEntry, drag: WindowDrag, layout: WindowLayout, normX: Float, normY: Float, nowMs: Long) {
        when (drag) {
            is WindowDrag.Move -> {
                val dxDp = (normX - drag.startNormX) * drag.surfaceWidthDp
                val dyDp = (normY - drag.startNormY) * drag.surfaceHeightDp
                val azimuth = drag.startPose.azimuthDeg + dxDp * WindowChromeMetrics.moveAzimuthDegPerDp
                val radius = (drag.startPose.radiusMeters - dyDp * WindowChromeMetrics.moveRadiusMetersPerDp)
                    .coerceIn(WindowChromeMetrics.minRadiusMeters, WindowChromeMetrics.maxRadiusMeters)
                entry.pose = drag.startPose.copy(azimuthDeg = azimuth, radiusMeters = radius)
                entry.drag = null
                pendingEffects += poseEffect(entry)
                emit(WindowEventType.POSITION_CHANGED, entry, WindowEventSource.USER)
            }
            is WindowDrag.Resize -> {
                entry.drag = null
                pendingEffects += geometryEffect(entry)
                emit(WindowEventType.SIZE_CHANGED, entry, WindowEventSource.USER)
            }
            is WindowDrag.Dpi -> {
                val yDp = normY * layout.surfaceHeight
                applyDpi(entry, dpiFromY(yDp, drag.track), nowMs, emitEvent = false, throttle = false)
                entry.drag = null
                pendingEffects += geometryEffect(entry)
                emit(WindowEventType.DPI_CHANGED, entry, WindowEventSource.USER)
            }
        }
    }

    private fun dpiFromY(yDp: Float, track: WindowRect): Float {
        val ratio = (1f - (yDp - track.y) / track.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val raw = WindowChromeMetrics.dpiMin + ratio * (WindowChromeMetrics.dpiMax - WindowChromeMetrics.dpiMin)
        val steps = ((raw - WindowChromeMetrics.dpiMin) / WindowChromeMetrics.dpiStep).roundToInt()
        val snapped = WindowChromeMetrics.dpiMin + steps * WindowChromeMetrics.dpiStep
        return (snapped * 100f).roundToInt() / 100f
    }

    private fun applyDpi(
        entry: WindowEntry,
        dpi: Float,
        nowMs: Long,
        emitEvent: Boolean,
        source: WindowEventSource = WindowEventSource.USER,
        throttle: Boolean = false,
    ): Boolean {
        val clamped = snapDpi(dpi.coerceIn(WindowChromeMetrics.dpiMin, WindowChromeMetrics.dpiMax))
        if (clamped == entry.dpi) return false
        entry.dpi = clamped
        refreshLodMetrics(entry)
        if (throttle) {
            val drag = entry.drag
            if (drag is WindowDrag.Dpi && nowMs - drag.lastEmitMs < WindowChromeMetrics.dragEmitIntervalMs) {
                return false
            }
        }
        pendingEffects += geometryEffect(entry)
        if (emitEvent) emit(WindowEventType.DPI_CHANGED, entry, source)
        return true
    }

    private fun snapSize(value: Float): Float {
        val step = WindowChromeMetrics.sizeSnapDp
        return (value / step).roundToInt() * step
    }

    private fun snapDpi(value: Float): Float {
        val steps = ((value - WindowChromeMetrics.dpiMin) / WindowChromeMetrics.dpiStep).roundToInt()
        val snapped = WindowChromeMetrics.dpiMin + steps * WindowChromeMetrics.dpiStep
        return (snapped * 100f).roundToInt() / 100f
    }

    private fun refreshLodMetrics(entry: WindowEntry) {
        val config = entry.lod.config
        val forced = config.forceTier
        val effectiveTier = when {
            !config.enabled -> LodTier.HIGH
            forced != null -> forced
            else -> entry.lod.tier
        }
        val scale = if (!config.enabled) 1.0f else WindowLodMath.scaleFor(effectiveTier, config)
        val layout = entry.layout()
        val tex = WindowLodMath.textureSize(layout.surfaceWidth, layout.surfaceHeight, entry.dpi, scale)
        entry.lodTier = effectiveTier
        entry.lodScale = scale
        entry.lodTexWidth = tex.first
        entry.lodTexHeight = tex.second
    }

    private fun geometryEffect(entry: WindowEntry): WindowEffect.Geometry {
        val layout = entry.layout()
        return WindowEffect.Geometry(
            windowKey = entry.key,
            surfaceWidthDp = layout.surfaceWidth,
            surfaceHeightDp = layout.surfaceHeight,
            cardWidthDp = layout.cardWidth,
            cardHeightDp = layout.cardHeight,
            dpi = entry.dpi,
            widthMetersAtDpi1 = entry.declaration.widthMetersAtDpi1,
        )
    }

    private fun poseEffect(entry: WindowEntry): WindowEffect.Pose =
        WindowEffect.Pose(entry.key, entry.pose, entry.placement, entry.follow)

    private fun lodEffect(entry: WindowEntry): WindowEffect.Lod =
        WindowEffect.Lod(entry.key, entry.lodTier, entry.lodScale, entry.lodTexWidth, entry.lodTexHeight)

    private fun snapshotOf(entry: WindowEntry): WindowStateSnapshot {
        val config = entry.declaration.lod
        return WindowStateSnapshot(
            operateMode = operateMode,
            activeKey = activeKey,
            locked = entry.locked,
            placementMode = entry.placement,
            worldTransform = entry.pose.toWorldTransform(),
            logicalSize = WindowSize(entry.logicalWidthDp, entry.logicalHeightDp),
            dpi = entry.dpi,
            widthMeters = WindowLodMath.physicalWidthMeters(entry.declaration.widthMetersAtDpi1, entry.dpi),
            lod = WindowLodState(
                tier = entry.lodTier,
                texWidth = entry.lodTexWidth,
                texHeight = entry.lodTexHeight,
                angularDeg = entry.lodAngularDeg,
                auto = config.enabled && config.forceTier == null,
            ),
            follow = entry.follow,
            capabilities = entry.capabilities,
            visible = entry.visible,
        )
    }

    private fun emit(type: WindowEventType, entry: WindowEntry, source: WindowEventSource) {
        sequence += 1
        pendingEvents += WindowEvent(
            type = type,
            key = entry.key,
            seq = sequence,
            source = source,
            state = snapshotOf(entry),
        )
    }
}
