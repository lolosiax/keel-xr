package moe.lolosia.keelxr.plugin

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import keelxrui.KEEL_XR_UI_ABI_VERSION
import keelxrui.KEEL_XR_UI_CAPTURE_MODE_CYLINDER
import keelxrui.KEEL_XR_UI_EVENT_GIZMO_MODIFIER
import keelxrui.KEEL_XR_UI_EVENT_DRAG_POSE
import keelxrui.KEEL_XR_UI_EVENT_STICK_DEBUG
import keelxrui.KEEL_XR_UI_EVENT_KEY_BACKSPACE
import keelxrui.KEEL_XR_UI_EVENT_KEY_CHAR
import keelxrui.KEEL_XR_UI_EVENT_KEY_CLOSE
import keelxrui.KEEL_XR_UI_EVENT_KEY_ENTER
import keelxrui.KEEL_XR_UI_EVENT_KEY_ESC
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
import moe.lolosia.keel.api.annotation.PublicApi
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelHostMode
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.api.WindowAspect
import moe.lolosia.keelxr.api.WindowCapabilities
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEventSource
import moe.lolosia.keelxr.api.WindowFramePayload
import moe.lolosia.keelxr.api.WindowInputEvent
import moe.lolosia.keelxr.api.WindowInputType
import moe.lolosia.keelxr.api.WindowPlacementMode
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.WindowStateSnapshot
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.ui.gallery.NotificationScreen
import moe.lolosia.keelxr.ui.gizmo.GizmoCompositor
import moe.lolosia.keelxr.ui.gizmo.GizmoController
import moe.lolosia.keelxr.ui.gizmo.GizmoMetrics
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.ime.XrKeyboardPopup
import moe.lolosia.keelxr.ui.ime.KeyboardInputTarget
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.keelxr.ui.window.WindowCompositor
import moe.lolosia.keelxr.ui.window.WindowEffect
import moe.lolosia.keelxr.ui.window.WindowEntry
import moe.lolosia.keelxr.ui.window.WindowManager
import moe.lolosia.keelxr.ui.window.WindowPersistedState
import moe.lolosia.keelxr.ui.window.WindowDrag
import moe.lolosia.keelxr.ui.window.WindowPointerAction
import moe.lolosia.keelxr.ui.window.WindowPose
import moe.lolosia.keelxr.ui.window.WindowStatePersistence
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

    /** 外部插件注册的窗口（内容由拥有者经 window-frame 通道提交 KXDL 帧）。 */
    private class ExternalWindow(
        val key: String,
        val owner: String,
        var content: DisplayList,
        var contentRevision: Int,
    ) {
        var lastContentRevision: Int = -1
        var lastChromeEpoch: Int = -1
        var submittedRevision: Int = -1
    }

    /** 外部插件 @PublicApi 调用/内容帧提交，统一排进事件循环串行处理。 */
    private sealed class HostCommand {
        class UpdateWheel(val declaration: WheelDeclaration, val reply: CompletableDeferred<String>) : HostCommand()
        class RemoveWheel(val pluginId: String, val reply: CompletableDeferred<String>) : HostCommand()
        class SetWheelVisible(val visible: Boolean, val reply: CompletableDeferred<String>) : HostCommand()
        class SetSystemOperate(val enabled: Boolean, val reply: CompletableDeferred<String>) : HostCommand()
        class RegisterWindow(val declaration: WindowDeclaration, val reply: CompletableDeferred<String>) : HostCommand()
        class UpdateWindow(val declaration: WindowDeclaration, val reply: CompletableDeferred<String>) : HostCommand()
        class UnregisterWindow(val key: String, val reply: CompletableDeferred<String>) : HostCommand()
        class SetWindowVisible(val key: String, val visible: Boolean, val reply: CompletableDeferred<String>) : HostCommand()
        class IsWindowClosed(val key: String, val reply: CompletableDeferred<Boolean>) : HostCommand()
        class GetWindowState(val key: String, val reply: CompletableDeferred<WindowStateSnapshot?>) : HostCommand()
        class SetWindowGeometry(
            val key: String,
            val logicalWidthDp: Float,
            val logicalHeightDp: Float,
            val dpi: Float,
            val widthMetersAtDpi1: Float,
            val reply: CompletableDeferred<String>,
        ) : HostCommand()
        class SetWindowPose(
            val key: String,
            val azimuthDeg: Float,
            val radiusMeters: Float,
            val heightMeters: Float,
            val yawDeg: Float,
            val pitchDeg: Float,
            val rollDeg: Float,
            val reply: CompletableDeferred<String>,
        ) : HostCommand()
        class SetWindowPlacement(
            val key: String,
            val placement: WindowPlacementMode,
            val followDistance: Float,
            val reply: CompletableDeferred<String>,
        ) : HostCommand()
        class SetWindowOpacity(val key: String, val opacity: Float, val reply: CompletableDeferred<String>) : HostCommand()
        class SetWindowLodOverride(val key: String, val tier: String, val reply: CompletableDeferred<String>) : HostCommand()
        class SubmitFrame(val source: String, val payload: WindowFramePayload) : HostCommand()
        class SetWindowTextInput(val key: String, val focused: Boolean, val source: String) : HostCommand()
    }

    private var context: PluginContext? = null
    private var api: KeelXrApi? = null
    private var job: Job? = null
    private var manager: WindowManager? = null
    private var wheel: WheelManager? = null
    private val windows: MutableMap<String, PluginWindow> = mutableMapOf()
    private val externalWindows: MutableMap<String, ExternalWindow> = mutableMapOf()
    /** 全部外部窗口（含已关闭/当前未注册）的最近状态，按稳定 key 保存，避免历史丢失。 */
    private val externalWindowStates: MutableMap<String, XrUiWindowSettings> = mutableMapOf()
    /** 关闭后窗口条目已移除，保留最近 owner 以便 CLOSED 事件仍可按 ownerPluginId 投递。 */
    private val lastExternalOwners: MutableMap<String, String> = mutableMapOf()
    private val commands: Channel<HostCommand> = Channel(Channel.UNLIMITED)
    private var configuredRuntime: String = ""
    /** 当前在外部窗口中持有文本输入焦点的窗口 key（由拥有者经 window-text-input 通道上报）。 */
    private var externalKeyboardKey: String? = null
    /** 事件循环持有的键盘弹窗与文本目标（供受管窗口指针转发函数读取）。 */
    private var keyboardPopupRef: XrKeyboardPopup? = null
    private var keyboardTargetKeyRef: String? = null
    /** Windows 系统输入法隐藏宿主（IMM32/TSF）与桥接适配器。 */
    private var imeHost: ImeHostApi? = null
    private var imeBridge: ImeBridgeAdapter? = null

    private companion object {
        private const val MAIN_KEY = "keel-xr.ui.gallery"
        private const val NOTES_KEY = "keel-xr.ui.notes"
        private const val KEYBOARD_OVERLAY_KEY = "keel-xr.ui.keyboard"
        /** 键盘弹窗默认位置（正前较近处，便于阅读）；用户移动/缩放后的位姿与大小/DPI 会持久化恢复。 */
        private const val KEYBOARD_FIXED_RADIUS = 0.75f
        private const val KEYBOARD_FIXED_HEIGHT = 0.85f
        private const val PLUGIN_ID = XrHostProtocol.HOST_PLUGIN_ID
        private const val SETTINGS_SECTION = "xrUi"
        private val HOST_WINDOW_KEYS = setOf(MAIN_KEY, NOTES_KEY)
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_FRAME) {
            val payload = XrHostProtocol.decodeWindowFrame(message.payload)
            if (payload != null) {
                commands.trySend(HostCommand.SubmitFrame(message.source, payload))
                return ByteArray(0)
            }
            Log.warn("窗口内容帧解码失败（source=${message.source}）")
            return null
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_TEXT_INPUT) {
            val state = XrHostProtocol.decodeWindowTextInputState(message.payload)
            if (state != null) {
                commands.trySend(HostCommand.SetWindowTextInput(state.key, state.focused, message.source))
                return ByteArray(0)
            }
            Log.warn("窗口文本输入状态解码失败（source=${message.source}）")
            return null
        }
        return null
    }

    // ---- 宿主桥接 @PublicApi：供外部插件（如 vrc-panel）注册窗口/轮盘槽位并收回事件 ----

    /** 写入/更新调用方插件的轮盘声明（槽位、二级子菜单、模式、显隐）；返回空串表示成功。 */
    @PublicApi
    suspend fun updateWheelDeclaration(declaration: WheelDeclaration): String =
        submitHostCommand { HostCommand.UpdateWheel(declaration, it) }

    /** 移除指定插件 id 的轮盘声明（含其槽位与子菜单）。 */
    @PublicApi
    suspend fun removeWheelDeclaration(pluginId: String): String =
        submitHostCommand { HostCommand.RemoveWheel(pluginId, it) }

    /** 系统轮盘显隐开关。 */
    @PublicApi
    suspend fun setWheelVisible(visible: Boolean): String =
        submitHostCommand { HostCommand.SetWheelVisible(visible, it) }

    /** 系统内置左扇区（只读模式）开关；关闭后左扇区可被插件占用。 */
    @PublicApi
    suspend fun setSystemOperateSlotEnabled(enabled: Boolean): String =
        submitHostCommand { HostCommand.SetSystemOperate(enabled, it) }

    /**
     * 注册外部窗口（key 全局唯一；`ownerPluginId` 决定事件投递目标，留空则会话归宿主自身）。
     * 窗口边框/操作/捕获/设置/LOD 由宿主管理；内容由拥有者经 Messenger `keel-xr/window-frame` 提交。
     */
    @PublicApi
    suspend fun registerWindow(declaration: WindowDeclaration): String =
        submitHostCommand { HostCommand.RegisterWindow(declaration, it) }

    /** 更新已注册外部窗口的标题与能力（key/几何请通过窗口事件或在宿主设置中调整）。 */
    @PublicApi
    suspend fun updateWindow(declaration: WindowDeclaration): String =
        submitHostCommand { HostCommand.UpdateWindow(declaration, it) }

    /** 注销外部窗口（销毁 Overlay 与内容缓存）。 */
    @PublicApi
    suspend fun unregisterWindow(key: String): String =
        submitHostCommand { HostCommand.UnregisterWindow(key, it) }

    /** 外部窗口显隐控制。 */
    @PublicApi
    suspend fun setWindowVisible(key: String, visible: Boolean): String =
        submitHostCommand { HostCommand.SetWindowVisible(key, visible, it) }

    /** 查询窗口是否已被用户通过窗口边框关闭（查持久化记录；无记录或当前已注册返回 false）。 */
    @PublicApi
    suspend fun isWindowClosed(key: String): Boolean =
        submitHostCommandTyped(false) { HostCommand.IsWindowClosed(key, it) }

    /** 查询窗口当前状态快照；窗口已关闭/未注册时按持久化记录重建，无记录返回 null。 */
    @PublicApi
    suspend fun getWindowState(key: String): WindowStateSnapshot? =
        submitHostCommandTyped<WindowStateSnapshot?>(null) { HostCommand.GetWindowState(key, it) }

    /** 设置窗口逻辑尺寸、DPI 与 dpi=1 物理宽度；空串成功。 */
    @PublicApi
    suspend fun setWindowGeometry(
        key: String,
        logicalWidthDp: Float,
        logicalHeightDp: Float,
        dpi: Float,
        widthMetersAtDpi1: Float,
    ): String = submitHostCommand {
        HostCommand.SetWindowGeometry(key, logicalWidthDp, logicalHeightDp, dpi, widthMetersAtDpi1, it)
    }

    /** 设置窗口极坐标位姿与局部旋转（度）；空串成功。 */
    @PublicApi
    suspend fun setWindowPose(
        key: String,
        azimuthDeg: Float,
        radiusMeters: Float,
        heightMeters: Float,
        yawDeg: Float,
        pitchDeg: Float,
        rollDeg: Float,
    ): String = submitHostCommand {
        HostCommand.SetWindowPose(key, azimuthDeg, radiusMeters, heightMeters, yawDeg, pitchDeg, rollDeg, it)
    }

    /** 设置窗口放置模式（WORLD/FOLLOW_HEAD）与跟随距离（米）；空串成功。 */
    @PublicApi
    suspend fun setWindowPlacement(
        key: String,
        placement: WindowPlacementMode,
        followDistance: Float,
    ): String = submitHostCommand {
        HostCommand.SetWindowPlacement(key, placement, followDistance, it)
    }

    /** 设置窗口 Overlay 不透明度（0.3~1.0，宿主夹取）；空串成功。 */
    @PublicApi
    suspend fun setWindowOpacity(key: String, opacity: Float): String =
        submitHostCommand { HostCommand.SetWindowOpacity(key, opacity, it) }

    /** 覆盖分辨率分档：`AUTO`（空等同）/`LOW`/`MEDIUM`/`HIGH`；空串成功。 */
    @PublicApi
    suspend fun setWindowLodOverride(key: String, tier: String): String =
        submitHostCommand { HostCommand.SetWindowLodOverride(key, tier, it) }

    private suspend fun submitHostCommand(build: (CompletableDeferred<String>) -> HostCommand): String {
        if (api == null) return "宿主未启动"
        val reply = CompletableDeferred<String>()
        if (!commands.trySend(build(reply)).isSuccess) return "宿主繁忙"
        return withTimeoutOrNull(3000L) { reply.await() } ?: "宿主无响应"
    }

    private suspend fun <T> submitHostCommandTyped(fallback: T, build: (CompletableDeferred<T>) -> HostCommand): T {
        if (api == null) return fallback
        val reply = CompletableDeferred<T>()
        if (!commands.trySend(build(reply)).isSuccess) return fallback
        return withTimeoutOrNull(3000L) { reply.await() } ?: fallback
    }

    override fun onEnable() {
        val ctx = context ?: return
        if (api != null) return
        val nativeDir = runCatching { ctx.materialize("native") }
            .onFailure { Log.warn("物化原生资源失败：${it.message}") }
            .getOrNull() ?: return
        // 系统输入法隐藏宿主（IMM32）：先把 IME DLL 起起来，VR 键盘弹窗再挂桥
        run {
            val imeDll = "$nativeDir\\keel_xr_ime_host.dll"
            val loadedIme = ImeHostApi.load(imeDll)
            if (loadedIme == null) {
                Log.warn("加载 keel_xr_ime_host.dll 失败：$imeDll（VR 键盘将只能直输 ASCII）")
            } else {
                val rc = loadedIme.start()
                if (rc == 0) {
                    imeHost = loadedIme
                    imeBridge = ImeBridgeAdapter { imeHost }
                    Log.info("IME 原生宿主已启动：keel_xr_ime_host.dll（ABI=${loadedIme.abiVersion()}）")
                } else {
                    Log.warn("启动 IME 原生宿主失败：rc=$rc（${loadedIme.lastError()}）")
                    loadedIme.close()
                }
            }
        }
        val dllPath = "$nativeDir\\keel_xr_openvr.dll"
        val loaded = KeelXrApi.load(dllPath)
        if (loaded == null) {
            Log.warn("加载 keel_xr_openvr.dll 失败：$dllPath")
            return
        }
        val persisted = runCatching { ctx.config.read(XrUiPluginSettings.serializer(), SETTINGS_SECTION) }.getOrNull()
        configuredRuntime = persisted?.runtime.orEmpty()
        val runtimeLabel = startSession(loaded, ctx, configuredRuntime)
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
        seedExternalWindowStates(persisted)
        if (persisted != null) applyPersistedSettings(windowManager, wheelManager, persisted)
        applyEffects(loaded, windowManager, wheelManager)
        logEvents(windowManager, windowManager.window(MAIN_KEY))
        wheelManager.drainEvents()
        val operate = envFlag("KEEL_XR_OPERATE", default = false)
        windowManager.setOperateMode(operate, 0L)
        if (operate && windowManager.activeKey == null) {
            windowManager.setActiveWindow(MAIN_KEY, 0L)
        }
        if (operate && envFlag("KEEL_XR_AXES", default = false)) {
            windowManager.window(MAIN_KEY)?.axesEnabled = true
        }
        logEvents(windowManager, windowManager.window(MAIN_KEY))
        api = loaded
        manager = windowManager
        wheel = wheelManager
        job = ctx.scope.launch(ctx.dispatchers.io) { pump(loaded, windowManager, wheelManager) }
        Log.info("Keel XR UI 已启动（$runtimeLabel，窗口=${windowManager.windows().joinToString { it.key }}）")
    }

    override fun onDisable() {
        imeBridge = null
        val ime = imeHost
        imeHost = null
        if (ime != null) {
            runCatching { ime.cancelComposition() }
            runCatching { ime.blur() }
            runCatching { ime.stop() }
            runCatching { ime.close() }
        }
        keyboardPopupRef = null
        keyboardTargetKeyRef = null
        val loaded = api ?: return
        val runningJob = job
        job = null
        val lastManager = manager
        val lastWheel = wheel
        if (lastManager != null && lastWheel != null) saveSettings(lastManager, lastWheel)
        api = null
        manager = null
        wheel = null
        runBlocking { runningJob?.cancelAndJoin() }
        while (true) {
            val cmd = commands.tryReceive().getOrNull() ?: break
            when (cmd) {
                is HostCommand.UpdateWheel -> cmd.reply.complete("宿主已停止")
                is HostCommand.RemoveWheel -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWheelVisible -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetSystemOperate -> cmd.reply.complete("宿主已停止")
                is HostCommand.RegisterWindow -> cmd.reply.complete("宿主已停止")
                is HostCommand.UpdateWindow -> cmd.reply.complete("宿主已停止")
                is HostCommand.UnregisterWindow -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWindowVisible -> cmd.reply.complete("宿主已停止")
                is HostCommand.IsWindowClosed -> cmd.reply.complete(false)
                is HostCommand.GetWindowState -> cmd.reply.complete(null)
                is HostCommand.SetWindowGeometry -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWindowPose -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWindowPlacement -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWindowOpacity -> cmd.reply.complete("宿主已停止")
                is HostCommand.SetWindowLodOverride -> cmd.reply.complete("宿主已停止")
                is HostCommand.SubmitFrame -> Unit
                is HostCommand.SetWindowTextInput -> Unit
            }
        }
        externalWindows.clear()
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
        if (VrcColorSchemePresets.byId(themeId) != null) windowManager.applyThemeId(themeId)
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

        // 宿主演示窗口默认不创建，避免业务插件启动时出现无关悬浮窗；演示/联调设置 KEEL_XR_DEMO_WINDOWS=1。
        if (envFlag("KEEL_XR_DEMO_WINDOWS", default = false)) {
            val mainDeclaration = WindowDeclaration(
                key = MAIN_KEY,
                title = "窗口与材质示例",
                aspect = WindowAspect.LANDSCAPE_16_9,
                logicalSizePx = WindowSize.Landscape16x9,
                widthMetersAtDpi1 = envFloat("KEEL_XR_OVERLAY_WIDTH", 1.125f),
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
                    widthMetersAtDpi1 = 0.6875f,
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
        }
        // 注册到原生多窗口宿主（每个窗口独立 Overlay 贴图 + 位姿）
        val stereo = envFlag("KEEL_XR_STEREO", default = false)
        for (entry in windowManager.windows()) {
            registerNativeWindow(loaded, entry, stereo)
        }
        // 系统轮盘：系统内置左扇区（只读模式）始终可用。
        // 示例槽位会占用真实扇区，生产默认不注册（避免挤掉下游插件槽位）；演示/联调时设置 KEEL_XR_DEMO_WHEEL=1。
        val wheelManager = WheelManager(theme)
        val demoWheel = envFlag("KEEL_XR_DEMO_WHEEL", default = false)
        val externalWheel = envString("KEEL_XR_WHEEL_MODE", "").lowercase() in listOf("external", "ext")
        if (demoWheel || externalWheel) {
            val demoSlots = if (demoWheel) {
                listOf(
                    WheelSlot(
                        id = "$PLUGIN_ID.mute",
                        pluginId = PLUGIN_ID,
                        title = "静音",
                        sector = WheelSector.RIGHT,
                        iconId = "speaker",
                        action = "demo.toggleMute",
                    ),
                    WheelSlot(
                        id = "$PLUGIN_ID.more",
                        pluginId = PLUGIN_ID,
                        title = "更多",
                        sector = WheelSector.UP,
                        iconId = "reset",
                        order = 1,
                        children = listOf(
                            WheelSlot(
                                id = "$PLUGIN_ID.more.reset",
                                title = "重置视图",
                                sector = WheelSector.LEFT,
                                iconId = "reset",
                                action = "demo.resetView",
                            ),
                            WheelSlot(
                                id = "$PLUGIN_ID.more.shot",
                                title = "截图",
                                sector = WheelSector.UP,
                                iconId = "default",
                                action = "demo.screenshot",
                                order = 4,
                            ),
                        ),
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
                )
            } else {
                emptyList()
            }
            wheelManager.updateDeclaration(
                WheelDeclaration(
                    pluginId = PLUGIN_ID,
                    mode = if (externalWheel) WheelHostMode.EXTERNAL else WheelHostMode.SYSTEM_SLOTS,
                    slots = demoSlots,
                ),
            )
        } else {
            Log.info("示例轮盘槽位未注册（默认不占扇区；演示请设置 KEEL_XR_DEMO_WHEEL=1）")
        }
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
        config.anchor_distance_meters = WheelDefaults.WHEEL_FORWARD_METERS
        config.anchor_lateral_meters = 0f
        config.anchor_height_meters = 1.15f
        config.auto_show = 1u
        writeText(config.key, 128, WheelDefaults.WHEEL_OVERLAY_KEY)
        writeText(config.title, 128, "轮盘")
        val rc = api.windowRegister(config.ptr)
        if (rc != 0) Log.warn("注册轮盘窗口失败：$rc（${api.uiLastError()}）")
    }

    /** 在活动窗口前下方弹出传统五排虚拟键盘 Overlay（跟随活动窗口位置，不调用系统键盘）。 */
    private fun registerKeyboardWindow(
        api: KeelXrApi,
        stereo: Boolean,
        popup: XrKeyboardPopup,
    ) = memScoped {
        val config = alloc<keel_xr_window_config>()
        config.abi_version = KEEL_XR_UI_ABI_VERSION.toUInt()
        config.surface_width_dp = popup.surfaceWidthDp.toUInt()
        config.surface_height_dp = popup.surfaceHeightDp.toUInt()
        config.card_width_dp = popup.surfaceWidthDp.toUInt()
        config.card_height_dp = popup.surfaceHeightDp.toUInt()
        config.width_meters_at_dpi1 = XrKeyboardPopup.WIDTH_METERS
        config.dpi = 1f
        config.stereo = if (stereo) 1u else 0u
        config.world_anchor = 1u
        config.anchor_distance_meters = KEYBOARD_FIXED_RADIUS
        config.anchor_lateral_meters = 0f
        config.anchor_height_meters = KEYBOARD_FIXED_HEIGHT
        config.auto_show = 1u
        writeText(config.key, 128, KEYBOARD_OVERLAY_KEY)
        writeText(config.title, 128, "虚拟键盘")
        val rc = api.windowRegister(config.ptr)
        if (rc != 0) {
            Log.warn("注册虚拟键盘弹窗失败：$rc（${api.uiLastError()}）")
            return
        }
        applyKeyboardPopupPose(api)
    }

    private fun applyKeyboardPopupPose(api: KeelXrApi) {
        // 键盘弹窗默认出现在用户正前较近处；默认后仰俯仰角让面板法线朝向眼睛。
        val rc = api.windowSetPolarPose(KEYBOARD_OVERLAY_KEY, 0f, KEYBOARD_FIXED_RADIUS, KEYBOARD_FIXED_HEIGHT)
        if (rc != 0) Log.warn("设置虚拟键盘弹窗位姿失败：$rc（${api.uiLastError()}）")
        val rotRc = api.windowSetRotation(KEYBOARD_OVERLAY_KEY, 0f, XrKeyboardPopup.DEFAULT_PITCH_DEG, 0f)
        if (rotRc != 0) Log.warn("设置虚拟键盘弹窗俯仰失败：$rotRc（${api.uiLastError()}）")
    }

    /**
     * 以可操作窗口（带窗口控件：标题栏、工具栏、DPI 竖条、缩放按钮）模式注册键盘弹窗。
     * 位置固定在前下方，仅恢复用户之前调整过的大小/DPI/俯仰/翻滚。
     */
    private fun registerManagedKeyboard(
        api: KeelXrApi,
        windowManager: WindowManager,
        stereo: Boolean,
        popup: XrKeyboardPopup,
        nowMs: Long,
    ) {
        val declaration = WindowDeclaration(
            key = KEYBOARD_OVERLAY_KEY,
            title = "虚拟键盘",
            aspect = WindowAspect.FREE,
            logicalSizePx = WindowSize(
                widthDp = popup.surfaceWidthDp,
                heightDp = popup.surfaceHeightDp + WindowChromeMetrics.titleHeight,
            ),
            dpi = 1f,
            widthMetersAtDpi1 = XrKeyboardPopup.WIDTH_METERS,
            placement = WindowPlacementMode.WORLD,
            capabilities = WindowCapabilities(
                resizable = true,
                dpiAdjustable = true,
                movable = true,
                closable = false,
                gizmoEnabled = true,
            ),
            azimuthDeg = 0f,
            radiusMeters = KEYBOARD_FIXED_RADIUS,
            heightMeters = KEYBOARD_FIXED_HEIGHT,
            pitchDeg = XrKeyboardPopup.DEFAULT_PITCH_DEG,
        )
        val entry = windowManager.addWindow(declaration)
        val persisted = externalWindowStates[KEYBOARD_OVERLAY_KEY]
        if (persisted != null) {
            val restored = persisted.toPersistedState().copy(closed = false)
            WindowStatePersistence.apply(
                windowManager,
                KEYBOARD_OVERLAY_KEY,
                restored,
                nowMs,
                WindowEventSource.SETTINGS,
                force = true,
            )
        }
        registerNativeWindow(api, entry, stereo)
        Log.info(
            "虚拟键盘窗口控件已启用：${entry.logicalWidthDp.toInt()}x${entry.logicalHeightDp.toInt()} " +
                "dpi=${entry.dpi} 距=${entry.pose.radiusMeters}m 高=${entry.pose.heightMeters}m",
        )
    }

    /** 保存键盘窗口控件中用户调整过的位置/大小/DPI/俯仰等，并移除受管窗口。 */
    private fun persistManagedKeyboard(windowManager: WindowManager, wheel: WheelManager) {
        val entry = windowManager.window(KEYBOARD_OVERLAY_KEY) ?: return
        val captured = WindowStatePersistence.capture(entry, closed = false).copy(closed = false)
        externalWindowStates[KEYBOARD_OVERLAY_KEY] = captured.toWindowSettings()
        windowManager.removeWindow(KEYBOARD_OVERLAY_KEY)
        saveSettings(windowManager, wheel)
    }

    private fun registerNativeWindow(api: KeelXrApi, entry: WindowEntry, stereo: Boolean) = memScoped {
        val layout = entry.layout()
        val config = alloc<keel_xr_window_config>()
        config.abi_version = KEEL_XR_UI_ABI_VERSION.toUInt()
        config.surface_width_dp = layout.surfaceWidth.toUInt()
        config.surface_height_dp = layout.surfaceHeight.toUInt()
        config.card_width_dp = layout.cardWidth.toUInt()
        config.card_height_dp = layout.cardHeight.toUInt()
        config.width_meters_at_dpi1 = entry.widthMetersAtDpi1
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

    private fun startSession(api: KeelXrApi, ctx: PluginContext, configuredRuntime: String): String? {
        val envDll = getenv("KEEL_XR_OPENVR_DLL")?.toKString().orEmpty().trim()
        val envRuntime = getenv("KEEL_XR_RUNTIME")?.toKString().orEmpty().trim().lowercase()
        // 显式模式：环境变量优先，其次插件配置 xrUi.runtime；vr/steamvr 只用 SteamVR（不回退 mock），mock 只用 ovr-mock
        val runtimeMode = envRuntime.ifEmpty { configuredRuntime.trim().lowercase() }
        val forceSteamVr = runtimeMode == "vr" || runtimeMode == "steamvr"
        val forceMock = runtimeMode == "mock" || runtimeMode == "ovr-mock"
        val mockDll = resolveMockOpenVrDll(ctx)
        if (forceMock && mockDll.isBlank()) {
            Log.warn("已显式指定 runtime=mock，但未找到 ovr-mock 的 openvr_api.dll")
            return null
        }
        val candidates = buildList {
            when {
                forceMock -> add(mockDll to "ovr-mock（显式）")
                forceSteamVr -> {
                    if (envDll.isNotBlank() && fileExists(envDll)) add(envDll to "自定义 openvr_api.dll")
                    add("" to "SteamVR")
                }
                else -> {
                    if (mockDll.isNotBlank()) add(mockDll to "ovr-mock")
                    if (envDll.isNotBlank() && fileExists(envDll)) add(envDll to "自定义 openvr_api.dll")
                    add("" to "SteamVR")
                }
            }
        }
        Log.info("OpenVR 运行时选择：mode=${runtimeMode.ifEmpty { "auto" }} candidates=${candidates.joinToString { it.second }}")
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
        var lastOperate = false
        var capturedKey: String? = null

        var capturedMode = 0
        var dragPoseCount = 0
        var captureRebasePending = false
        var capturedMoveCount = 0
        var nativeCaptureMoveCount = 0
        var fallbackMoveCount = 0
        var dragMinX = 1e9f
        var dragMaxX = -1e9f
        var dragMinY = 1e9f
        var dragMaxY = -1e9f
        // 多点触控：按 pointer 身份分别记录各指针悬停的窗口/坐标与内容区按下状态
        val pointerKeys = mutableMapOf<Int, String?>()
        val pointerNx = mutableMapOf<Int, Float>()
        val pointerNy = mutableMapOf<Int, Float>()
        val contentPressedKeys = mutableMapOf<Int, String>()
        var wheelRegistered = false
        var wheelRevision = 0
        var wheelLastSignature = -1
        var keyboardPopup: XrKeyboardPopup? = null
        var keyboardRegistered = false
        var keyboardChromeMode = false
        var keyboardRevision = 0
        var keyboardLastVersion = -1
        var keyboardManagedLastVersion = -1
        var keyboardManagedLastEpoch = -1
        var keyboardManagedLastWidth = -1f
        var keyboardManagedLastHeight = -1f
        var keyboardTargetKey: String? = null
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
                        val pointer = event.pointer
                        when (type) {
                            KEEL_XR_UI_EVENT_POINTER_MOVE -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerMove(event.x, event.y)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == KEYBOARD_OVERLAY_KEY && !keyboardChromeMode) {
                                    keyboardPopup?.onPointerMove(event.x, event.y, pointer)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    pointerKeys[pointer] = wKey
                                    pointerNx[pointer] = event.x
                                    pointerNy[pointer] = event.y
                                    wheel.onPointerMove(event.x, event.y, nowMs)
                                } else {
                                    val capturedDrag = wKey != null && wKey == capturedKey &&
                                        windowManager.window(wKey)?.drag != null
                                    if (wKey != pointerKeys[pointer]) {
                                        val oldKey = pointerKeys[pointer]
                                        if (oldKey != null && !capturedDrag &&
                                            pointerKeys.none { it.key != pointer && it.value == oldKey }
                                        ) {
                                            windowManager.onPointerMove(null, -1f, -1f, nowMs, pointer)
                                        }
                                        pointerKeys[pointer] = wKey
                                    }
                                    pointerNx[pointer] = event.x
                                    pointerNy[pointer] = event.y
                                    if (capturedDrag && wKey != null) {
                                        capturedMoveCount += 1
                                        if (event.wheel > 7000f) {
                                            nativeCaptureMoveCount += 1
                                            if (event.x < dragMinX) dragMinX = event.x
                                            if (event.x > dragMaxX) dragMaxX = event.x
                                            if (event.y < dragMinY) dragMinY = event.y
                                            if (event.y > dragMaxY) dragMaxY = event.y
                                            if (captureRebasePending) {
                                                captureRebasePending = false
                                                windowManager.rebaseDrag(wKey, event.x, event.y)
                                            }
                                            windowManager.onDragPointerMove(wKey, event.x, event.y, nowMs)
                                        } else {
                                            // 捕获激活前残留的 SteamVR 鼠标移动直接忽略，等待原生捕获坐标作为基准
                                            fallbackMoveCount += 1
                                        }
                                    } else {
                                        if (capturedKey != null && windowManager.window(capturedKey)?.drag != null) {
                                            fallbackMoveCount += 1
                                        }
                                        val action = windowManager.onPointerMove(wKey, event.x, event.y, nowMs, pointer)
                                        if (wKey != null && action == WindowPointerAction.CONTENT) {
                                            forwardPointerMove(windowManager, wKey, event.x, event.y, pointer)
                                        }
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_POINTER_DOWN -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerDown(event.x, event.y, nowMs)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == KEYBOARD_OVERLAY_KEY && !keyboardChromeMode) {
                                    keyboardPopup?.onPointerDown(event.x, event.y, pointer)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    pointerKeys[pointer] = wKey
                                    pointerNx[pointer] = event.x
                                    pointerNy[pointer] = event.y
                                    wheel.onPointerDown(event.x, event.y, nowMs)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == null) {
                                    windowManager.onOutsidePointerDown(nowMs, pointer)
                                    contentPressedKeys.remove(pointer)
                                } else {
                                    if (wKey != pointerKeys[pointer]) {
                                        val oldKey = pointerKeys[pointer]
                                        if (oldKey != null &&
                                            pointerKeys.none { it.key != pointer && it.value == oldKey }
                                        ) {
                                            windowManager.onPointerMove(null, -1f, -1f, nowMs, pointer)
                                        }
                                        pointerKeys[pointer] = wKey
                                    }
                                    pointerNx[pointer] = event.x
                                    pointerNy[pointer] = event.y
                                    val action = windowManager.onPointerDown(wKey, event.x, event.y, nowMs, pointer)
                                    if (action == WindowPointerAction.CONTENT) {
                                        contentPressedKeys[pointer] = wKey
                                        forwardPointerDown(windowManager, wKey, event.x, event.y, event.button, pointer)
                                    } else {
                                        contentPressedKeys.remove(pointer)
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_POINTER_UP -> {
                                if (gizmo != null && wKey != null && wKey == gizmoOverlayKey) {
                                    gizmo.onPointerUp(nowMs)
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == KEYBOARD_OVERLAY_KEY && !keyboardChromeMode) {
                                    val target = keyboardTargetFor(keyboardTargetKey)
                                    val handled = keyboardPopup?.onPointerUp(event.x, event.y, target, pointer) ?: false
                                    if (handled) Log.info("虚拟键盘弹窗按键已触发（目标窗口=$keyboardTargetKey pointer=$pointer）")
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == WheelDefaults.WHEEL_OVERLAY_KEY) {
                                    contentPressedKeys.remove(pointer)
                                } else if (wKey == null) {
                                    contentPressedKeys.remove(pointer)
                                    windowManager.onOutsidePointerUp(nowMs, pointer)
                                    pointerKeys.remove(pointer)
                                } else {
                                    pointerNx[pointer] = event.x
                                    pointerNy[pointer] = event.y
                                    val pressedKey = contentPressedKeys.remove(pointer)
                                    if (pressedKey == wKey) {
                                        forwardPointerUp(windowManager, wKey, event.x, event.y, event.button, pointer)
                                        windowManager.onPointerUp(wKey, event.x, event.y, nowMs, pointer)
                                    } else {
                                        windowManager.onPointerUp(wKey, event.x, event.y, nowMs, pointer)
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_STICK_DEBUG -> {
                                Log.info("摇杆调试：$key")
                            }
                            KEEL_XR_UI_EVENT_DRAG_POSE -> {
                                if (wKey != null &&
                                    windowManager.applyDragPose(wKey, event.x, event.y, event.wheel)
                                ) {
                                    dragPoseCount += 1
                                }
                            }
                            KEEL_XR_UI_EVENT_WHEEL -> {
                                val wheelPointer = pointerKeys.entries.firstOrNull { it.value == wKey }?.key ?: pointer
                                if (wKey != null && windowManager.canRouteContent(wKey)) {
                                    forwardPointerWheel(
                                        windowManager,
                                        wKey,
                                        pointerNx[wheelPointer] ?: -1f,
                                        pointerNy[wheelPointer] ?: -1f,
                                        event.wheel,
                                    )
                                }
                            }
                            KEEL_XR_UI_EVENT_KEY_CHAR,
                            KEEL_XR_UI_EVENT_KEY_BACKSPACE,
                            KEEL_XR_UI_EVENT_KEY_ENTER,
                            KEEL_XR_UI_EVENT_KEY_CLOSE -> {
                                val activeKeyRaw = windowManager.keyboardTargetKey()
                                val activeKey = if (activeKeyRaw == KEYBOARD_OVERLAY_KEY) keyboardTargetKey else activeKeyRaw
                                if (wKey != null && activeKey == wKey) {
                                    val pw = windows[wKey]
                                    if (pw != null) {
                                        when (type) {
                                            KEEL_XR_UI_EVENT_KEY_CHAR -> pw.runtime.onKeyChar(event.codepoint.toInt())
                                            KEEL_XR_UI_EVENT_KEY_BACKSPACE -> pw.runtime.onKeyBackspace()
                                            KEEL_XR_UI_EVENT_KEY_ENTER -> pw.runtime.onKeyEnter()
                                            KEEL_XR_UI_EVENT_KEY_CLOSE -> pw.runtime.onKeyClose()
                                        }
                                    } else {
                                        when (type) {
                                            KEEL_XR_UI_EVENT_KEY_CHAR -> forwardExternalInput(
                                                windowManager, wKey, WindowInputType.KEY_CHAR,
                                                codepoint = event.codepoint.toInt(),
                                            )
                                            KEEL_XR_UI_EVENT_KEY_BACKSPACE -> forwardExternalInput(windowManager, wKey, WindowInputType.KEY_BACKSPACE)
                                            KEEL_XR_UI_EVENT_KEY_ENTER -> forwardExternalInput(windowManager, wKey, WindowInputType.KEY_ENTER)
                                            KEEL_XR_UI_EVENT_KEY_CLOSE -> forwardExternalInput(windowManager, wKey, WindowInputType.KEY_CLOSE)
                                        }
                                    }
                                }
                            }
                            KEEL_XR_UI_EVENT_KEY_ESC -> {
                                if (windowManager.closeSettings(nowMs)) Log.info("设置对话框已关闭（Esc）")
                            }
                            KEEL_XR_UI_EVENT_GIZMO_MODIFIER -> {
                                val held = event.codepoint.toInt() == 0
                                gizmo?.updateSnapEnabled(!held)
                                Log.info("坐标轴握持修饰键 held=$held snap=${!held}")
                            }
                            KEEL_XR_UI_EVENT_OPERATE -> {
                                val mode = event.codepoint.toInt()
                                val next = when (mode) {
                                    1 -> true
                                    2 -> false
                                    else -> !windowManager.operateMode
                                }
                                trySetOperateMode(windowManager, next, nowMs)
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
                // 拖拽指针捕获：移动由引擎圆柱面求解并直接更新位姿；缩放/DPI 走冻结平面坐标
                val dragEntry = windowManager.windows().firstOrNull { it.drag != null }
                val dragKey = dragEntry?.key
                val drag = dragEntry?.drag
                val dragMode = if (drag is WindowDrag.Move) KEEL_XR_UI_CAPTURE_MODE_CYLINDER else 0
                // rebaseDrag 会替换 drag 数据对象，不能用对象身份判断是否重建捕获，否则缩放捕获每帧重开
                if (dragKey != capturedKey) {
                    capturedKey?.let {
                        api.windowSetPointerCapture(it, false, capturedMode)
                        Log.info(
                            "拖拽指针捕获已释放：$it（mode=$capturedMode 捕获移动=$capturedMoveCount " +
                                "其中原生=$nativeCaptureMoveCount 未捕获=$fallbackMoveCount 位姿更新=$dragPoseCount " +
                                "坐标范围=$dragMinX..$dragMaxX,$dragMinY..$dragMaxY）",
                        )
                        capturedMoveCount = 0
                        nativeCaptureMoveCount = 0
                        fallbackMoveCount = 0
                        dragPoseCount = 0
                    }
                    if (dragKey != null) {
                        val rc = api.windowSetPointerCapture(dragKey, true, dragMode)
                        if (rc != 0) Log.warn("开启拖拽指针捕获失败：$rc（${api.uiLastError()}）")
                        else Log.info("拖拽指针捕获已开启：$dragKey（mode=$dragMode）")
                        captureRebasePending = true
                        capturedMoveCount = 0
                        nativeCaptureMoveCount = 0
                        fallbackMoveCount = 0
                        dragPoseCount = 0
                        dragMinX = 1e9f
                        dragMaxX = -1e9f
                        dragMinY = 1e9f
                        dragMaxY = -1e9f
                    }
                    capturedKey = dragKey
                    capturedMode = dragMode
                }
                drainHostCommands(api, windowManager, wheel, stereo, tickNow)
                handleWheelEvents(api, wheel, windowManager, tickNow)
                windowManager.tick(tickNow)
                // 没有任何可见窗口时不允许停留在操作模式
                if (windowManager.operateMode && !windowManager.hasVisibleWindow()) {
                    windowManager.setOperateMode(false, tickNow)
                    Log.info("没有可见窗口，自动退出操作模式")
                }
                // 交互/只读模式切换原生 Overlay 激光交互：交互态启用自建激光指针，只读态隐藏并冻结
                val operateNow = windowManager.operateMode
                if (operateNow != lastOperate) {
                    lastOperate = operateNow
                    val rc = api.uiSetOperate(operateNow)
                    if (rc != 0) Log.warn("切换窗口交互模式失败：$rc（${api.uiLastError()}）")
                    Log.info(
                        if (operateNow) "进入交互模式：已启用自建激光指针"
                        else "进入只读模式：已禁用自建激光指针",
                    )
                }

                // LOD：≤10Hz 读取引擎测量的张角，由 WindowLodEvaluator 做迟滞/驻留判定
                if (tickNow - lastLodPollMs >= 100L) {
                    lastLodPollMs = tickNow
                    for (entry in windowManager.windows()) {
                        val measured = api.windowMeasure(entry.key) ?: continue
                        windowManager.updateLod(entry.key, measured.second, tickNow)
                    }
                }

                applyEffects(api, windowManager, wheel)
                syncExternalWindowStates(windowManager)
                logEvents(windowManager, windowManager.window(MAIN_KEY))

                // 视觉状态签名变化 → 触发所有窗口重新合成（仅边框/悬停/锁定时）
                val signature = windowManager.visualSignature()
                if (signature != lastVisualSignature) {
                    lastVisualSignature = signature
                    chromeEpoch += 1
                }

                // 键盘/IME 只给激活窗口；切换激活或退出操作模式时清理其它窗口焦点。
                // 宿主窗口与外部窗口（拥有者经 window-text-input 上报焦点）的输入框聚焦时
                // 弹出 3D 悬浮虚拟键盘 Overlay（替代 SteamVR 系统键盘）。
                val activeKeyRaw = windowManager.keyboardTargetKey()
                // 受管键盘窗口被激活或键盘设置弹窗打开时，仍把文本焦点归到键盘目标窗口，避免误关焦点/收起键盘
                val activeKey = when {
                    activeKeyRaw == KEYBOARD_OVERLAY_KEY -> keyboardTargetKey
                    activeKeyRaw == null && keyboardRegistered && windowManager.isSettingsModalOpen() -> keyboardTargetKey
                    else -> activeKeyRaw
                }
                for ((key, pw) in windows) {
                    val active = key == activeKey
                    if (!active && pw.runtime.isTextInputFocused()) pw.runtime.clearFocus()
                    val shouldShow = active && pw.runtime.isTextInputFocused()
                    if (shouldShow != pw.keyboardVisible) pw.keyboardVisible = shouldShow
                }
                if (externalKeyboardKey != null && externalKeyboardKey != activeKey) {
                    val staleKey = externalKeyboardKey
                    externalKeyboardKey = null
                    if (staleKey != null) {
                        forwardExternalInput(windowManager, staleKey, WindowInputType.KEY_CLOSE)
                    }
                }
                val keyboardWindow = activeKey?.let { windows[it] }
                val externalFocused = activeKey != null && keyboardWindow == null &&
                    externalKeyboardKey == activeKey && externalWindows.containsKey(activeKey)
                val showKeyboardPopup =
                    (keyboardWindow != null && keyboardWindow.runtime.isTextInputFocused()) || externalFocused
                val popup = keyboardPopup ?: XrKeyboardPopup(windowManager.theme, imeBridge = imeBridge).also {
                    keyboardPopup = it
                }
                keyboardPopupRef = popup
                keyboardTargetKeyRef = keyboardTargetKey
                val wantKeyboardChrome = popup.state.windowChromeVisible
                if (showKeyboardPopup && activeKey != null) {
                    if (keyboardRegistered && keyboardChromeMode != wantKeyboardChrome) {
                        // 切换“窗口控件”显示模式：保存已调属性并注销当前窗口，下面按新模式重注册
                        if (keyboardChromeMode) persistManagedKeyboard(windowManager, wheel)
                        api.windowUnregister(KEYBOARD_OVERLAY_KEY)
                        keyboardRegistered = false
                        keyboardTargetKey = null
                        keyboardLastVersion = -1
                        keyboardManagedLastVersion = -1
                        keyboardManagedLastEpoch = -1
                        popup.clearInteraction()
                    }
                    if (!keyboardRegistered) {
                        keyboardRegistered = true
                        keyboardRevision = 0
                        keyboardLastVersion = -1
                        keyboardManagedLastVersion = -1
                        keyboardManagedLastEpoch = -1
                        keyboardTargetKey = activeKey
                        keyboardTargetKeyRef = activeKey
                        popup.clearInteraction()
                        if (wantKeyboardChrome) {
                            keyboardChromeMode = true
                            registerManagedKeyboard(api, windowManager, stereo, popup, tickNow)
                            Log.info("虚拟键盘弹窗已弹出（含窗口控件）：目标窗口=$activeKey，位置固定，俯仰=${XrKeyboardPopup.DEFAULT_PITCH_DEG}°")
                        } else {
                            keyboardChromeMode = false
                            registerKeyboardWindow(api, stereo, popup)
                            Log.info("虚拟键盘弹窗已弹出：目标窗口=$activeKey（传统五排键盘，位于窗口前下方）")
                        }
                        syncNativeImeFocus(popup, keyboardTargetFor(activeKey))
                    } else if (keyboardTargetKey != activeKey) {
                        popup.resetIme(keyboardTargetFor(keyboardTargetKeyRef))
                        if (imeBridge?.loaded == true) {
                            imeHost?.cancelComposition()
                            if (imeBridge?.focused == true) imeBridge?.blur()
                        }
                        keyboardTargetKey = activeKey
                        keyboardTargetKeyRef = activeKey
                        popup.clearInteraction()
                        if (!keyboardChromeMode) applyKeyboardPopupPose(api)
                        syncNativeImeFocus(popup, keyboardTargetFor(activeKey))
                    }
                    if (!keyboardChromeMode && popup.version != keyboardLastVersion) {
                        val bytes = DisplayListCodec.encode(popup.render(keyboardTargetFor(keyboardTargetKeyRef)))
                        keyboardRevision += 1
                        val rc = api.windowSubmit(KEYBOARD_OVERLAY_KEY, bytes, keyboardRevision)
                        if (rc != 0) Log.warn("提交虚拟键盘弹窗帧失败：$rc（${api.uiLastError()}）")
                        keyboardLastVersion = popup.version
                    }
                } else if (keyboardRegistered) {
                    keyboardRegistered = false
                    keyboardLastVersion = -1
                    keyboardManagedLastVersion = -1
                    keyboardManagedLastEpoch = -1
                    val hideTarget = keyboardTargetFor(keyboardTargetKeyRef)
                    if (imeHost != null) {
                        runCatching { imeHost?.cancelComposition() }
                        if (imeBridge?.focused == true) runCatching { imeBridge?.blur() }
                    }
                    keyboardPopup?.resetIme(hideTarget)
                    keyboardTargetKey = null
                    keyboardTargetKeyRef = null
                    if (keyboardChromeMode) {
                        persistManagedKeyboard(windowManager, wheel)
                        keyboardChromeMode = false
                    }
                    keyboardPopup?.clearInteraction()
                    val rc = api.windowUnregister(KEYBOARD_OVERLAY_KEY)
                    if (rc != 0) Log.warn("注销虚拟键盘弹窗失败：$rc（${api.uiLastError()}）")
                    Log.info("虚拟键盘弹窗已收起")
                }
                // 轮询系统输入法事件并转交键盘弹窗（组合串/候选/选词/提交/状态）
                val ime = imeHost
                val imePopup = keyboardPopup
                if (ime != null) {
                    val imeTarget = if (keyboardRegistered) keyboardTargetFor(keyboardTargetKeyRef) else null
                    while (true) {
                        val ev = ime.pollEvent() ?: break
                        if (keyboardRegistered && imePopup != null) imePopup.onImeEvent(ev, imeTarget)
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
                    pointerKeys.clear()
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
                        Log.info("坐标轴已开启（${axesEntry.key}）")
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
                                val showRc = api.scene3dSetVisible(overlayKey, true)
                                if (showRc != 0) Log.warn("显示坐标轴失败：$showRc（${api.uiLastError()}）")
                                Log.info("坐标轴显示请求已发送 key=$overlayKey bytes=${bytes.size} rev=$gizmoRevision")
                                gizmoShown = true
                            }
                        }
                    }
                    val ticks = ctrl.takeHapticTicks()
                    if (ticks > 0) {
                        Log.info("坐标轴触觉 tick ×$ticks handle=${ctrl.activeHandle}")
                        api.hapticPulse(1, 0.03)
                    }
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
                    pointerKeys.clear()
                }

                // 合成并提交每个窗口的 DisplayList（宿主窗口走 UiRuntime；外部窗口走拥有者提交的 KXDL 内容帧）
                for (entry in windowManager.windows()) {
                    val layout = entry.layout()
                    if (entry.key == KEYBOARD_OVERLAY_KEY) {
                        if (!keyboardChromeMode || !keyboardRegistered) continue
                        val popup = keyboardPopup ?: continue
                        popup.resizeSurface(layout.content.width, layout.content.height)
                        val content = popup.render(keyboardTargetFor(keyboardTargetKeyRef))
                        if (popup.version != keyboardManagedLastVersion ||
                            keyboardManagedLastEpoch != chromeEpoch ||
                            keyboardManagedLastWidth != layout.content.width ||
                            keyboardManagedLastHeight != layout.content.height
                        ) {
                            val composed = WindowCompositor.compose(windowManager, entry, content, tickNow)
                            val bytes = DisplayListCodec.encode(composed)
                            keyboardRevision += 1
                            val rc = api.windowSubmit(KEYBOARD_OVERLAY_KEY, bytes, keyboardRevision)
                            if (rc != 0) Log.warn("提交虚拟键盘窗口帧失败：$rc（${api.uiLastError()}）")
                            keyboardManagedLastVersion = popup.version
                            keyboardManagedLastEpoch = chromeEpoch
                            keyboardManagedLastWidth = layout.content.width
                            keyboardManagedLastHeight = layout.content.height
                        }
                        continue
                    }
                    val pw = windows[entry.key]
                    if (pw != null) {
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
                    } else {
                        val ext = externalWindows[entry.key] ?: continue
                        val fitted = if (ext.content.width == layout.content.width && ext.content.height == layout.content.height) {
                            ext.content
                        } else {
                            DisplayList(
                                layout.content.width,
                                layout.content.height,
                                ext.content.backgroundColor,
                                ext.content.commands,
                                ext.content.images,
                            )
                        }
                        if (ext.lastContentRevision != ext.contentRevision ||
                            ext.lastChromeEpoch != chromeEpoch ||
                            ext.submittedRevision < 0
                        ) {
                            val composed = WindowCompositor.compose(windowManager, entry, fitted, tickNow)
                            val bytes = DisplayListCodec.encode(composed)
                            ext.submittedRevision += 1
                            val rc = api.windowSubmit(entry.key, bytes, ext.submittedRevision)
                            if (rc != 0) Log.warn("提交外部窗口帧失败（${entry.key}）：$rc（${api.uiLastError()}）")
                            ext.lastContentRevision = ext.contentRevision
                            ext.lastChromeEpoch = chromeEpoch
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

    /** 处理外部插件经 @PublicApi / Messenger 提交的宿主指令（在事件循环线程串行执行）。 */
    private fun drainHostCommands(
        api: KeelXrApi,
        windowManager: WindowManager,
        wheel: WheelManager,
        stereo: Boolean,
        nowMs: Long,
    ) {
        while (true) {
            val cmd = commands.tryReceive().getOrNull() ?: break
            when (cmd) {
                is HostCommand.UpdateWheel -> {
                    wheel.updateDeclaration(cmd.declaration)
                    cmd.reply.complete("")
                }
                is HostCommand.RemoveWheel -> {
                    wheel.removePlugin(cmd.pluginId)
                    cmd.reply.complete("")
                }
                is HostCommand.SetWheelVisible -> {
                    wheel.setVisible(cmd.visible)
                    cmd.reply.complete("")
                }
                is HostCommand.SetSystemOperate -> {
                    wheel.setSystemOperateEnabled(cmd.enabled)
                    cmd.reply.complete("")
                }
                is HostCommand.RegisterWindow -> {
                    val decl = cmd.declaration
                    val owner = decl.ownerPluginId
                    when {
                        decl.key.isBlank() -> cmd.reply.complete("窗口 key 不能为空")
                        !isExternalOwner(owner) ->
                            cmd.reply.complete("外部窗口需填写 ownerPluginId（宿主自己的窗口请直接声明）")
                        windowManager.window(decl.key) != null -> cmd.reply.complete("窗口已存在：${decl.key}")
                        else -> {
                            val hadVisibleWindow = windowManager.hasVisibleWindow()
                            val persisted = externalWindowStates[decl.key]
                            val entry = windowManager.addWindow(decl)
                            if (persisted != null) {
                                WindowStatePersistence.apply(
                                    windowManager,
                                    decl.key,
                                    persisted.toPersistedState(),
                                    nowMs,
                                    WindowEventSource.SETTINGS,
                                    force = true,
                                )
                                if (persisted.closed) {
                                    externalWindowStates[decl.key] = persisted.copy(closed = false)
                                    saveSettings(windowManager, wheel)
                                }
                            }
                            syncExternalWindowState(windowManager, decl.key)
                            registerNativeWindow(api, entry, stereo)
                            val layout = entry.layout()
                            externalWindows[decl.key] = ExternalWindow(
                                key = decl.key,
                                owner = owner,
                                content = DisplayList(layout.content.width, layout.content.height, UiColor.Transparent, emptyList()),
                                contentRevision = 0,
                            )
                            lastExternalOwners[decl.key] = owner
                            Log.info("外部窗口已注册 key=${decl.key} owner=$owner")
                            enterOperateForWindow(windowManager, decl.key, nowMs, hadVisibleWindow)
                            cmd.reply.complete("")
                        }
                    }
                }
                is HostCommand.UpdateWindow -> {
                    val entry = windowManager.window(cmd.declaration.key)
                    if (entry == null) {
                        cmd.reply.complete("未找到窗口：${cmd.declaration.key}")
                    } else {
                        val decl = cmd.declaration
                        entry.title = decl.title
                        entry.capabilities = decl.capabilities
                        entry.declaration = entry.declaration.copy(
                            background = decl.background,
                            frame = decl.frame,
                            themeId = decl.themeId,
                            backgroundOpacity = decl.backgroundOpacity,
                        )
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.UnregisterWindow -> {
                    if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        syncExternalWindowState(windowManager, cmd.key)
                        windowManager.removeWindow(cmd.key)
                        api.windowShowKeyboard(cmd.key, false)
                        api.windowUnregister(cmd.key)
                        windows.remove(cmd.key)
                        externalWindows.remove(cmd.key)
                        lastExternalOwners.remove(cmd.key)
                        if (externalKeyboardKey == cmd.key) externalKeyboardKey = null
                        Log.info("外部窗口已注销 key=${cmd.key}")
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SetWindowVisible -> {
                    val entry = windowManager.window(cmd.key)
                    if (entry == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        val wasVisible = entry.visible
                        val hadVisibleWindow = windowManager.hasVisibleWindow()
                        windowManager.setVisible(cmd.key, cmd.visible)
                        if (cmd.visible && !wasVisible) {
                            enterOperateForWindow(windowManager, cmd.key, nowMs, hadVisibleWindow)
                        }
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.IsWindowClosed -> {
                    val live = windowManager.window(cmd.key) != null
                    cmd.reply.complete(!live && externalWindowStates[cmd.key]?.closed == true)
                }
                is HostCommand.GetWindowState -> {
                    val snapshot = windowManager.snapshot(cmd.key)
                        ?: externalWindowStates[cmd.key]?.let { WindowStatePersistence.snapshot(it.toPersistedState()) }
                    cmd.reply.complete(snapshot)
                }
                is HostCommand.SetWindowGeometry -> {
                    if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        val source = WindowEventSource.PLUGIN
                        windowManager.setDpi(cmd.key, cmd.dpi, nowMs, source, force = true)
                        windowManager.setWidthMetersAtDpi1(cmd.key, cmd.widthMetersAtDpi1, nowMs, source, force = true)
                        windowManager.setLogicalSize(
                            cmd.key,
                            cmd.logicalWidthDp,
                            cmd.logicalHeightDp,
                            nowMs,
                            source,
                            force = true,
                        )
                        syncExternalWindowState(windowManager, cmd.key)
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SetWindowPose -> {
                    if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        val pose = WindowPose(
                            azimuthDeg = cmd.azimuthDeg,
                            radiusMeters = cmd.radiusMeters,
                            heightMeters = cmd.heightMeters,
                            localYawDeg = cmd.yawDeg,
                            localPitchDeg = cmd.pitchDeg,
                            localRollDeg = cmd.rollDeg,
                        )
                        windowManager.setPose(cmd.key, pose, nowMs, WindowEventSource.PLUGIN, force = true)
                        syncExternalWindowState(windowManager, cmd.key)
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SetWindowPlacement -> {
                    if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        val source = WindowEventSource.PLUGIN
                        windowManager.setPlacement(cmd.key, cmd.placement, nowMs, source, force = true)
                        windowManager.window(cmd.key)?.let { entry ->
                            windowManager.setFollowSettings(
                                cmd.key,
                                entry.follow.copy(distance = cmd.followDistance),
                                nowMs,
                                source,
                                force = true,
                            )
                        }
                        syncExternalWindowState(windowManager, cmd.key)
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SetWindowOpacity -> {
                    if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        windowManager.setOpacity(cmd.key, cmd.opacity)
                        syncExternalWindowState(windowManager, cmd.key)
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SetWindowLodOverride -> {
                    val normalized = cmd.tier.trim().uppercase()
                    if (normalized.isNotEmpty() && normalized != "AUTO" &&
                        normalized != "LOW" && normalized != "MEDIUM" && normalized != "HIGH"
                    ) {
                        cmd.reply.complete("未知 LOD 档位：${cmd.tier}")
                    } else if (windowManager.window(cmd.key) == null) {
                        cmd.reply.complete("未找到窗口：${cmd.key}")
                    } else {
                        windowManager.setLodOverride(
                            cmd.key,
                            WindowStatePersistence.parseLodTier(cmd.tier),
                            nowMs,
                            WindowEventSource.PLUGIN,
                        )
                        syncExternalWindowState(windowManager, cmd.key)
                        cmd.reply.complete("")
                    }
                }
                is HostCommand.SubmitFrame -> {
                    val payload = cmd.payload
                    val ext = externalWindows[payload.key]
                    if (ext == null || ext.owner != cmd.source) {
                        Log.warn("忽略未授权/未知窗口内容帧 key=${payload.key} source=${cmd.source}")
                        continue
                    }
                    if (payload.revision < ext.contentRevision) continue
                    val decoded = DisplayListCodec.decode(payload.displayList)
                    if (decoded == null) {
                        Log.warn("外部窗口内容帧 KXDL 解码失败 key=${payload.key} bytes=${payload.displayList.size}")
                        continue
                    }
                    ext.content = decoded
                    ext.contentRevision = payload.revision + 1
                }
                is HostCommand.SetWindowTextInput -> {
                    val ext = externalWindows[cmd.key]
                    if (ext != null && ext.owner == cmd.source) {
                        val changed = if (cmd.focused) {
                            val prev = externalKeyboardKey
                            externalKeyboardKey = cmd.key
                            prev != externalKeyboardKey
                        } else {
                            val prev = externalKeyboardKey
                            if (prev == cmd.key) externalKeyboardKey = null
                            prev != externalKeyboardKey
                        }
                        if (changed) {
                            Log.info("外部窗口文本输入焦点变化：key=${cmd.key} focused=${cmd.focused}")
                        }
                    } else {
                        Log.warn("忽略外部窗口文本输入状态：key=${cmd.key} source=${cmd.source}（窗口不存在或 owner 不匹配）")
                    }
                }
            }
        }
    }

    private fun applyEffects(api: KeelXrApi, windowManager: WindowManager, wheel: WheelManager) {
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
                    val key = effect.windowKey
                    api.windowShowKeyboard(key, false)
                    api.windowUnregister(key)
                    windows.remove(key)
                    val ext = externalWindows.remove(key)
                    if (externalKeyboardKey == key) externalKeyboardKey = null
                    if (ext != null) {
                        lastExternalOwners[key] = ext.owner
                        val closedState = windowManager.lastClosedState(key)
                        val record = closedState?.toWindowSettings() ?: externalWindowStates[key]
                        if (record != null) {
                            externalWindowStates[key] = record.copy(closed = true)
                            saveSettings(windowManager, wheel)
                        }
                    }
                }
                is WindowEffect.Visibility -> api.windowSetVisible(effect.windowKey, effect.visible)
                is WindowEffect.Opacity -> api.windowSetOpacity(effect.windowKey, effect.opacity)
            }
        }
    }

    /** 从插件配置恢复全局设置与宿主窗口状态；外部窗口记录在外部窗口按 key 注册时恢复。 */
    private fun applyPersistedSettings(windowManager: WindowManager, wheel: WheelManager, settings: XrUiPluginSettings) {
        settings.showTitleInReadOnly?.let { windowManager.setShowTitleInReadOnly(it) }
        settings.autoExpandToolbar?.let { windowManager.setAutoExpandToolbar(it) }
        settings.themeId?.let { windowManager.applyThemeId(it) }
        settings.wheelVisible?.let { wheel.setVisible(it) }
        settings.systemOperateSlot?.let { wheel.setSystemOperateEnabled(it) }
        for ((key, ws) in settings.windows) {
            if (windowManager.window(key) == null) continue
            WindowStatePersistence.apply(
                windowManager,
                key,
                ws.toPersistedState(),
                0L,
                WindowEventSource.SETTINGS,
                force = true,
            )
        }
    }

    /** 读取配置里的外部窗口历史记录（含已关闭/未注册项），按稳定 key 保留。 */
    private fun seedExternalWindowStates(settings: XrUiPluginSettings?) {
        externalWindowStates.clear()
        if (settings == null) return
        for ((key, ws) in settings.windows) {
            if (key in HOST_WINDOW_KEYS) continue
            externalWindowStates[key] = ws
        }
    }

    private fun buildPersistedSettings(windowManager: WindowManager, wheel: WheelManager): XrUiPluginSettings {
        val windowsMap = linkedMapOf<String, XrUiWindowSettings>()
        // 先放入全部外部窗口历史（含已关闭/未注册），再由当前存活窗口覆盖为最新状态
        for ((key, ws) in externalWindowStates) windowsMap[key] = ws
        for (entry in windowManager.windows()) {
            windowsMap[entry.key] = WindowStatePersistence.capture(entry, closed = false).toWindowSettings()
        }
        return XrUiPluginSettings(
            runtime = configuredRuntime,
            showTitleInReadOnly = windowManager.showTitleInReadOnly,
            autoExpandToolbar = windowManager.autoExpandToolbar,
            wheelVisible = wheel.wheelVisible,
            systemOperateSlot = wheel.isSystemOperateEnabled(),
            themeId = windowManager.themeId,
            windows = windowsMap,
        )
    }

    private fun saveSettings(windowManager: WindowManager, wheel: WheelManager) {
        val ctx = context ?: return
        runCatching {
            val snapshot = buildPersistedSettings(windowManager, wheel)
            ctx.config.write(XrUiPluginSettings.serializer(), snapshot, SETTINGS_SECTION)
            ctx.config.save()
        }.onFailure { Log.warn("保存窗口/轮盘设置失败：${it.message}") }
    }

    private fun isExternalOwner(owner: String): Boolean =
        owner.isNotEmpty() && owner != XrHostProtocol.HOST_PLUGIN_ID

    private fun syncExternalWindowState(windowManager: WindowManager, key: String) {
        val entry = windowManager.window(key) ?: return
        if (!isExternalOwner(entry.declaration.ownerPluginId)) return
        externalWindowStates[key] = WindowStatePersistence.capture(entry, closed = false).toWindowSettings()
    }

    private fun syncExternalWindowStates(windowManager: WindowManager) {
        for (entry in windowManager.windows()) {
            if (!isExternalOwner(entry.declaration.ownerPluginId)) continue
            externalWindowStates[entry.key] =
                WindowStatePersistence.capture(entry, closed = false).toWindowSettings()
        }
    }

    private fun XrUiWindowSettings.toPersistedState(): WindowPersistedState = WindowPersistedState(
        azimuthDeg = azimuthDeg,
        radiusMeters = radiusMeters,
        heightMeters = heightMeters,
        yawDeg = yawDeg,
        pitchDeg = pitchDeg,
        rollDeg = rollDeg,
        logicalWidthDp = logicalWidthDp,
        logicalHeightDp = logicalHeightDp,
        dpi = dpi,
        widthMetersAtDpi1 = widthMetersAtDpi1,
        opacity = opacity,
        placement = placement,
        followDistance = followDistance,
        keepHorizon = keepHorizon,
        curvedSurface = curvedSurface,
        curveRadius = curveRadius,
        lodOverride = lodOverride,
        resolutionScale = resolutionScale,
        themeId = themeId,
        closed = closed,
    )

    private fun WindowPersistedState.toWindowSettings(): XrUiWindowSettings = XrUiWindowSettings(
        azimuthDeg = azimuthDeg,
        radiusMeters = radiusMeters,
        heightMeters = heightMeters,
        yawDeg = yawDeg,
        pitchDeg = pitchDeg,
        rollDeg = rollDeg,
        logicalWidthDp = logicalWidthDp,
        logicalHeightDp = logicalHeightDp,
        dpi = dpi,
        widthMetersAtDpi1 = widthMetersAtDpi1,
        opacity = opacity,
        placement = placement,
        followDistance = followDistance,
        keepHorizon = keepHorizon,
        curvedSurface = curvedSurface,
        curveRadius = curveRadius,
        lodOverride = lodOverride,
        resolutionScale = resolutionScale,
        themeId = themeId,
        closed = closed,
    )

    /** 注册坐标轴的 3D Surface（billboard 贴窗锚点，收指针；先隐藏，首帧提交后再显示）。 */
    private fun registerGizmoSurface(api: KeelXrApi, overlayKey: String, anchorWindow: String, stereo: Boolean) = memScoped {
        val offset = envFloat("KEEL_XR_GIZMO_OFFSET", GizmoMetrics.ANCHOR_OFFSET_METERS)
        val config = alloc<keel_xr_scene3d_config>()
        config.abi_version = KEEL_XR_SCENE3D_ABI_VERSION.toUInt()
        config.surface_width_dp = GizmoMetrics.SURFACE_SIZE_DP.toUInt()
        config.surface_height_dp = GizmoMetrics.SURFACE_SIZE_DP.toUInt()
        config.width_meters = GizmoMetrics.SURFACE_WIDTH_METERS
        config.billboard = KEEL_XR_SCENE3D_BILLBOARD_EYE.toUInt()
        config.anchor_x = 0f
        config.anchor_y = 1.15f
        config.anchor_z = -1.6f
        config.anchor_offset_meters = offset
        config.receives_pointer = 1u
        config.stereo = if (stereo) 1u else 0u
        config.visible = 0u
        writeText(config.anchor_window, 128, anchorWindow)
        writeText(config.key, 128, overlayKey)
        writeText(config.title, 128, "坐标轴")
        val rc = api.scene3dRegister(config.ptr)
        if (rc != 0) Log.warn("注册 3D Surface 失败（$overlayKey）：$rc（${api.uiLastError()}）")
        // 运行时锚点接口：注册后立即走一次 set_anchor，后续支持动态换锚点/偏移
        api.scene3dSetAnchor(
            overlayKey,
            KEEL_XR_SCENE3D_BILLBOARD_EYE.toInt(),
            0f,
            1.15f,
            -1.6f,
            anchorWindow,
            offset,
        )
    }

    /** 消费轮盘事件：记录日志；系统左扇区（window.operate.toggle）切换只读/交互模式，示例槽位打日志；外部事件经 Messenger 投递。 */
    private fun handleWheelEvents(api: KeelXrApi, wheel: WheelManager, windowManager: WindowManager, nowMs: Long) {
        val ticks = wheel.takeHapticTicks()
        if (ticks > 0) {
            Log.info("轮盘触觉 tick ×$ticks")
            api.hapticPulse(0, 0.03)
        }
        for (event in wheel.drainEvents()) {
            forwardWheelEvent(event)
            when (event) {
                is WheelEvent.Opened -> Log.info("轮盘展开（${event.pluginId}）")
                is WheelEvent.Closed -> Log.info("轮盘收起（reason=${event.reason}）")
                is WheelEvent.Hover -> Log.info("轮盘悬停 slot=${event.slotId ?: "-"} plugin=${event.pluginId}")
                is WheelEvent.Cancel -> Log.info("轮盘取消（${event.pluginId}）")
                is WheelEvent.SubmenuEntered -> Log.info("轮盘进入子菜单 ${event.slotId} path=${event.path.joinToString("/")}")
                is WheelEvent.SubmenuExited -> Log.info("轮盘返回子菜单 path=${event.path.joinToString("/").ifEmpty { "根" }}")
                is WheelEvent.DeclarationUpdated -> Log.info("轮盘声明更新（${event.pluginId}）")
                is WheelEvent.OperateToggle -> {
                    Log.info("轮盘只读/交互切换请求 enter=${event.enter}（${event.pluginId}）")
                    trySetOperateMode(windowManager, event.enter, nowMs)
                }
                is WheelEvent.SlotSelected -> {
                    Log.info(
                        "轮盘选择 slot=${event.slotId} action=${event.action} payload=${event.payload} plugin=${event.pluginId}",
                    )
                    when {
                        event.action == WheelDefaults.OPERATE_ACTION && event.slotId == WheelDefaults.OPERATE_SLOT_ID -> {
                            trySetOperateMode(windowManager, !windowManager.operateMode, nowMs)
                        }
                        event.action.startsWith("demo.") -> Log.info("演示轮盘行为：${event.action}")
                    }
                }
            }
        }
    }

    /** 进入操作模式且尚无激活窗口时，选第一个可见窗口作为激活；无可见窗口时回退演示主窗口。 */
    private fun activateFirstVisibleWindow(windowManager: WindowManager, nowMs: Long) {
        if (windowManager.activeKey != null) return
        val target = windowManager.windows().firstOrNull { it.visible }?.key ?: MAIN_KEY
        windowManager.setActiveWindow(target, nowMs)
    }

    /** 没有任何可见窗口时禁止进入交互模式；进入时自动激活可见窗口。 */
    private fun trySetOperateMode(windowManager: WindowManager, enabled: Boolean, nowMs: Long): Boolean {
        if (enabled && !windowManager.hasVisibleWindow()) {
            Log.info("没有可见窗口，忽略进入交互模式")
            return false
        }
        windowManager.setOperateMode(enabled, nowMs)
        if (enabled) activateFirstVisibleWindow(windowManager, nowMs)
        return true
    }

    /**
     * 新窗口弹出（注册或由隐藏变可见）：此前没有任何可见窗口时自动进入交互态并激活该窗口；
     * 用户已通过轮盘切到只读模式时保持只读，不因新窗口出现自动退出只读。
     */
    private fun enterOperateForWindow(
        windowManager: WindowManager,
        key: String,
        nowMs: Long,
        hadVisibleWindow: Boolean,
    ) {
        val entry = windowManager.window(key) ?: return
        if (!entry.visible) return
        if (!windowManager.operateMode) {
            if (hadVisibleWindow) return
            windowManager.setOperateMode(true, nowMs)
            Log.info("新窗口弹出，自动进入交互模式：$key")
        }
        windowManager.setActiveWindow(key, nowMs)
    }

    private fun logEvents(windowManager: WindowManager, fallbackEntry: WindowEntry?) {
        for (event in windowManager.drainEvents()) {
            val s = event.state
            Log.info(
                "窗口事件 ${event.type} key=${event.key} seq=${event.seq} src=${event.source} " +
                    "operate=${s.operateMode} active=${s.activeKey} locked=${s.locked} " +
                    "size=${s.logicalSize.widthDp.toInt()}x${s.logicalSize.heightDp.toInt()} dpi=${s.dpi} " +
                    "lod=${s.lod.tier}@${s.lod.angularDeg.toInt()}° tex=${s.lod.texWidth}x${s.lod.texHeight}",
            )
            val entry = if (event.key.isNotEmpty()) windowManager.window(event.key) else fallbackEntry
            val owner = entry?.declaration?.ownerPluginId.orEmpty().ifEmpty { lastExternalOwners[event.key].orEmpty() }
            if (owner.isNotEmpty() && owner != XrHostProtocol.HOST_PLUGIN_ID) {
                postToPlugin(owner, XrHostProtocol.CHANNEL_WINDOW_EVENT, XrHostProtocol.encodeWindowEvent(event))
            }
        }
    }

    /** 虚拟键盘按键作用目标：宿主自身窗口直接驱动 UiRuntime，外部窗口经 window-input 事件转发给拥有者。 */
    private fun keyboardTargetFor(key: String?): KeyboardInputTarget? {
        if (key == null) return null
        windows[key]?.let { return runtimeKeyboardTarget(it.runtime) }
        val owner = externalWindows[key]?.owner.orEmpty()
        if (owner.isEmpty() || owner == XrHostProtocol.HOST_PLUGIN_ID) return null
        return externalKeyboardTarget(key, owner)
    }

    /** 弹窗显示/切换目标时把系统 IME 隐藏宿主焦点接管到当前键盘目标；中/英模式交由系统输入法与 Shift 键控制。 */
    private fun syncNativeImeFocus(popup: XrKeyboardPopup, target: KeyboardInputTarget?) {
        val bridge = imeBridge ?: return
        if (!bridge.loaded) return
        if (target != null && !target.acceptsChineseIme) {
            if (bridge.focused) bridge.blur()
            return
        }
        if (!bridge.focused) {
            bridge.focus()
        }
    }

    private fun runtimeKeyboardTarget(runtime: UiRuntime): KeyboardInputTarget = object : KeyboardInputTarget {
        override val acceptsChineseIme: Boolean
            get() = runtime.currentInputAffinity()?.acceptsChineseIme ?: true
        override val hasCommittedText: Boolean
            get() = (runtime.currentInputAffinity()?.hasText == true) || runtime.compositionText.isNotEmpty()

        override fun insertText(text: String): Boolean = runtime.insertText(text)
        override fun onKeyBackspace(): Boolean = runtime.onKeyBackspace()
        override fun onKeyEnter(): Boolean = runtime.onKeyEnter()
        override fun onKeyDelete(): Boolean = runtime.onKeyDelete()
        override fun onKeyEscape(): Boolean = runtime.onKeyEscape()
        override fun onKeyHome(): Boolean = runtime.onKeyHome()
        override fun onKeyEnd(): Boolean = runtime.onKeyEnd()
        override fun focusNextTextField(): Boolean = runtime.focusNextTextField()
        override fun clearFocus(): Boolean {
            runtime.clearFocus()
            return true
        }
        override fun moveCaret(delta: Int): Boolean = runtime.moveCaret(delta)
        override fun commitImeText(text: String): Boolean = runtime.commitImeText(text)
        override fun setImeComposition(text: String, cursor: Int): Boolean = runtime.setImeComposition(text, cursor)
        override fun clearImeComposition(): Boolean = runtime.clearImeComposition()
    }

    private fun externalKeyboardTarget(key: String, owner: String): KeyboardInputTarget =
        object : KeyboardInputTarget {
            private fun send(type: WindowInputType, text: String = "", codepoint: Int = 0): Boolean {
                val event = WindowInputEvent(type = type, key = key, text = text, codepoint = codepoint)
                postToPlugin(owner, XrHostProtocol.CHANNEL_WINDOW_INPUT, XrHostProtocol.encodeWindowInputEvent(event))
                return true
            }

            override fun insertText(text: String): Boolean = send(WindowInputType.TEXT_INPUT, text = text)
            override fun onKeyBackspace(): Boolean = send(WindowInputType.KEY_BACKSPACE)
            override fun onKeyEnter(): Boolean = send(WindowInputType.KEY_ENTER)
            override fun onKeyDelete(): Boolean = send(WindowInputType.KEY_DELETE)
            override fun onKeyEscape(): Boolean = send(WindowInputType.KEY_ESCAPE)
            override fun onKeyHome(): Boolean = send(WindowInputType.KEY_HOME)
            override fun onKeyEnd(): Boolean = send(WindowInputType.KEY_END)
            override fun focusNextTextField(): Boolean = send(WindowInputType.KEY_TAB)
            override fun clearFocus(): Boolean = send(WindowInputType.KEY_ESCAPE)
            override fun moveCaret(delta: Int): Boolean =
                send(if (delta < 0) WindowInputType.CARET_LEFT else WindowInputType.CARET_RIGHT)
            override fun commitImeText(text: String): Boolean = send(WindowInputType.IME_COMMIT_TEXT, text = text)
            override fun setImeComposition(text: String, cursor: Int): Boolean =
                send(WindowInputType.IME_COMPOSITION, text = text, codepoint = cursor)
            override fun clearImeComposition(): Boolean = send(WindowInputType.IME_CLEAR_COMPOSITION)
        }

    private fun forwardWheelEvent(event: WheelEvent) {
        val target = when (event) {
            is WheelEvent.Opened -> event.pluginId
            is WheelEvent.Closed -> event.pluginId
            is WheelEvent.Hover -> event.pluginId
            is WheelEvent.Cancel -> event.pluginId
            is WheelEvent.SlotSelected -> event.pluginId
            is WheelEvent.OperateToggle -> event.pluginId
            is WheelEvent.DeclarationUpdated -> event.pluginId
            is WheelEvent.SubmenuEntered -> event.pluginId
            is WheelEvent.SubmenuExited -> event.pluginId
        }
        if (target.isEmpty() || target == XrHostProtocol.HOST_PLUGIN_ID || target == WheelDefaults.SYSTEM_PLUGIN_ID) return
        postToPlugin(target, XrHostProtocol.CHANNEL_WHEEL_EVENT, XrHostProtocol.encodeWheelEvent(event))
    }

    private fun postToPlugin(target: String, channel: String, payload: ByteArray) {
        val messenger = context?.server?.messenger ?: return
        runCatching { messenger.post(Message(target = target, channel = channel, payload = payload)) }
            .onFailure { Log.warn("投递 $channel 到 $target 失败：${it.message}") }
    }

    /** 外部窗口内容区输入经 Messenger 投递给拥有者；宿主自己的窗口返回 false 由调用方走 UiRuntime。 */
    private fun forwardExternalInput(
        windowManager: WindowManager,
        key: String,
        type: WindowInputType,
        nx: Float = 0f,
        ny: Float = 0f,
        button: Int = 0,
        codepoint: Int = 0,
        wheelDelta: Float = 0f,
    ): Boolean {
        val owner = windowManager.window(key)?.declaration?.ownerPluginId.orEmpty()
        if (owner.isEmpty() || owner == XrHostProtocol.HOST_PLUGIN_ID) return false
        val event = WindowInputEvent(
            type = type,
            key = key,
            seq = 0L,
            x = nx,
            y = ny,
            button = button,
            codepoint = codepoint,
            wheelDelta = wheelDelta,
        )
        postToPlugin(owner, XrHostProtocol.CHANNEL_WINDOW_INPUT, XrHostProtocol.encodeWindowInputEvent(event))
        return true
    }

    /** 归一化窗口表面坐标 → 内容区局部 dp 坐标。 */
    private fun contentPoint(entry: WindowEntry, nx: Float, ny: Float): Pair<Float, Float> {
        val layout = entry.layout()
        return (nx * layout.surfaceWidth) to (ny * layout.surfaceHeight - layout.content.y)
    }

    /** 受管窗口表面归一化坐标 → 内容区归一化坐标（键盘弹窗使用自己的 0..1 坐标命中）。 */
    private fun contentNormalizedPoint(entry: WindowEntry, nx: Float, ny: Float): Pair<Float, Float> {
        val layout = entry.layout()
        val cx = ((nx * layout.surfaceWidth - layout.content.x) / layout.content.width.coerceAtLeast(1f))
            .coerceIn(0f, 1f)
        val cy = ((ny * layout.surfaceHeight - layout.content.y) / layout.content.height.coerceAtLeast(1f))
            .coerceIn(0f, 1f)
        return cx to cy
    }

    private fun forwardPointerMove(windowManager: WindowManager, key: String, nx: Float, ny: Float, pointer: Int = 0) {
        val entry = windowManager.window(key) ?: return
        if (key == KEYBOARD_OVERLAY_KEY) {
            val (cx, cy) = contentNormalizedPoint(entry, nx, ny)
            keyboardPopupRef?.onPointerMove(cx, cy, pointer)
            return
        }
        val pw = windows[key]
        if (pw == null) {
            forwardExternalInput(windowManager, key, WindowInputType.POINTER_MOVE, nx, ny)
            return
        }
        val layout = entry.layout()
        if (pw.runtime.viewportWidth != layout.content.width || pw.runtime.viewportHeight != layout.content.height) {
            pw.runtime.resize(layout.content.width, layout.content.height)
        }
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerMove(cx, cy, pointer)
    }

    private fun forwardPointerDown(
        windowManager: WindowManager,
        key: String,
        nx: Float,
        ny: Float,
        button: Int,
        pointer: Int = 0,
    ) {
        val entry = windowManager.window(key) ?: return
        if (key == KEYBOARD_OVERLAY_KEY) {
            val (cx, cy) = contentNormalizedPoint(entry, nx, ny)
            keyboardPopupRef?.onPointerDown(cx, cy, pointer)
            return
        }
        val pw = windows[key]
        if (pw == null) {
            forwardExternalInput(windowManager, key, WindowInputType.POINTER_DOWN, nx, ny, button)
            return
        }
        val layout = entry.layout()
        if (pw.runtime.viewportWidth != layout.content.width || pw.runtime.viewportHeight != layout.content.height) {
            pw.runtime.resize(layout.content.width, layout.content.height)
        }
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerDown(cx, cy, button, pointer)
    }

    private fun forwardPointerUp(
        windowManager: WindowManager,
        key: String,
        nx: Float,
        ny: Float,
        button: Int,
        pointer: Int = 0,
    ) {
        val entry = windowManager.window(key) ?: return
        if (key == KEYBOARD_OVERLAY_KEY) {
            val (cx, cy) = contentNormalizedPoint(entry, nx, ny)
            val target = keyboardTargetFor(keyboardTargetKeyRef)
            val handled = keyboardPopupRef?.onPointerUp(cx, cy, target, pointer) ?: false
            if (handled) Log.info("虚拟键盘弹窗按键已触发（目标窗口=$keyboardTargetKeyRef）")
            return
        }
        val pw = windows[key]
        if (pw == null) {
            forwardExternalInput(windowManager, key, WindowInputType.POINTER_UP, nx, ny, button)
            return
        }
        val (cx, cy) = contentPoint(entry, nx, ny)
        pw.runtime.onPointerUp(cx, cy, button, pointer)
    }

    private fun forwardPointerWheel(windowManager: WindowManager, key: String, nx: Float, ny: Float, delta: Float) {
        val entry = windowManager.window(key) ?: return
        val pw = windows[key]
        if (pw == null) {
            forwardExternalInput(
                windowManager,
                key,
                WindowInputType.WHEEL,
                nx,
                ny,
                wheelDelta = delta,
            )
            return
        }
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

}
