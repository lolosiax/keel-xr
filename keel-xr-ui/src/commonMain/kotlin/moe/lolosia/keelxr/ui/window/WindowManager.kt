package moe.lolosia.keelxr.ui.window

import kotlin.math.PI
import kotlin.math.roundToInt
import moe.lolosia.keelxr.api.FollowSettings
import moe.lolosia.keelxr.api.LodTier
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEvent
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowFrame
import moe.lolosia.keelxr.api.WindowLodState
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.WindowStateSnapshot
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

/**
 * 窗口管理器：全局交互/只读模式 / 唯一激活窗口 / 每窗口的锁定、DPI、尺寸、缩放与极坐标移动、tooltip、
 * 扩展工具栏计时以及 LOD 评估；输出快照事件（[WindowEvent]）与宿主副作用（[WindowEffect]）。
 *
 * 所有时间由调用方传入 `nowMs`，状态机无内部时钟，便于确定性单测与预览。
 */
class WindowManager(initialTheme: VrcTheme = VrcTheme(VrcColorSchemePresets.default)) {

    var theme: VrcTheme = initialTheme
        private set
    /** 全局系统主题配色 id；空串表示内置默认（蓝白云母）。 */
    var themeId: String = ""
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
    private val closedStates: MutableMap<String, WindowPersistedState> = mutableMapOf()
    private var lastActiveKey: String? = null
    private var sequence: Long = 0L
    private var blankDown: Boolean = false
    private var blankDownPointer: Int = 0

    fun windows(): List<WindowEntry> = entries

    fun window(key: String): WindowEntry? = entries.firstOrNull { it.key == key }

    fun addWindow(
        declaration: WindowDeclaration,
        initialPose: WindowPose = defaultPose(declaration),
        initialLocked: Boolean = false,
        initialOpacity: Float = declaration.opacity,
    ): WindowEntry {
        val entry = WindowEntry(declaration, initialPose, initialLocked, initialOpacity)
        entries.add(entry)
        refreshLodMetrics(entry)
        pendingEffects += geometryEffect(entry)
        pendingEffects += poseEffect(entry)
        pendingEffects += lodEffect(entry)
        if (entry.opacity != 1f) pendingEffects += WindowEffect.Opacity(entry.key, entry.opacity)
        return entry
    }

    /** 声明默认位姿：优先声明里的初始极坐标/旋转字段，缺省沿用历史默认值。 */
    private fun defaultPose(declaration: WindowDeclaration): WindowPose = WindowPose(
        azimuthDeg = declaration.azimuthDeg ?: 0f,
        radiusMeters = declaration.radiusMeters ?: declaration.follow.distance.coerceAtLeast(0.5f),
        heightMeters = declaration.heightMeters ?: WindowChromeMetrics.defaultHeightMeters,
        localYawDeg = declaration.yawDeg,
        localPitchDeg = declaration.pitchDeg,
        localRollDeg = declaration.rollDeg,
    )

    fun removeWindow(key: String) {
        val entry = window(key) ?: return
        entries.remove(entry)
        if (activeKey == key) activeKey = null
        if (lastActiveKey == key) lastActiveKey = null
    }

    /** 最近一次通过窗口边框关闭前的最终状态（含 closed=true）；未关闭过返回 null。 */
    fun lastClosedState(key: String): WindowPersistedState? = closedStates[key]

    /** 设置对话框当前归属窗口（模态，全局唯一）；null 表示未打开。 */
    private fun settingsOwner(): WindowEntry? = entries.firstOrNull { it.settingsOpen }

    fun isSettingsModalOpen(): Boolean = settingsOwner() != null

    /** Overlay 不透明度（0.3~1.0）；供设置对话框/持久化恢复/外部控制使用。 */
    fun setOpacity(key: String, opacity: Float): Boolean {
        val entry = window(key) ?: return false
        val clamped = ((opacity.coerceIn(0.3f, 1.0f) * 100f).roundToInt() / 100f)
        if (clamped == entry.opacity) return false
        entry.opacity = clamped
        pendingEffects += WindowEffect.Opacity(key, clamped)
        return true
    }

    /** 显示/隐藏窗口（外部插件经宿主 API 控制；会发出 Visibility 效果）。 */
    fun setVisible(key: String, visible: Boolean): Boolean {
        val entry = window(key) ?: return false
        if (entry.visible == visible) return false
        entry.visible = visible
        pendingEffects += WindowEffect.Visibility(key, visible)
        return true
    }

    /** 关闭设置对话框（Esc/外部请求）；返回是否存在打开的对话框。 */
    fun closeSettings(nowMs: Long = 0L): Boolean {
        var closed = false
        for (entry in entries) {
            if (entry.settingsOpen) {
                entry.settingsOpen = false
                entry.hoveredSettings = null
                closed = true
            }
        }
        return closed
    }

    fun setTheme(value: VrcTheme) {
        theme = value
        themeId = VrcColorSchemePresets.byId(value.colors.id)?.id.orEmpty()
    }

    /** 切换系统主题（空串恢复默认）；所有未单独指定主题的窗口跟随变化。 */
    fun applyThemeId(id: String): Boolean {
        val normalized = id.takeIf { it.isNotBlank() && VrcColorSchemePresets.byId(it) != null }.orEmpty()
        if (normalized == themeId) return false
        themeId = normalized
        theme = VrcTheme(VrcColorSchemePresets.byId(normalized) ?: VrcColorSchemePresets.default)
        return true
    }

    /** 给单个窗口指定主题配色；空串表示自动跟随系统主题。 */
    fun setWindowThemeId(key: String, themeId: String): Boolean {
        val entry = window(key) ?: return false
        val normalized = themeId.takeIf { it.isNotBlank() && VrcColorSchemePresets.byId(it) != null }.orEmpty()
        if (entry.declaration.themeId == normalized) return false
        entry.declaration = entry.declaration.copy(themeId = normalized)
        return true
    }

    fun systemThemeLabel(): String =
        VrcColorSchemePresets.byId(themeId)?.displayName ?: "自动（${VrcColorSchemePresets.default.displayName}）"

    private fun cycleThemeId(current: String): String {
        val ids = listOf("") + VrcColorSchemePresets.all.map { it.id }
        val index = ids.indexOf(current)
        return ids[(index + 1).mod(ids.size)]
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
            entry.hoveredSettings = null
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

    /** 是否存在可见窗口；无可见窗口时不允许停留在操作模式。 */
    fun hasVisibleWindow(): Boolean = entries.any { it.visible }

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

    /** 只读态冻结：内容事件与键盘只在操作模式、非设置模态且为激活窗口时路由。 */
    fun canRouteContent(windowKey: String): Boolean =
        operateMode && !isSettingsModalOpen() && entries.any { it.key == windowKey && it.visible }

    fun keyboardTargetKey(): String? = if (operateMode && !isSettingsModalOpen()) activeKey else null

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
    fun onPointerMove(
        windowKey: String?,
        normX: Float,
        normY: Float,
        nowMs: Long,
        pointer: Int = 0,
    ): WindowPointerAction {
        if (windowKey == null || normX < 0f || normY < 0f) {
            for (entry in entries) {
                leavePointer(entry, nowMs)
                entry.hoveredSettings = null
            }
            return WindowPointerAction.IGNORE
        }
        val entry = window(windowKey) ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        if (!operateMode) return WindowPointerAction.IGNORE
        val owner = settingsOwner()
        if (owner != null) {
            if (owner.key != windowKey) {
                owner.hoveredSettings = null
                return WindowPointerAction.IGNORE
            }
            val modalLayout = entry.layout()
            val sx = normX * modalLayout.surfaceWidth
            val sy = normY * modalLayout.surfaceHeight
            val settings = WindowSettingsLayout.compute(entry, this)
            entry.hoveredSettings = settings.hit(sx, sy)?.first
            return WindowPointerAction.IGNORE
        }
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val drag = entry.drag
        if (drag != null) {
            // 拖拽归属单个指针；另一指针移动不得干扰进行中的窗口移动/缩放
            if (entry.dragPointer != pointer) return WindowPointerAction.IGNORE
            updateDrag(entry, drag, layout, normX, normY, nowMs)
            return WindowPointerAction.CHROME
        }
        val hit = hitTestWindow(entry, layout, x, y)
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

    fun onPointerDown(
        windowKey: String?,
        normX: Float,
        normY: Float,
        nowMs: Long,
        pointer: Int = 0,
    ): WindowPointerAction {
        val entry = windowKey?.let { window(it) } ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        if (!operateMode) return WindowPointerAction.IGNORE
        if (entry.drag != null && entry.dragPointer != pointer) return WindowPointerAction.IGNORE
        val modalOwner = settingsOwner()
        if (modalOwner != null) {
            if (modalOwner.key != windowKey) return WindowPointerAction.IGNORE
            val modalLayout = entry.layout()
            val sx = normX * modalLayout.surfaceWidth
            val sy = normY * modalLayout.surfaceHeight
            val settings = WindowSettingsLayout.compute(entry, this)
            val settingsHit = settings.hit(sx, sy)
            entry.hoveredSettings = settingsHit?.first
            if (settingsHit != null) {
                activateInternal(entry.key, nowMs, WindowEventSource.USER)
                applySettingsAction(entry, settingsHit.first, settingsHit.second, nowMs)
                return WindowPointerAction.CHROME
            }
            return WindowPointerAction.IGNORE
        }
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val hit = hitTestWindow(entry, layout, x, y)
        if (hit.kind == WindowHitKind.BLANK) {
            blankDown = true
            blankDownPointer = pointer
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
                    entry.dragPointer = pointer
                    return WindowPointerAction.CHROME
                }
                entry.pressedButton = button
                entry.pressedButtonPointer = pointer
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
                    entry.dragPointer = pointer
                }
                return WindowPointerAction.CHROME
            }
            WindowHitKind.DPI_TRACK -> {
                entry.pressedButton = null
                if (!entry.locked && entry.capabilities.dpiAdjustable) {
                    entry.drag = WindowDrag.Dpi(
                        startDpi = entry.dpi,
                        track = layout.dpiTrack,
                        surfaceHeightDp = layout.surfaceHeight,
                        lastEmitMs = nowMs,
                    )
                    entry.dragPointer = pointer
                    applyDpi(entry, dpiFromY(y, layout.dpiTrack), nowMs, emitEvent = false)
                }
                return WindowPointerAction.CHROME
            }
        }
    }

    fun onPointerUp(
        windowKey: String?,
        normX: Float,
        normY: Float,
        nowMs: Long,
        pointer: Int = 0,
    ): WindowPointerAction {
        val modalOwner = settingsOwner()
        if (modalOwner != null) {
            return if (windowKey == modalOwner.key) WindowPointerAction.CHROME else WindowPointerAction.IGNORE
        }
        if (blankDown) {
            if (blankDownPointer != pointer) return WindowPointerAction.IGNORE
            blankDown = false
            // 窗口内空白区点击不再退出交互态：只读/交互切换只由轮盘槽位控制
            return WindowPointerAction.BLANK
        }
        val entry = windowKey?.let { window(it) } ?: return WindowPointerAction.IGNORE
        if (!entry.visible) return WindowPointerAction.IGNORE
        val layout = entry.layout()
        val x = normX * layout.surfaceWidth
        val y = normY * layout.surfaceHeight
        val drag = entry.drag
        if (drag != null) {
            if (entry.dragPointer != pointer) return WindowPointerAction.IGNORE
            val latestLayout = entry.layout()
            finishDrag(entry, drag, latestLayout, normX, normY, nowMs)
            return WindowPointerAction.CHROME
        }
        val pressed = entry.pressedButton
        if (pressed != null) {
            if (entry.pressedButtonPointer != pointer) return WindowPointerAction.IGNORE
            entry.pressedButton = null
        }
        if (!operateMode) return WindowPointerAction.IGNORE
        if (pressed != null) {
            val hit = hitTestWindow(entry, layout, x, y)
            if ((hit.kind == WindowHitKind.CAPSULE_BUTTON || hit.kind == WindowHitKind.EXT_BUTTON) &&
                hit.button == pressed && entry.isButtonEnabled(pressed)
            ) {
                performButtonClick(entry, pressed, nowMs)
            }
            return WindowPointerAction.CHROME
        }
        return WindowPointerAction.CHROME
    }

    /** 指针在全部窗口之外按下（控制器射线未命中任何窗口）；点击窗口外不再退出交互态。 */
    fun onOutsidePointerDown(nowMs: Long, pointer: Int = 0): WindowPointerAction {
        if (!operateMode || isSettingsModalOpen()) return WindowPointerAction.IGNORE
        blankDown = true
        blankDownPointer = pointer
        return WindowPointerAction.BLANK
    }

    fun onOutsidePointerUp(nowMs: Long, pointer: Int = 0): WindowPointerAction {
        if (!blankDown || blankDownPointer != pointer || isSettingsModalOpen()) return WindowPointerAction.IGNORE
        blankDown = false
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

    fun setPlacement(
        key: String,
        mode: WindowPlacementMode,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.USER,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        return setPlacementInternal(entry, mode, source, force)
    }

    fun setFollowSettings(
        key: String,
        settings: FollowSettings,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.SETTINGS,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked && !force) return false
        if (entry.follow == settings) return false
        entry.follow = settings
        emit(WindowEventType.FOLLOW_SETTINGS_CHANGED, entry, source)
        pendingEffects += poseEffect(entry)
        return true
    }

    /** 物理宽度（dpi=1 时的卡片宽度，米）；设置对话框精确输入。锁定时禁用。 */
    fun setWidthMetersAtDpi1(
        key: String,
        value: Float,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.SETTINGS,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked && !force) return false
        val clamped = ((value.coerceIn(WindowChromeMetrics.minPhysicalWidthMeters, WindowChromeMetrics.maxPhysicalWidthMeters) * 100f).roundToInt() / 100f)
        if (clamped == entry.widthMetersAtDpi1) return false
        val ratio = clamped / entry.widthMetersAtDpi1.coerceAtLeast(0.01f)
        entry.widthMetersAtDpi1 = clamped
        entry.logicalWidthDp = snapSize(entry.logicalWidthDp * ratio).coerceAtLeast(WindowChromeMetrics.minLogicalWidth)
        entry.logicalHeightDp = snapSize(entry.logicalHeightDp * ratio).coerceAtLeast(WindowChromeMetrics.minLogicalHeight)
        refreshLodMetrics(entry)
        pendingEffects += geometryEffect(entry)
        emit(WindowEventType.SIZE_CHANGED, entry, source)
        return true
    }

    /** 覆盖分辨率分档（null = 自动按张角）；供设置对话框或插件强制低/中/高。 */
    fun setLodOverride(key: String, tier: LodTier?, nowMs: Long, source: WindowEventSource = WindowEventSource.SETTINGS): Boolean {
        val entry = window(key) ?: return false
        if (entry.forceLodTierOverride == tier) return false
        entry.forceLodTierOverride = tier
        refreshLodMetrics(entry)
        pendingEffects += lodEffect(entry)
        emit(WindowEventType.LOD_CHANGED, entry, source)
        return true
    }

    /**
     * 直接设置窗口位姿（坐标轴 Gizmo 拖拽 / 设置精确输入）。锁定位置时禁用；
     * 位置变化发 [WindowEventType.POSITION_CHANGED]，局部旋转变化额外发 [WindowEventType.ROTATION_CHANGED]。
     */
    fun setPose(
        key: String,
        pose: WindowPose,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.USER,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked && !force) return false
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

    fun setDpi(
        key: String,
        dpi: Float,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.SETTINGS,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (!force && (entry.locked || !entry.capabilities.dpiAdjustable)) return false
        return applyDpi(entry, dpi, nowMs, emitEvent = true, source = source)
    }

    fun setLogicalSize(
        key: String,
        widthDp: Float,
        heightDp: Float,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.USER,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (!force && (entry.locked || !entry.capabilities.resizable)) return false
        val layout = entry.layout()
        // 逻辑尺寸上限只按 DPI 与物理宽度上限计算，不随 LOD/基础增益变化：
        // 否则同一窗口在 HIGH 档会被夹得比初始尺寸还小（拖拽松手瞬移变小、无法再放大）。
        // 实际栅格超出 2560×1600 时由 WindowLodMath.textureSize 统一降采样兜底。
        val maxCardW = minOf(
            WindowChromeMetrics.maxTextureWidth / entry.dpi.coerceAtLeast(0.01f) - WindowChromeMetrics.dpiColumnWidth,
            WindowChromeMetrics.maxPhysicalWidthMeters * entry.baseDpPerMeter / entry.dpi.coerceAtLeast(0.01f),
        )
        val maxCardH = WindowChromeMetrics.maxTextureHeight / entry.dpi.coerceAtLeast(0.01f) - WindowChromeMetrics.stripHeight
        val width = snapSize(widthDp.coerceIn(WindowChromeMetrics.minLogicalWidth, maxCardW.coerceAtLeast(WindowChromeMetrics.minLogicalWidth)))
        val height = snapSize(heightDp.coerceIn(WindowChromeMetrics.minLogicalHeight, maxCardH.coerceAtLeast(WindowChromeMetrics.minLogicalHeight)))
        if (width == entry.logicalWidthDp && height == entry.logicalHeightDp) return false
        entry.logicalWidthDp = width
        entry.logicalHeightDp = height
        // 物理宽度随 dp 尺寸变化，保持当前 DPI 下 dp/米 密度不变
        entry.widthMetersAtDpi1 = (width * entry.dpi / entry.baseDpPerMeter)
            .coerceIn(WindowChromeMetrics.minPhysicalWidthMeters, WindowChromeMetrics.maxPhysicalWidthMeters)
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
        var h = themeId.hashCode()
        h = h * 31 + operateMode.hashCode()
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
            h = h * 31 + autoExpandToolbar.hashCode()
            h = h * 31 + entry.settingsOpen.hashCode()
            h = h * 31 + (entry.hoveredSettings?.ordinal ?: -1)
            h = h * 31 + (entry.forceLodTierOverride?.ordinal ?: -1)
            h = h * 31 + entry.declaration.frame.ordinal
            h = h * 31 + entry.declaration.background.ordinal
            h = h * 31 + entry.declaration.themeId.hashCode()
            h = h * 31 + ((entry.declaration.backgroundOpacity ?: -1f) * 100f).roundToInt()
            h = h * 31 + entry.capabilities.hashCode()
            h = h * 31 + (entry.widthMetersAtDpi1 * 100f).roundToInt()
            h = h * 31 + (entry.opacity * 100f).roundToInt()
            h = h * 31 + (entry.resolutionScale * 100f).roundToInt()
            h = h * 31 + entry.follow.hashCode()
            h = h * 31 + (entry.pose.azimuthDeg * 100f).roundToInt()
            h = h * 31 + (entry.pose.radiusMeters * 1000f).roundToInt()
            h = h * 31 + (entry.pose.heightMeters * 1000f).roundToInt()
            h = h * 31 + (entry.pose.localYawDeg * 10f).roundToInt()
            h = h * 31 + (entry.pose.localPitchDeg * 10f).roundToInt()
            h = h * 31 + (entry.pose.localRollDeg * 10f).roundToInt()
            h = h * 31 + entry.lodAngularDeg.roundToInt()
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

    /** 非 BASELINE 边框不参与控件命中（无控件纯表面只响应内容/卡片，避免透明控件被误点）。 */
    private fun hitTestWindow(entry: WindowEntry, layout: WindowLayout, x: Float, y: Float): WindowHit =
        if (entry.declaration.frame == WindowFrame.BASELINE) {
            layout.hitTest(x, y, entry.expandedToolbar, entry.locked, operate = true)
        } else {
            when {
                layout.content.contains(x, y) -> WindowHit.Content
                layout.card.contains(x, y) -> WindowHit.Card
                else -> WindowHit.None
            }
        }

    private fun leavePointer(entry: WindowEntry, nowMs: Long) {
        entry.hoveredButton = null
        entry.tooltipText = null
        entry.tooltipButton = null
        entry.pressedButton = null
        entry.hoveredSettings = null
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
            WindowChromeButton.SETTINGS -> {
                if (!entry.settingsOpen) {
                    for (other in entries) {
                        other.settingsOpen = false
                        other.hoveredSettings = null
                    }
                    entry.settingsOpen = true
                    entry.hoveredSettings = null
                    entry.stripHover = false
                    entry.stripHideSinceMs = -1L
                } else {
                    entry.settingsOpen = false
                    entry.hoveredSettings = null
                }
            }
            WindowChromeButton.MOVE -> Unit
        }
    }

    // ---- 设置对话框动作（设计文档 §6.7） ----

    private fun applySettingsAction(entry: WindowEntry, id: WindowSettingsId, part: Int, nowMs: Long) {
        val settings = WindowSettingsLayout.compute(entry, this)
        val item = settings.item(id) ?: return
        if (!item.enabled) return
        val sign = if (part == 2) 1f else -1f
        val source = WindowEventSource.SETTINGS
        when (id) {
            WindowSettingsId.SHOW_TITLE -> setShowTitleInReadOnly(!showTitleInReadOnly)
            WindowSettingsId.AUTO_EXPAND -> setAutoExpandToolbar(!autoExpandToolbar)
            WindowSettingsId.OPACITY -> setOpacity(entry.key, entry.opacity + sign * 0.05f)
            WindowSettingsId.SYSTEM_THEME -> applyThemeId(cycleThemeId(themeId))
            WindowSettingsId.WINDOW_THEME -> setWindowThemeId(entry.key, cycleThemeId(entry.declaration.themeId))
            WindowSettingsId.PLACEMENT -> setPlacementInternal(
                entry,
                if (entry.placement == WindowPlacementMode.WORLD) WindowPlacementMode.FOLLOW_HEAD else WindowPlacementMode.WORLD,
                source,
            )
            WindowSettingsId.KEEP_HORIZON -> setFollowSettings(
                entry.key,
                entry.follow.copy(keepHorizon = !entry.follow.keepHorizon),
                nowMs,
                source,
            )
            WindowSettingsId.CURVED -> setFollowSettings(
                entry.key,
                entry.follow.copy(curvedSurface = !entry.follow.curvedSurface),
                nowMs,
                source,
            )
            WindowSettingsId.CURVE_RADIUS -> setFollowSettings(
                entry.key,
                entry.follow.copy(
                    curveRadius = (((entry.follow.curveRadius + sign * 0.5f).coerceIn(2f, 12f)) * 2f).roundToInt() / 2f,
                ),
                nowMs,
                source,
            )
            WindowSettingsId.FOLLOW_DISTANCE -> setFollowSettings(
                entry.key,
                entry.follow.copy(
                    distance = (((entry.follow.distance + sign * 0.1f).coerceIn(0.5f, 3f)) * 100f).roundToInt() / 100f,
                ),
                nowMs,
                source,
            )
            WindowSettingsId.POS_X, WindowSettingsId.POS_Y, WindowSettingsId.POS_Z -> {
                val world = entry.pose.toWorldTransform()
                val step = 0.05f * sign
                val next = when (id) {
                    WindowSettingsId.POS_X -> entry.pose.withWorldPosition(world.x + step, world.y, world.z)
                    WindowSettingsId.POS_Y -> entry.pose.withWorldPosition(world.x, world.y + step, world.z)
                    else -> entry.pose.withWorldPosition(world.x, world.y, world.z + step)
                }
                setPose(entry.key, next, nowMs, source)
            }
            WindowSettingsId.ROT_YAW, WindowSettingsId.ROT_PITCH, WindowSettingsId.ROT_ROLL -> {
                val step = 5f * sign
                val next = when (id) {
                    WindowSettingsId.ROT_YAW -> entry.pose.copy(localYawDeg = normalizeAngleDeg(entry.pose.localYawDeg + step))
                    WindowSettingsId.ROT_PITCH -> entry.pose.copy(localPitchDeg = normalizeAngleDeg(entry.pose.localPitchDeg + step))
                    else -> entry.pose.copy(localRollDeg = normalizeAngleDeg(entry.pose.localRollDeg + step))
                }
                setPose(entry.key, next, nowMs, source)
            }
            WindowSettingsId.LOGICAL_WIDTH -> setLogicalSize(
                entry.key,
                entry.logicalWidthDp + 40f * sign,
                entry.logicalHeightDp,
                nowMs,
                source,
            )
            WindowSettingsId.LOGICAL_HEIGHT -> setLogicalSize(
                entry.key,
                entry.logicalWidthDp,
                entry.logicalHeightDp + 40f * sign,
                nowMs,
                source,
            )
            WindowSettingsId.WIDTH_METERS -> setWidthMetersAtDpi1(entry.key, entry.widthMetersAtDpi1 + 0.05f * sign, nowMs, source)
            WindowSettingsId.DPI -> setDpi(entry.key, entry.dpi + 0.05f * sign, nowMs, source)
            WindowSettingsId.LOD_TIER -> {
                val next = when (entry.forceLodTierOverride) {
                    null -> LodTier.LOW
                    LodTier.LOW -> LodTier.MEDIUM
                    LodTier.MEDIUM -> LodTier.HIGH
                    LodTier.HIGH -> null
                }
                setLodOverride(entry.key, next, nowMs, source)
            }
            WindowSettingsId.RESOLUTION_SCALE -> setResolutionScale(
                entry.key,
                entry.resolutionScale + 0.25f * sign,
                nowMs,
                source,
            )
            WindowSettingsId.RESET -> resetToDefaults(entry, nowMs)
            WindowSettingsId.CLOSE -> {
                entry.settingsOpen = false
                entry.hoveredSettings = null
            }
        }
    }

    /** 重置该窗口的位姿、旋转、放置/跟随、尺寸、DPI、物理宽度与分档覆盖到声明默认值。 */
    private fun resetToDefaults(entry: WindowEntry, nowMs: Long) {
        if (entry.locked) return
        val decl = entry.declaration
        val source = WindowEventSource.SETTINGS
        var poseChanged = false
        var rotationChanged = false
        if (entry.pose != entry.initialPose) {
            rotationChanged = entry.pose.localYawDeg != entry.initialPose.localYawDeg ||
                entry.pose.localPitchDeg != entry.initialPose.localPitchDeg ||
                entry.pose.localRollDeg != entry.initialPose.localRollDeg
            entry.pose = entry.initialPose
            poseChanged = true
        }
        var placementChanged = false
        if (entry.placement != decl.placement) {
            entry.placement = decl.placement
            placementChanged = true
            poseChanged = true
        }
        var followChanged = false
        if (entry.follow != decl.follow) {
            entry.follow = decl.follow
            followChanged = true
            poseChanged = true
        }
        val sizeChanged = entry.logicalWidthDp != decl.logicalSizePx.widthDp ||
            entry.logicalHeightDp != decl.logicalSizePx.heightDp ||
            entry.widthMetersAtDpi1 != decl.widthMetersAtDpi1
        if (sizeChanged) {
            entry.logicalWidthDp = decl.logicalSizePx.widthDp
            entry.logicalHeightDp = decl.logicalSizePx.heightDp
            entry.widthMetersAtDpi1 = decl.widthMetersAtDpi1
        }
        val dpiChanged = entry.dpi != decl.dpi
        if (dpiChanged) entry.dpi = decl.dpi
        val lodChanged = entry.forceLodTierOverride != null || entry.resolutionScale != 1.0f
        if (lodChanged) {
            entry.forceLodTierOverride = null
            entry.resolutionScale = 1.0f
        }
        setOpacity(entry.key, decl.opacity)

        refreshLodMetrics(entry)
        if (poseChanged) pendingEffects += poseEffect(entry)
        if (sizeChanged || dpiChanged) pendingEffects += geometryEffect(entry)
        if (sizeChanged || dpiChanged || lodChanged) pendingEffects += lodEffect(entry)
        if (rotationChanged) emit(WindowEventType.ROTATION_CHANGED, entry, source)
        if (poseChanged) emit(WindowEventType.POSITION_CHANGED, entry, source)
        if (placementChanged) emit(WindowEventType.PLACEMENT_MODE_CHANGED, entry, source)
        if (followChanged) emit(WindowEventType.FOLLOW_SETTINGS_CHANGED, entry, source)
        if (sizeChanged) emit(WindowEventType.SIZE_CHANGED, entry, source)
        if (dpiChanged) emit(WindowEventType.DPI_CHANGED, entry, source)
        if (lodChanged) emit(WindowEventType.LOD_CHANGED, entry, source)
    }

    private fun normalizeAngleDeg(value: Float): Float {
        var v = (value + 180f) % 360f
        if (v < 0f) v += 360f
        return v - 180f
    }

    private fun setPlacementInternal(
        entry: WindowEntry,
        mode: WindowPlacementMode,
        source: WindowEventSource,
        force: Boolean = false,
    ): Boolean {
        if (entry.placement == mode) return false
        if (entry.locked && !force) return false
        entry.placement = mode
        emit(WindowEventType.PLACEMENT_MODE_CHANGED, entry, source)
        pendingEffects += poseEffect(entry)
        return true
    }

    private fun closeWindow(entry: WindowEntry, nowMs: Long) {
        val key = entry.key
        val snapshot = snapshotOf(entry)
        closedStates[key] = WindowStatePersistence.capture(entry, closed = true)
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

    /** 引擎圆柱面移动拖拽求解出的极坐标位姿回灌；直接更新状态，不回声下发（引擎已直接应用）。 */
    fun applyDragPose(key: String, azimuthDeg: Float, radiusMeters: Float, heightMeters: Float): Boolean {
        val entry = window(key) ?: return false
        if (entry.drag !is WindowDrag.Move) return false
        entry.pose = entry.pose.copy(
            azimuthDeg = azimuthDeg,
            radiusMeters = radiusMeters.coerceIn(
                WindowChromeMetrics.minRadiusMeters,
                WindowChromeMetrics.maxRadiusMeters,
            ),
            heightMeters = heightMeters.coerceIn(
                WindowChromeMetrics.minHeightMeters,
                WindowChromeMetrics.maxHeightMeters,
            ),
        )
        return true
    }

    /** 指针捕获建立时把拖拽基准对齐到捕获坐标，避免 SteamVR 与原生射线夹角的微小偏差造成首帧跳动。 */
    fun rebaseDrag(key: String, normX: Float, normY: Float) {
        val entry = window(key) ?: return
        when (val drag = entry.drag) {
            is WindowDrag.Move -> {
                val layout = entry.layout()
                entry.drag = drag.copy(
                    startNormX = normX,
                    startNormY = normY,
                    startPose = entry.pose,
                    surfaceWidthDp = layout.surfaceWidth,
                    surfaceHeightDp = layout.surfaceHeight,
                )
            }
            is WindowDrag.Resize -> {
                val layout = entry.layout()
                entry.drag = drag.copy(
                    startNormX = normX,
                    startNormY = normY,
                    startWidthDp = entry.logicalWidthDp,
                    startHeightDp = entry.logicalHeightDp,
                    startSurfaceWidthDp = layout.surfaceWidth,
                    startSurfaceHeightDp = layout.surfaceHeight,
                    lastNormX = normX,
                    lastNormY = normY,
                    accumWidthDp = 0f,
                    accumHeightDp = 0f,
                )
            }
            is WindowDrag.Dpi, null -> Unit
        }
    }

    /** 指针捕获期间的拖拽移动：允许坐标越出 0..1（缩放向右下延伸），绕过悬停/命中测试。 */
    fun onDragPointerMove(key: String, normX: Float, normY: Float, nowMs: Long): Boolean {
        val entry = window(key) ?: return false
        val drag = entry.drag ?: return false
        updateDrag(entry, drag, entry.layout(), normX, normY, nowMs)
        return true
    }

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
                // 1:1 平面跟随：窗口在自身平面内平移的物理距离等于光标在窗口平面的移动距离，
                // 横向换算为绕基座方位角，纵向换算为高度（不再用半径前后推拉）
                val metersPerDp = entry.widthMetersAtDpi1 / layout.cardWidth.coerceAtLeast(1f)
                val radius = drag.startPose.radiusMeters.coerceAtLeast(0.1f)
                val azimuth = drag.startPose.azimuthDeg + (dxDp * metersPerDp / radius) * (180f / PI.toFloat())
                val height = drag.startPose.heightMeters - dyDp * metersPerDp
                entry.pose = drag.startPose.copy(azimuthDeg = azimuth, heightMeters = height)
                if (nowMs - drag.lastEmitMs >= WindowChromeMetrics.dragEmitIntervalMs) {
                    drag.lastEmitMs = nowMs
                    pendingEffects += poseEffect(entry)
                }
            }
            is WindowDrag.Resize -> {
                // 窗口以中心为锚点，右下角位移只有窗口宽高变化量的一半；
                // 乘 2 后抓取角才能 1:1 跟随激光在冻结面板上的移动距离。
                drag.accumWidthDp += (normX - drag.lastNormX) * drag.startSurfaceWidthDp * 2f
                drag.accumHeightDp += (normY - drag.lastNormY) * drag.startSurfaceHeightDp * 2f
                drag.lastNormX = normX
                drag.lastNormY = normY
                val maxCardW = minOf(
                    WindowChromeMetrics.maxTextureWidth / entry.dpi.coerceAtLeast(0.01f) -
                        WindowChromeMetrics.dpiColumnWidth,
                    WindowChromeMetrics.maxPhysicalWidthMeters * entry.baseDpPerMeter / entry.dpi.coerceAtLeast(0.01f),
                )
                val maxCardH = WindowChromeMetrics.maxTextureHeight / entry.dpi.coerceAtLeast(0.01f) -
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
                    entry.widthMetersAtDpi1 = (width * entry.dpi / entry.baseDpPerMeter)
                        .coerceIn(WindowChromeMetrics.minPhysicalWidthMeters, WindowChromeMetrics.maxPhysicalWidthMeters)
                    refreshLodMetrics(entry)
                    if (nowMs - drag.lastEmitMs >= WindowChromeMetrics.dragEmitIntervalMs) {
                        drag.lastEmitMs = nowMs
                        pendingEffects += geometryEffect(entry)
                    }
                }
            }
            is WindowDrag.Dpi -> {
                val yDp = normY * drag.surfaceHeightDp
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
                // 松手不再用抬起事件坐标重算位姿（避免不同来源的抬起坐标造成瞬移），沿用最后一次移动结果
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
                val yDp = normY * drag.surfaceHeightDp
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
        // 节流必须在修改状态之前：否则 dp 逻辑尺寸已变但几何效果未发，原生表面仍按旧尺寸渲染导致闪烁/截断
        if (throttle) {
            val drag = entry.drag
            if (drag is WindowDrag.Dpi && nowMs - drag.lastEmitMs < WindowChromeMetrics.dragEmitIntervalMs) {
                return false
            }
        }
        val aspect = entry.logicalHeightDp / entry.logicalWidthDp.coerceAtLeast(1f)
        entry.dpi = clamped
        // 最小宽度（Android sw）式语义：物理宽度不变，DPI 升高则屏幕能容纳的 dp 减少、界面元素变大
        val maxCardW = minOf(
            WindowChromeMetrics.maxTextureWidth / clamped.coerceAtLeast(0.01f) -
                WindowChromeMetrics.dpiColumnWidth,
            WindowChromeMetrics.maxPhysicalWidthMeters * entry.baseDpPerMeter / clamped.coerceAtLeast(0.01f),
        )
        val maxCardH = WindowChromeMetrics.maxTextureHeight / clamped.coerceAtLeast(0.01f) -
            WindowChromeMetrics.stripHeight
        val width = snapSize(
            (entry.widthMetersAtDpi1 * entry.baseDpPerMeter / clamped)
                .coerceIn(WindowChromeMetrics.minLogicalWidth, maxCardW.coerceAtLeast(WindowChromeMetrics.minLogicalWidth)),
        )
        val height = snapSize(
            (width * aspect)
                .coerceIn(WindowChromeMetrics.minLogicalHeight, maxCardH.coerceAtLeast(WindowChromeMetrics.minLogicalHeight)),
        )
        entry.logicalWidthDp = width
        entry.logicalHeightDp = height
        refreshLodMetrics(entry)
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

    /** 设置分辨率倍率：在 LOD 自动/强制档位算完之后再乘到最终渲染倍率上。 */
    fun setResolutionScale(
        key: String,
        value: Float,
        nowMs: Long,
        source: WindowEventSource = WindowEventSource.USER,
        force: Boolean = false,
    ): Boolean {
        val entry = window(key) ?: return false
        if (entry.locked && !force) return false
        val clamped = ((value.coerceIn(0.5f, 2.0f) * 100f).roundToInt() / 100f)
        if (clamped == entry.resolutionScale) return false
        entry.resolutionScale = clamped
        refreshLodMetrics(entry)
        pendingEffects += lodEffect(entry)
        emit(WindowEventType.LOD_CHANGED, entry, source)
        return true
    }

    private fun refreshLodMetrics(entry: WindowEntry) {
        val config = entry.lod.config
        val forced = entry.forceLodTierOverride ?: config.forceTier
        val effectiveTier = when {
            !config.enabled -> LodTier.HIGH
            forced != null -> forced
            else -> entry.lod.tier
        }
        val baseScale = if (!config.enabled) 1.0f else WindowLodMath.scaleFor(effectiveTier, config)
        // 分辨率倍率作用于 LOD 计算之后：最终渲染倍率 = DPI × LOD 档位系数 × 基础增益 × 用户分辨率倍率
        val scale = baseScale * WindowChromeMetrics.baseRenderGain * entry.resolutionScale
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
            widthMetersAtDpi1 = entry.widthMetersAtDpi1,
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
            widthMeters = WindowLodMath.physicalWidthMeters(entry.widthMetersAtDpi1, entry.dpi),
            lod = WindowLodState(
                tier = entry.lodTier,
                texWidth = entry.lodTexWidth,
                texHeight = entry.lodTexHeight,
                angularDeg = entry.lodAngularDeg,
                auto = config.enabled && config.forceTier == null && entry.forceLodTierOverride == null,
            ),
            follow = entry.follow,
            capabilities = entry.capabilities,
            visible = entry.visible,
            opacity = entry.opacity,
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
