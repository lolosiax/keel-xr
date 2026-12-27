package moe.lolosia.keelxr.plugin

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
import keelxrui.KEEL_XR_UI_EVENT_POINTER_DOWN
import keelxrui.KEEL_XR_UI_EVENT_POINTER_MOVE
import keelxrui.KEEL_XR_UI_EVENT_POINTER_UP
import keelxrui.KEEL_XR_UI_EVENT_WHEEL
import keelxrui.keel_xr_session_config
import keelxrui.keel_xr_ui_config
import keelxrui.keel_xr_ui_event
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import platform.posix.getenv
import platform.windows.GetFileAttributesW

/**
 * Keel XR UI 插件：把画廊页面的 DisplayList 提交给 keel_xr_openvr.dll 渲染，
 * 并在 IO 协程里轮询原生输入事件、驱动 keel-xr-ui 交互与重绘。
 */
@KeelPluginMain
class KeelXrUiPlugin : Plugin {

    private var context: PluginContext? = null
    private var api: KeelXrApi? = null
    private var job: Job? = null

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
        val runtime = UiRuntime(VrcTheme(VrcColorSchemePresets.default), WidgetGalleryScreen())
        // 逻辑窗口默认 2:1：单目 2:1 与双目 SBS（每眼 2:1）切换时窗口观感一致
        runtime.resize(1200f, 600f)
        if (!startUi(loaded)) {
            Log.warn("启动 UI 引擎失败：${loaded.uiLastError()}")
            loaded.sessionStop()
            loaded.close()
            return
        }
        api = loaded
        job = ctx.scope.launch(ctx.dispatchers.io) { pump(loaded, runtime) }
        Log.info("Keel XR UI 已启动（$runtimeLabel，overlay=keel-xr.ui.gallery）")
    }

    override fun onDisable() {
        val loaded = api ?: return
        val runningJob = job
        job = null
        api = null
        runBlocking { runningJob?.cancelAndJoin() }
        runCatching { loaded.uiStop() }.onFailure { Log.warn("停止 UI 引擎失败：${it.message}") }
        runCatching { loaded.sessionStop() }.onFailure { Log.warn("停止 OpenVR 会话失败：${it.message}") }
        loaded.close()
        Log.info("Keel XR UI 已停止")
    }

    private fun startSession(api: KeelXrApi, ctx: PluginContext): String? {
        val envDll = getenv("KEEL_XR_OPENVR_DLL")?.toKString().orEmpty().trim()
        val runtimeMode = getenv("KEEL_XR_RUNTIME")?.toKString().orEmpty().trim().lowercase()
        val forceSteamVr = runtimeMode == "vr"
        val mockDll = resolveMockOpenVrDll(ctx)
        // 存在 ovr-mock 时默认用它（便于 HTTP 调试/测试引擎）；KEEL_XR_RUNTIME=vr 强制走 SteamVR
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

    private fun startUi(api: KeelXrApi): Boolean = memScoped {
        // 环境变量配置窗口模式：
        //   dashboard（默认）= Dashboard overlay；hmd = 跟随头显；world = 世界固定（锁定在场景中的固定位置，不跟随头显）
        val overlayMode = getenv("KEEL_XR_OVERLAY_MODE")?.toKString().orEmpty().trim().lowercase()
        val stereoMode = getenv("KEEL_XR_STEREO")?.toKString().orEmpty().trim().lowercase()
        val widthMeters = getenv("KEEL_XR_OVERLAY_WIDTH")?.toKString()?.toFloatOrNull() ?: 0.9f
        val distanceMeters = getenv("KEEL_XR_OVERLAY_DISTANCE")?.toKString()?.toFloatOrNull() ?: 1.2f
        val worldAnchor = overlayMode == "world" || overlayMode == "fixed" || overlayMode == "ground"
        val anchorDistance = getenv("KEEL_XR_ANCHOR_DISTANCE")?.toKString()?.toFloatOrNull() ?: 1.6f
        val anchorLateral = getenv("KEEL_XR_ANCHOR_LATERAL")?.toKString()?.toFloatOrNull() ?: 0f
        val anchorHeight = getenv("KEEL_XR_ANCHOR_HEIGHT")?.toKString()?.toFloatOrNull() ?: 1.15f
        val config = alloc<keel_xr_ui_config>()
        config.abi_version = KEEL_XR_UI_ABI_VERSION.toUInt()
        // 默认 2:1 逻辑窗口（1200x600），双目 SBS 时纹理 2400x600
        config.width_px = 1200u
        config.height_px = 600u
        config.width_meters = widthMeters
        config.dashboard = if (overlayMode == "hmd") 0u else 1u
        config.auto_show = 1u
        config.hmd_distance_meters = distanceMeters
        writeText(config.overlay_key, 128, "keel-xr.ui.gallery")
        writeText(config.overlay_title, 128, "Keel XR UI")
        config.stereo = if (stereoMode == "1" || stereoMode == "true" || stereoMode == "on") 1u else 0u
        config.world_anchor = if (worldAnchor) 1u else 0u
        config.anchor_distance_meters = anchorDistance
        config.anchor_lateral_meters = anchorLateral
        config.anchor_height_meters = anchorHeight
        Log.info(
            "UI Overlay 定位：${
                when {
                    worldAnchor -> "世界固定（前方 ${anchorDistance}m，右偏 ${anchorLateral}m，离地 ${anchorHeight}m）"
                    overlayMode == "hmd" -> "跟随头显（前方 ${distanceMeters}m）"
                    else -> "Dashboard"
                }
            }",
        )
        api.uiStart(config.ptr) == 0
    }

    private suspend fun pump(api: KeelXrApi, runtime: UiRuntime) {
        var lastRevision = -1
        var lastEngineError = ""
        var keyboardVisible = false
        val dumpPath = getenv("KEEL_XR_DUMP_FRAME")?.toKString().orEmpty().trim()
        var dumped = false
        try {
            while (currentCoroutineContext().isActive) {
                memScoped {
                    val event = alloc<keel_xr_ui_event>()
                    while (api.pollEvent(event.ptr) == 0) {
                        val x = event.x * runtime.viewportWidth
                        val y = event.y * runtime.viewportHeight
                        when (event.type.toInt()) {
                            KEEL_XR_UI_EVENT_POINTER_MOVE -> runtime.onPointerMove(x, y)
                            KEEL_XR_UI_EVENT_POINTER_DOWN -> runtime.onPointerDown(x, y, event.button)
                            KEEL_XR_UI_EVENT_POINTER_UP -> runtime.onPointerUp(x, y, event.button)
                            KEEL_XR_UI_EVENT_WHEEL -> runtime.onWheel(x, y, event.wheel)
                            KEEL_XR_UI_EVENT_KEY_CHAR -> runtime.onKeyChar(event.codepoint.toInt())
                            KEEL_XR_UI_EVENT_KEY_BACKSPACE -> runtime.onKeyBackspace()
                            KEEL_XR_UI_EVENT_KEY_ENTER -> runtime.onKeyEnter()
                            KEEL_XR_UI_EVENT_KEY_CLOSE -> runtime.onKeyClose()
                        }
                    }
                }
                // 输入框获得/失去焦点时联动系统虚拟键盘（SteamVR 键盘事件随后从事件队列回来）
                val inputFocused = runtime.isTextInputFocused()
                if (inputFocused != keyboardVisible) {
                    keyboardVisible = inputFocused
                    api.uiShowKeyboard(inputFocused)
                }
                val displayList = runtime.displayList()
                if (runtime.revision != lastRevision) {
                    val rc = api.submit(DisplayListCodec.encode(displayList), runtime.revision)
                    if (rc != 0) Log.warn("提交 DisplayList 失败：$rc（${api.uiLastError()}）")
                    lastRevision = runtime.revision
                    if (!dumped && dumpPath.isNotBlank()) {
                        dumped = true
                        delay(120)
                        val dumpRc = api.saveFrameBmp(dumpPath)
                        Log.info("帧导出：$dumpPath（rc=$dumpRc）")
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

    private fun writeText(target: kotlinx.cinterop.CPointer<kotlinx.cinterop.ByteVar>, capacity: Int, text: String) {
        val bytes = text.encodeToByteArray()
        val length = minOf(bytes.size, capacity - 1)
        for (i in 0 until length) target[i] = bytes[i]
        target[length] = 0
    }
}
