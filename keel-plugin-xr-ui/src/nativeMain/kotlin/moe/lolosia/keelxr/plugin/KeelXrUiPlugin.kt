package moe.lolosia.keelxr.plugin

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import keelxrui.KEEL_XR_UI_ABI_VERSION
import keelxrui.KEEL_XR_UI_EVENT_KEY_BACKSPACE
import keelxrui.KEEL_XR_UI_EVENT_KEY_CHAR
import keelxrui.KEEL_XR_UI_EVENT_KEY_CLOSE
import keelxrui.KEEL_XR_UI_EVENT_KEY_ENTER
import keelxrui.KEEL_XR_UI_EVENT_OPERATE
import keelxrui.KEEL_XR_UI_EVENT_POINTER_DOWN
import keelxrui.KEEL_XR_UI_EVENT_POINTER_MOVE
import keelxrui.KEEL_XR_UI_EVENT_POINTER_UP
import keelxrui.KEEL_XR_UI_EVENT_WHEEL
import keelxrui.KEEL_XR_UI_EVENT_WHEEL_CANCEL
import keelxrui.KEEL_XR_UI_EVENT_WHEEL_KEY
import keelxrui.KEEL_XR_UI_EVENT_WHEEL_SELECT
import keelxrui.KEEL_XR_UI_EVENT_WHEEL_X
import keelxrui.KEEL_XR_SCENE3D_ABI_VERSION
import keelxrui.KEEL_XR_SCENE3D_BILLBOARD_EYE
import keelxrui.keel_xr_scene3d_config
import keelxrui.keel_xr_session_config
import keelxrui.keel_xr_window_config
import keelxrui.keel_xr_window_event
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelHostMode
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.api.WindowAspect
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.ui.gallery.NotificationScreen
import moe.lolosia.keelxr.ui.gizmo.GizmoCompositor
import moe.lolosia.keelxr.ui.gizmo.GizmoController
import moe.lolosia.keelxr.ui.gizmo.GizmoMetrics
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowCompositor
import moe.lolosia.keelxr.ui.window.WindowEffect
import moe.lolosia.keelxr.ui.window.WindowEntry
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPointerAction
import moe.lolosia.keelxr.ui.window.WindowPose
import moe.lolosia.keelxr.ui.wheel.WheelDefaults
import moe.lolosia.keelxr.ui.wheel.WheelManager
import platform.posix.getenv
import platform.windows.GetFileAttributesW

/**
 * Keel XR UI 插件：多窗口宿主示例。
 * 声明主画廊（16:9 1280×720）与通知（9:16 720×1280）两个窗口，交给 WindowManager 管理
 * 操作模式/激活/锁定/缩放/DPI/LOD，再把每个窗口合成后的 DisplayList 提交给 keel_xr_openvr.dll。
 */
@KeelPluginMain
class KeelXrUiPlugin : Plugin {

    private class PluginWindow(val key: String, val runtime: UiRuntime) {
        var lastContentRevision: Int = -1
        var lastChromeEpoch: Int = -1
        var submittedRevision: Int = -1
        var keyboardVisible: Boolean = false
    }

    private var context: PluginContext? = null
    private var api: KeelXrApi? = null
    private var job: Job? = null
    private var manager: WindowManager? = null
    private var wheel: WheelManager? = null
    private val windows: MutableMap<String, PluginWindow> = mutableMapOf()

    override fun onLoad(context: PluginContext) {
        this.context = context
    }

    override fun onEnable() {
        val ctx = context ?: return
        if (api != null) return
        val nativeDir = runCatching { ctx.materialize("native") }
            .onFailure { Log.warn("物化原生资源失败：${it.message}") }
            .getOrNull() ?: return
        val dllPath = "$nativeDir\\keel_xr_openvr.dll"
        val loaded = KeelXrApi.load(dllPath)
        if (loaded == null) {
            Log.warn("加载 keel_xr_openvr.dll 失败：$dllPath")
            return
        }
        val runtimeLabel = startSession(loaded, ctx)
        if (runtimeLabel == null) {
            Log.warn("启动 OpenVR 会话失败：${loaded.sessionLastError()}")
            loaded.close()
            return
        }
        if (!startUi(loaded)) {
            Log.warn("启动 UI 引擎失败：${loaded.uiLastError()}")
            loaded.sessionStop()
            loaded.close()
            return
        }
        val windowManager = buildWindows(loaded)
        val wheelManager = wheel ?: WheelManager(windowManager.theme)
        applyEffects(loaded, windowManager)
        logEvents(windowManager)
        val operate = envFlag("KEEL_XR_OPERATE", default = true)
        windowManager.setOperateMode(operate, 0L)
        if (operate && windowManager.activeKey == null) {
            windowManager.setActiveWindow(MAIN_KEY, 0L)
        }
        if (operate && envFlag("KEEL_XR_AXES", default = false)) {
            windowManager.window(MAIN_KEY)?.axesEnabled = true
        }
        logEvents(windowManager)
        api = loaded
        manager = windowManager
        wheel = wheelManager
        job = ctx.scope.launch(ctx.dispatchers.io) { pump(loaded, windowManager, wheelManager) }
        Log.info("Keel XR UI 已启动（$runtimeLabel，窗口=${windowManager.windows().joinToString { it.key }}）")
    }

    override fun onDisable() {
        val loaded = api ?: return
        val runningJob = job
        job = null
        api = null
        manager = null
        wheel = null
        runBlocking { runningJob?.cancelAndJoin() }
        runCatching { loaded.uiStop() }.onFailure { Log.warn("停止 UI 引擎失败：${it.message}") }
        runCatching { loaded.sessionStop() }.onFailure { Log.warn("停止 OpenVR 会话失败：${it.message}") }
        loaded.close()
        windows.clear()
        Log.info("Keel XR UI 已停止")
    }

    private fun buildWindows(loaded: KeelXrApi): WindowManager {
        val themeId = envString("KEEL_XR_THEME", "")
        val colors = VrcColorSchemePresets.all.firstOrNull { it.id == themeId } ?: VrcColorSchemePresets.default
        val theme = VrcTheme(colors)
        val windowManager = WindowManager(theme)
        windowManager.setShowTitleInReadOnly(envFlag("KEEL_XR_SHOW_TITLE_READONLY", default = true))
        windowManager.setAutoExpandToolbar(envFlag("KEEL_XR_AUTO_EXPAND", default = true))

        val followMode = envString("KEEL_XR_OVERLAY_MODE", "").lowercase() in listOf("hmd", "follow")
        val placement = if (followMode) WindowPlacementMode.FOLLOW_HEAD else WindowPlacementMode.WORLD
        val anchorDistance = envFloat("KEEL_XR_ANCHOR_DISTANCE", 1.6f)
        val anchorLateral = envFloat("KEEL_XR_ANCHOR_LATERAL", 0f)
        val anchorHeight = envFloat("KEEL_XR_ANCHOR_HEIGHT", 1.15f)
        val radius = sqrt(anchorDistance * anchorDistance + anchorLateral * anchorLateral)
        val azimuthDeg = (atan2(anchorLateral.toDouble(), anchorDistance.toDouble()) * 180.0 / PI).toFloat()
        val mainPose = WindowPose(azimuthDeg = azimuthDeg, radiusMeters = radius, heightMeters = anchorHeight)

        val mainDeclaration = WindowDeclaration(
            key = MAIN_KEY,
            title = "窗口与材质示例",
            aspect = WindowAspect.LANDSCAPE_16_9,
            logicalSizePx = WindowSize.Landscape16x9,
            widthMetersAtDpi1 = envFloat("KEEL_XR_OVERLAY_WIDTH", 0.9f),
            placement = placement,
        )
        val mainEntry = windowManager.addWindow(mainDeclaration, mainPose)
        windows[MAIN_KEY] = PluginWindow(MAIN_KEY, UiRuntime(theme, WidgetGalleryScreen()))

        if (envFlag("KEEL_XR_SECOND_WINDOW", default = true)) {
            val notesDeclaration = WindowDeclaration(
                key = NOTES_KEY,
                title = "通知",
                aspect = WindowAspect.PORTRAIT_9_16,
                logicalSizePx = WindowSize.Portrait9x16,
                widthMetersAtDpi1 = 0.55f,
                placement = placement,
            )
            val notesPose = WindowPose(
                azimuthDeg = azimuthDeg - 24f,
                radiusMeters = (radius + 0.15f).coerceAtLeast(0.8f),
                heightMeters = anchorHeight,
            )
            windowManager.addWindow(notesDeclaration, notesPose)
            windows[NOTES_KEY] = PluginWindow(NOTES_KEY, UiRuntime(theme, NotificationScreen()))
        }
        // 注册到原生多窗口宿主（每个窗口独立 Overlay 贴图 + 位姿）
        val stereo = envFlag("KEEL_XR_STEREO", default = false)
        for (entry in windowManager.windows()) {
            registerNativeWindow(loaded, entry, stereo)
        }
        // 系统轮盘：系统内置右扇区（操作模式）+ 示例插件方向槽位（左=静音、上=重置视图）
        val wheelManager = WheelManager(theme)
        val externalWheel = envString("KEEL_XR_WHEEL_MODE", "").lowercase() in listOf("external", "ext")
        wheelManager.updateDeclaration(
            WheelDeclaration(
                pluginId = PLUGIN_ID,
                mode = if (externalWheel) WheelHostMode.EXTERNAL else WheelHostMode.SYSTEM_SLOTS,
                slots = listOf(
                    WheelSlot(
                        id = "$PLUGIN_ID.mute",
                        pluginId = PLUGIN_ID,
                        title = "静音",
                        sector = WheelSector.LEFT,
                        iconId = "speaker",
                        action = "demo.toggleMute",
                    ),
                    WheelSlot(
                        id = "$PLUGIN_ID.reset",
                        pluginId = PLUGIN_ID,
                        title = "重置视图",
                        sector = WheelSector.UP,
                        iconId = "reset",
                        action = "demo.resetView",
                        order = 1,
                    ),
                    WheelSlot(
                        id = "$PLUGIN_ID.mic",
                        pluginId = PLUGIN_ID,
                        title = "麦克风",
                        sector = WheelSector.DOWN,
                        iconId = "mic",
                        action = "demo.toggleMic",
                        enabled = false,
                        order = 2,
                    ),
                ),
            ),
        )
        wheel = wheelManager
        return windowManager
    }

    /** 轮盘展开时才注册的独立 Overlay（跟随头显，位于眼前约 0.62m；关闭即注销释放纹理）。 */
    private fun registerWheelWindow(api: KeelXrApi, stereo: Boolean) = memScoped {
        val config = alloc<keel_xr_window_config>()
        config.abi_version = KEEL_XR_UI_ABI_VERSION.toUInt()
        config.surface_width_dp = WheelDefaults.SURFACE_WIDTH_DP.toUInt()
        config.surface_height_dp = WheelDefaults.SURFACE_HEIGHT_DP.toUInt()
        config.card_width_dp = WheelDefaults.SURFACE_WIDTH_DP.toUInt()
        config.card_height_dp = WheelDefaults.SURFACE_HEIGHT_DP.toUInt()
        config.width_meters_at_dpi1 = WheelDefaults.WHEEL_WIDTH_METERS
        config.dpi = 1f
        config.stereo = if (stereo) 1u else 0u
        config.world_anchor = 0u
        config.anchor_distance_meters = WheelDefaults.WHEEL_WIDTH_METERS
        config.anchor_lateral_meters = 0f
        config.anchor_height_meters = 1.15f
        config.auto_show = 1u
        writeText(config.key, 128, WheelDefaults.WHEEL_OVERLAY_KEY)
        writeText(config.title, 128, "轮盘")
        val rc = api.windowRegister(config.ptr)
        if (rc != 0) Log.warn("注册轮盘窗口失败：$rc（${api.uiLastError()}）")
    }

    private fun registerNativeWindow(api: KeelXrApi, entry: WindowEntry, stereo: Boolean) = memScoped {
        val layout = entry.layout()
        val config = alloc<keel_xr_window_config>()
        config.abi_version = KEEL_XR_UI_ABI_VERSION.toUInt()
        config.surface_width_dp = layout.surfaceWidth.toUInt()
        config.surface_height_dp = layout.surfaceHeight.toUInt()
        config.card_width_dp = layout.cardWidth.toUInt()
        config.card_height_dp = layout.cardHeight.toUInt()
        config.width_meters_at_dpi1 = entry.declaration.widthMetersAtDpi1
        config.dpi = entry.dpi
        config.stereo = if (stereo) 1u else 0u
        val follow = entry.placement == WindowPlacementMode.FOLLOW_HEAD
        config.world_anchor = if (follow) 0u else 1u
        val rad = entry.pose.azimuthDeg * PI.toFloat() / 180f
        config.anchor_distance_meters = entry.pose.radiusMeters * cos(rad)
        config.anchor_lateral_meters = entry.pose.radiusMeters * sin(rad)
        config.anchor_height_meters = entry.pose.heightMeters
        config.auto_show = 1u
        writeText(config.key, 128, entry.key)
        writeText(config.title, 128, entry.title)
        val rc = api.windowRegister(config.ptr)
        if (rc != 0) Log.warn("注册窗口失败（${entry.key}）：$rc（${api.uiLastError()}）")
    }

    private fun startSession(api: KeelXrApi, ctx: PluginContext): String? {
        val envDll = getenv("KEEL_XR_OPENVR_DLL")?.toKString().orEmpty().trim()
        val runtimeMode = getenv("KEEL_XR_RUNTIME")?.toKString().orEmpty().trim().lowercase()
        val forceSteamVr = runtimeMode == "vr"
        val mockDll = resolveMockOpenVrDll(ctx)
        val candidates = buildList {
            if (mockDll.isNotBlank() && !forceSteamVr) add(mockDll to "ovr-mock")
            if (envDll.isNotBlank() && fileExists(envDll)) add(envDll to "自定义 openvr_api.dll")
            add("" to "SteamVR")
            if (mockDll.isNotBlank() && forceSteamVr) add(mockDll to "ovr-mock")
        }
        for ((dll, label) in candidates) {
            val rc = memScoped {
                val config = alloc<keel_xr_session_config>()
                writeText(config.openvr_dll, 520, dll)
                api.sessionStart(config.ptr)
            }
            if (rc == 0) return label
            Log.warn("OpenVR 会话启动失败（$label）：${api.sessionLastError()}")
        }
        return null
    }

    private fun startUi(api: KeelXrApi): Boolean {
        val rc = api.uiStart()
        if (rc != 0) {
            Log.warn("keel_xr_ui_start 失败：$rc（${api.uiLastError()}）")
            return false
        }
        return true
    }

    private suspend fun pump(api: KeelXrApi, windowManager: WindowManager, wheel: WheelManager) {
        val mark = TimeSource.Monotonic.markNow()
        fun now(): Long = mark.elapsedNow().inWholeMilliseconds
        val dumpPath = envString("KEEL_XR_DUMP_FRAME", "").trim()
        val stereo = envFlag("KEEL_XR_STEREO", default = false)
        var dumped = false
        var lastEngineError = ""
        var lastLodPollMs = -1000L
        var chromeEpoch = 0
        var lastVisualSignature = -1
        var pointerKey: String? = null
        var pointerNx = -1f
        var pointerNy = -1f
        var contentPressedKey: String? = null
        var wheelRegistered = false
        var wheelRevision = 0
        var wheelLastSignature = -1
        var gizmo: GizmoController? = null
        var gizmoWindowKey: String? = null
        var gizmoOverlayKey: String? = null
        var gizmoRegistered = false
        var gizmoShown = false
        var gizmoRevision = 0
        var gizmoLastSignature = -1
        var gizmoLastPose: WindowPose? = null
        try {
            while (currentCoroutineContext().isActive) {
                memScoped {
                    val event = alloc<keel_xr_window_event>()
                    while (api.pollEvent(event.ptr) == 0) {
                        val nowMs = now()
                        val type = event.type.toInt()
                        val key = event.key.toKString()
                        val wKey = key.ifEmpty { null }
                        when (type) {
                            KEEL_XR_UI_EVENT_POINTER_MOVE -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerMove(event.x, event.y)
                                    contentPressedKey = null
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    wheel.onPointerMove(event.x, event.y, nowMs)
                                } else {
                                    if (wKey != pointerKey) {
                                        if (pointerKey != null) windowManager.onPointerMove(null, -1f, -1f, nowMs)
                                        pointerKey = wKey
                                    }
                                    pointerNx = event.x
                                    pointerNy = event.y
                                    val action = windowManager.onPointerMove(wKey, event.x, event.y, nowMs)
                                    if (wKey != null && action == WindowPointerAction.CONTENT) {
                                        forwardPointerMove(windowManager, wKey, event.x, event.y)
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_POINTER_DOWN -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerDown(event.x, event.y, nowMs)
                                    contentPressedKey = null
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    wheel.onPointerDown(event.x, event.y, nowMs)
                                    contentPressedKey = null
                                } else if (wKey == null) {
                                    windowManager.onOutsidePointerDown(nowMs)
                                    contentPressedKey = null
                                } else {
                                    if (wKey != pointerKey) {
                                        if (pointerKey != null) windowManager.onPointerMove(null, -1f, -1f, nowMs)
                                        pointerKey = wKey
                                    }
                                    pointerNx = event.x
                                    pointerNy = event.y
                                    val action = windowManager.onPointerDown(wKey, event.x, event.y, nowMs)
                                    if (action == WindowPointerAction.CONTENT) {
                                        contentPressedKey = wKey
                                        forwardPointerDown(windowManager, wKey, event.x, event.y, event.button)
                                    } else {
                                        contentPressedKey = null
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_POINTER_UP -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerUp(nowMs)
                                    contentPressedKey = null
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    contentPressedKey = null
                                } else if (wKey == null) {
                                    contentPressedKey = null
                                    windowManager.onOutsidePointerUp(nowMs)
                                    pointerKey = null
                                } else {
                                    pointerNx = event.x
                                    pointerNy = event.y
                                    if (contentPressedKey == wKey) {
                                        forwardPointerUp(windowManager, wKey, event.x, event.y, event.button)
                                        windowManager.onPointerUp(wKey, event.x, event.y, nowMs)
                                        contentPressedKey = null
                                    } else {
                                        windowManager.onPointerUp(wKey, event.x, event.y, nowMs)
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_WHEEL -> {
                                if (wKey != null && wKey == pointerKey && windowManager.canRouteContent(wKey)) {
                                    forwardPointerWheel(windowManager, wKey, pointerNx, pointerNy, event.wheel)
                                }
                            }
                            KEEL_XR_UI_EVENT_KEY_CHAR,
                            KEEL_XR_UI_EVENT_KEY_BACKSPACE,
                            KEEL_XR_UI_EVENT_KEY_ENTER,
                            KEEL_XR_UI_EVENT_KEY_CLOSE -> {
                                val activeKey = windowManager.keyboardTargetKey()
                                if (wKey != null && activeKey == wKey) {
                                    val pw = windows[wKey]
                                    if (pw != null) {
                                        when (type) {
                                            KEEL_XR_UI_EVENT_KEY_CHAR -> pw.runtime.onKeyChar(event.codepoint.toInt())
                                            KEEL_XR_UI_EVENT_KEY_BACKSPACE -> pw.runtime.onKeyBackspace()
                                            KEEL_XR_UI_EVENT_KEY_ENTER -> pw.runtime.onKeyEnter()
                                            KEEL_XR_UI_EVENT_KEY_CLOSE -> pw.runtime.onKeyClose()
                                        }
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_OPERATE -> {
                                val mode = event.codepoint.toInt()
                                val next = when (mode) {
                                    1 -> true
                                    2 -> false
                                    else -> !windowManager.operateMode
                                }
                                windowManager.setOperateMode(next, nowMs)
                                if (next && windowManager.activeKey == null) {
                                    windowManager.setActiveWindow(MAIN_KEY, nowMs)
                                }
                            }
                            KEEL_XR_UI_EVENT_WHEEL_KEY -> {
                                wheel.onWheelKey(event.codepoint.toInt() == 0, nowMs, windowManager.operateMode)
                            }
                            KEEL_XR_UI_EVENT_WHEEL_X -> {
                                wheel.onXKey(nowMs, windowManager.operateMode)
                            }
                            KEEL_XR_UI_EVENT_WHEEL_CANCEL -> {
                                wheel.cancel(nowMs)
                            }
                            KEEL_XR_UI_EVENT_WHEEL_SELECT -> {
                                val sector = WheelSector.fromOrdinal(event.codepoint.toInt())
                                if (sector != null) wheel.selectSector(sector, nowMs)
                                else Log.warn("未知轮盘扇区序号：${event.codepoint}")
                            }
                        }
                    }
                }
                val tickNow = now()
                handleWheelEvents(wheel, windowManager, tickNow)
                windowManager.tick(tickNow)

                // LOD：≤10Hz 读取引擎测量的张角，由 WindowLodEvaluator 做迟滞/驻留判定
                if (tickNow - lastLodPollMs >= 100L) {
                    lastLodPollMs = tickNow
                    for (entry in windowManager.windows()) {
                        val measured = api.windowMeasure(entry.key) ?: continue
                        windowManager.updateLod(entry.key, measured.second, tickNow)
                    }
                }

                applyEffects(api, windowManager)
                logEvents(windowManager)

                // 视觉状态签名变化 → 触发所有窗口重新合成（仅边框/悬停/锁定时）
                val signature = windowManager.visualSignature()
                if (signature != lastVisualSignature) {
                    lastVisualSignature = signature
                    chromeEpoch += 1
                }

                // 键盘/IME 只给激活窗口；切换激活或退出操作模式时清理其它窗口焦点
                val activeKey = windowManager.keyboardTargetKey()
                for ((key, pw) in windows) {
                    val active = key == activeKey
                    if (!active && pw.runtime.isTextInputFocused()) pw.runtime.clearFocus()
                    val shouldShow = active && pw.runtime.isTextInputFocused()
                    if (shouldShow != pw.keyboardVisible) {
                        pw.keyboardVisible = shouldShow
                        api.windowShowKeyboard(key, shouldShow)
                    }
                }

                // 轮盘：展开时才注册独立 Overlay 并提交帧；收起即注销释放纹理与提权
                val wheelList = wheel.renderList(tickNow)
                if (wheelList != null) {
                    if (!wheelRegistered) {
                        registerWheelWindow(api, stereo)
                        wheelRegistered = true
                        wheelLastSignature = -1
                        wheelRevision = 0
                        api.uiSetWheelActive(true, -1)
                    }
                    val wheelSig = wheel.visualSignature()
                    if (wheelSig != wheelLastSignature) {
                        wheelLastSignature = wheelSig
                        wheelRevision += 1
                        val bytes = DisplayListCodec.encode(wheelList)
                        val rc = api.windowSubmit(WheelDefaults.WHEEL_OVERLAY_KEY, bytes, wheelRevision)
                        if (rc != 0) Log.warn("提交轮盘帧失败：$rc（${api.uiLastError()}）")
                    }
                } else if (wheelRegistered) {
                    wheelRegistered = false
                    wheelLastSignature = -1
                    api.uiSetWheelActive(false, -1)
                    api.windowUnregister(WheelDefaults.WHEEL_OVERLAY_KEY)
                    pointerKey = null
                }

                // 坐标轴 Gizmo（系统级 3D Surface）：仅操作态且窗口开启坐标轴时注册/渲染；
                // 关闭坐标轴、锁定、退出操作模式或窗口关闭时注销 Overlay（AUTO 模式零常驻开销）
                val axesEntry = windowManager.windows().firstOrNull {
                    it.axesEnabled && it.visible && !it.locked && windowManager.operateMode
                }
                if (axesEntry != null) {
                    var ctrl = gizmo
                    if (ctrl == null || gizmoWindowKey != axesEntry.key) {
                        val oldKey = gizmoOverlayKey
                        if (gizmoRegistered && oldKey != null) api.scene3dUnregister(oldKey)
                        gizmoRegistered = false
                        gizmoShown = false
                        gizmoRevision = 0
                        gizmoLastSignature = -1
                        gizmoLastPose = null
                        ctrl = GizmoController(
                            initialPose = axesEntry.pose,
                            windowKey = axesEntry.key,
                            snapEnabled = envFlag("KEEL_XR_GIZMO_SNAP", default = true),
                        )
                        gizmo = ctrl
                        gizmoWindowKey = axesEntry.key
                        gizmoOverlayKey = GizmoMetrics.overlayKey(axesEntry.key)
                    }
                    // 拖拽产生的位姿/旋转变化实时提交给 WindowManager（松手后事件已按 Position/RotationChanged 记录）
                    val currentPose = ctrl.pose
                    if (currentPose != gizmoLastPose) {
                        gizmoLastPose = currentPose
                        windowManager.setPose(axesEntry.key, currentPose, tickNow, WindowEventSource.USER)
                    }
                    val overlayKey = gizmoOverlayKey
                    if (overlayKey != null) {
                        if (!gizmoRegistered) {
                            registerGizmoSurface(api, overlayKey, axesEntry.key, stereo)
                            gizmoRegistered = true
                        }
                        val gizmoList = GizmoCompositor.compose(ctrl, windowManager.theme)
                        val gizmoSig = ctrl.visualSignature()
                        if (gizmoSig != gizmoLastSignature) {
                            gizmoLastSignature = gizmoSig
                            gizmoRevision += 1
                            val bytes = DisplayListCodec.encode(gizmoList)
                            val rc = api.scene3dSubmit(overlayKey, bytes, gizmoRevision)
                            if (rc != 0) Log.warn("提交坐标轴帧失败：$rc（${api.uiLastError()}）")
                            if (!gizmoShown) {
                                api.scene3dSetVisible(overlayKey, true)
                                gizmoShown = true
                            }
                        }
                    }
                    val ticks = ctrl.takeHapticTicks()
                    if (ticks > 0) Log.info("坐标轴触觉 tick ×$ticks handle=${ctrl.activeHandle}")
                } else if (gizmo != null) {
                    val oldKey = gizmoOverlayKey
                    if (gizmoRegistered && oldKey != null) api.scene3dUnregister(oldKey)
                    gizmo.deactivate()
                    Log.info("坐标轴已关闭（${gizmoWindowKey ?: "-"}）")
                    gizmo = null
                    gizmoWindowKey = null
                    gizmoOverlayKey = null
                    gizmoRegistered = false
                    gizmoShown = false
                    gizmoRevision = 0
                    gizmoLastSignature = -1
                    gizmoLastPose = null
                    pointerKey = null
                }

                // 合成并提交每个窗口的 DisplayList
                for (entry in windowManager.windows()) {
                    val pw = windows[entry.key] ?: continue
                    val layout = entry.layout()
                    if (pw.runtime.viewportWidth != layout.content.width ||
                        pw.runtime.viewportHeight != layout.content.height
                    ) {
                        pw.runtime.resize(layout.content.width, layout.content.height)
                    }
                    val content = pw.runtime.displayList()
                    if (pw.lastContentRevision != pw.runtime.revision || pw.lastChromeEpoch != chromeEpoch) {
                        val composed = WindowCompositor.compose(windowManager, entry, content, tickNow)
                        val bytes = DisplayListCodec.encode(composed)
                        pw.submittedRevision += 1
                        val rc = api.windowSubmit(entry.key, bytes, pw.submittedRevision)
                        if (rc != 0) Log.warn("提交窗口帧失败（${entry.key}）：$rc（${api.uiLastError()}）")
                        pw.lastContentRevision = pw.runtime.revision
                        pw.lastChromeEpoch = chromeEpoch
                        if (!dumped && dumpPath.isNotBlank()) {
                            dumped = true
                            delay(250)
                            val dumpRc = api.windowSaveFrameBmp(MAIN_KEY, dumpPath)
                            Log.info("帧导出：$dumpPath（rc=$dumpRc）")
                        }
                    }
                }

                val engineError = api.uiLastError()
                if (engineError != lastEngineError) {
                    lastEngineError = engineError
                    if (engineError.isNotBlank()) Log.warn("UI 引擎错误：$engineError")
                }
                if (api.uiIsRunning() == 0) {
                    Log.warn("UI 引擎已停止：$engineError")
                    break
                }
                delay(16)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.warn("UI 事件循环异常：${t.message}")
        }
    }

    private fun applyEffects(api: KeelXrApi, windowManager: WindowManager) {
        for (effect in windowManager.drainEffects()) {
            when (effect) {
                is WindowEffect.Geometry -> {
                    val rc = api.windowSetGeometry(
                        effect.windowKey,
                        effect.surfaceWidthDp,
                        effect.surfaceHeightDp,
                        effect.cardWidthDp,
                        effect.cardHeightDp,
                        effect.dpi,
                        effect.widthMetersAtDpi1,
                    )
                    if (rc != 0) Log.warn("设置窗口几何失败（${effect.windowKey}）：$rc")
                }
                is WindowEffect.Pose -> {
                    val pose = effect.pose
                    if (effect.placement == WindowPlacementMode.FOLLOW_HEAD) {
                        api.windowSetPlacement(effect.windowKey, true, effect.follow.distance)
                    } else {
                        api.windowSetPolarPose(
                            effect.windowKey,
                            pose.azimuthDeg,
                            pose.radiusMeters,
                            pose.heightMeters,
                        )
                        api.windowSetPlacement(effect.windowKey, false, effect.follow.distance)
                    }
                    api.windowSetRotation(effect.windowKey, pose.localYawDeg, pose.localPitchDeg, pose.localRollDeg)
                }
                is WindowEffect.Lod -> {
                    api.windowSetLod(effect.windowKey, effect.scale)
                }
                is WindowEffect.Close -> {
                    api.windowShowKeyboard(effect.windowKey, false)
                    api.windowUnregister(effect.windowKey)
                    windows.remove(effect.windowKey)
                }
                is WindowEffect.Visibility -> api.windowSetVisible(effect.windowKey, effect.visible)
            }
        }
    }

    /** 注册坐标轴的 3D Surface（billboard 贴窗锚点，收指针；先隐藏，首帧提交后再显示）。 */
    private fun registerGizmoSurface(api: KeelXrApi, overlayKey: String, anchorWindow: String, stereo: Boolean) = memScoped {
        val config = alloc<keel_xr_scene3d_config>()
        config.abi_version = KEEL_XR_SCENE3D_ABI_VERSION.toUInt()
        config.surface_width_dp = GizmoMetrics.SURFACE_SIZE_DP.toUInt()
        config.surface_height_dp = GizmoMetrics.SURFACE_SIZE_DP.toUInt()
        config.width_meters = GizmoMetrics.SURFACE_WIDTH_METERS
        config.billboard = KEEL_XR_SCENE3D_BILLBOARD_EYE.toUInt()
        config.anchor_x = 0f
        config.anchor_y = 1.15f
        config.anchor_z = -1.6f
        config.anchor_offset_meters = GizmoMetrics.ANCHOR_OFFSET_METERS
        config.receives_pointer = 1u
        config.stereo = if (stereo) 1u else 0u
        config.visible = 0u
        writeText(config.anchor_window, 128, anchorWindow)
        writeText(config.key, 128, overlayKey)
        writeText(config.title, 128, "坐标轴")
        val rc = api.scene3dRegister(config.ptr)
        if (rc != 0) Log.warn("注册 3D Surface 失败（$overlayKey）：$rc（${api.uiLastError()}）")
    }

    /** 消费轮盘事件：记录日志；系统右扇区（window.operate.toggle）进入/退出操作模式，示例槽位打日志。 */
    private fun handleWheelEvents(wheel: WheelManager, windowManager: WindowManager, nowMs: Long) {
        val ticks = wheel.takeHapticTicks()
        if (ticks > 0) Log.info("轮盘触觉 tick ×$ticks")
        for (event in wheel.drainEvents()) {
            when (event) {
                is WheelEvent.Opened -> Log.info("轮盘展开（${event.pluginId}）")
                is WheelEvent.Closed -> Log.info("轮盘收起（reason=${event.reason}）")
                is WheelEvent.Hover -> Log.info("轮盘悬停 slot=${event.slotId ?: "-"} plugin=${event.pluginId}")
                is WheelEvent.Cancel -> Log.info("轮盘取消（${event.pluginId}）")
                is WheelEvent.DeclarationUpdated -> Log.info("轮盘声明更新（${event.pluginId}）")
                is WheelEvent.OperateToggle -> {
                    Log.info("轮盘操作模式切换请求 enter=${event.enter}（${event.pluginId}）")
                    windowManager.setOperateMode(event.enter, nowMs)
                    if (event.enter && windowManager.activeKey == null) windowManager.setActiveWindow(MAIN_KEY, nowMs)
                }
                is WheelEvent.SlotSelected -> {
                    Log.info(
                        "轮盘选择 slot=${event.slotId} action=${event.action} payload=${event.payload} plugin=${event.pluginId}",
                    )
                    when {
                        event.action == WheelDefaults.OPERATE_ACTION && event.slotId == WheelDefaults.OPERATE_SLOT_ID -> {
                            val next = !windowManager.operateMode
                            windowManager.setOperateMode(next, nowMs)
                            if (next && windowManager.activeKey == null) {
                                windowManager.setActiveWindow(MAIN_KEY, nowMs)
                            }
                        }
                        event.action.startsWith("demo.") -> Log.info("演示轮盘行为：${event.action}")
                    }
                }
            }
        }
    }

    private fun logEvents(windowManager: WindowManager) {
        for (event in windowManager.drainEvents()) {
            val s = event.state
            Log.info(
                "窗口事件 ${event.type} key=${event.key} seq=${event.seq} src=${event.source} " +
                    "operate=${s.operateMode} active=${s.activeKey} locked=${s.locked} " +
                    "size=${s.logicalSize.widthDp.toInt()}x${s.logicalSize.heightDp.toInt()} dpi=${s.dpi} " +
                    "lod=${s.lod.tier}@${s.lod.angularDeg.toInt()}° tex=${s.lod.texWidth}x${s.lod.texHeight}",
            )
        }
    }

    /** 归一化窗口表面坐标 → 内容区局部 dp 坐标。 */
    private fun contentPoint(entry: WindowEntry, nx: Float, ny: Float): Pair<Float, Float> {
        val layout = entry.layout()
        return (nx * layout.surfaceWidth) to (ny * layout.surfaceHeight - layout.content.y)
    }

    private fun forwardPointerMove(windowManager: WindowManager, key: String, nx: Float, ny: Float) {
        val entry = windowManager.window(key) ?: return
        val pw = windows[key] ?: return
        val layout = entry.layout()
        if (pw.runtime.viewportWidth != layout.content.width || pw.runtime.viewportHeight != layout.content.height) {
            pw.runtime.resize(layout.content.width, layout.content.height)
        }
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerMove(cx, cy)
    }

    private fun forwardPointerDown(windowManager: WindowManager, key: String, nx: Float, ny: Float, button: Int) {
        val entry = windowManager.window(key) ?: return
        val pw = windows[key] ?: return
        val layout = entry.layout()
        if (pw.runtime.viewportWidth != layout.content.width || pw.runtime.viewportHeight != layout.content.height) {
            pw.runtime.resize(layout.content.width, layout.content.height)
        }
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerDown(cx, cy, button)
    }

    private fun forwardPointerUp(windowManager: WindowManager, key: String, nx: Float, ny: Float, button: Int) {
        val entry = windowManager.window(key) ?: return
        val pw = windows[key] ?: return
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerUp(cx, cy, button)
    }

    private fun forwardPointerWheel(windowManager: WindowManager, key: String, nx: Float, ny: Float, delta: Float) {
        val entry = windowManager.window(key) ?: return
        val pw = windows[key] ?: return
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onWheel(cx, cy, delta)
    }

    private fun resolveMockOpenVrDll(ctx: PluginContext): String {
        val trimmed = ctx.dataDir.trimEnd('\\', '/')
        val separator = trimmed.lastIndexOfAny(charArrayOf('\\', '/'))
        if (separator > 0) {
            val dataRoot = trimmed.substring(0, separator)
            val candidate = "$dataRoot\\ovr-mock\\openvr_api.dll"
            if (fileExists(candidate)) return candidate
        }
        return ""
    }

    private fun fileExists(path: String): Boolean = memScoped {
        val attributes = GetFileAttributesW(path.wcstr.ptr)
        attributes != 0xFFFFFFFFu
    }

    private fun envString(name: String, fallback: String): String =
        getenv(name)?.toKString()?.trim().takeUnless { it.isNullOrEmpty() } ?: fallback

    private fun envFloat(name: String, fallback: Float): Float =
        envString(name, "").toFloatOrNull() ?: fallback

    private fun envFlag(name: String, default: Boolean): Boolean {
        val raw = envString(name, "").lowercase()
        if (raw.isEmpty()) return default
        return raw !in listOf("0", "false", "off", "no")
    }

    private fun writeText(target: CPointer<ByteVar>, capacity: Int, text: String) {
        val bytes = text.encodeToByteArray()
        val length = minOf(bytes.size, capacity - 1)
        for (i in 0 until length) target[i] = bytes[i]
        target[length] = 0
    }

    companion object {
        private const val MAIN_KEY = "keel-xr.ui.gallery"
        private const val NOTES_KEY = "keel-xr.ui.notes"
        private const val PLUGIN_ID = "keel-plugin-xr-ui"
    }
}
