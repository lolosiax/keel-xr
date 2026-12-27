package moe.lolosia.keelxr.plugin

import kotlinx.cinterop.*
import keelxrui.keel_xr_session_config
import keelxrui.keel_xr_ui_config
import keelxrui.keel_xr_ui_event
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW

/**
 * 动态加载 keel_xr_openvr.dll（原生 DLL 在插件资源中物化，不由链接器静态绑定）。
 * cinterop 只用于结构体/常量定义，函数全部走 GetProcAddress。
 */
class KeelXrApi private constructor(private val module: HMODULE) {

    private val sessionStartFn: CPointer<CFunction<(CPointer<keel_xr_session_config>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_session_start")?.reinterpret()
    private val sessionStopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_session_stop")?.reinterpret()
    private val sessionIsRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_session_is_running")?.reinterpret()
    private val sessionLastErrorFn: CPointer<CFunction<() -> CPointer<kotlinx.cinterop.ByteVar>?>>? =
        GetProcAddress(module, "keel_xr_last_error")?.reinterpret()

    private val uiStartFn: CPointer<CFunction<(CPointer<keel_xr_ui_config>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_start")?.reinterpret()
    private val uiStopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_stop")?.reinterpret()
    private val uiIsRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_is_running")?.reinterpret()
    private val uiSubmitFn: CPointer<CFunction<(CPointer<kotlinx.cinterop.UByteVar>?, UInt, UInt) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_submit")?.reinterpret()
    private val uiPollEventFn: CPointer<CFunction<(CPointer<keel_xr_ui_event>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_poll_event")?.reinterpret()
    private val uiShowDashboardFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_show_dashboard")?.reinterpret()
    private val uiSetVisibleFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_set_visible")?.reinterpret()
    private val uiShowKeyboardFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_show_keyboard")?.reinterpret()
    private val uiSetOverlayModeFn: CPointer<CFunction<(Int, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_set_overlay_mode")?.reinterpret()
    private val uiLastErrorFn: CPointer<CFunction<() -> CPointer<kotlinx.cinterop.ByteVar>?>>? =
        GetProcAddress(module, "keel_xr_ui_last_error")?.reinterpret()
    private val uiSaveFrameFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_save_frame_bmp")?.reinterpret()

    private val missing: Boolean =
        sessionStartFn == null || sessionStopFn == null || sessionIsRunningFn == null || sessionLastErrorFn == null ||
            uiStartFn == null || uiStopFn == null || uiIsRunningFn == null || uiSubmitFn == null ||
            uiPollEventFn == null || uiShowDashboardFn == null || uiSetVisibleFn == null || uiLastErrorFn == null

    fun sessionStart(config: CPointer<keel_xr_session_config>): Int = sessionStartFn?.invoke(config) ?: -1
    fun sessionStop(): Int = sessionStopFn?.invoke() ?: -1
    fun sessionIsRunning(): Int = sessionIsRunningFn?.invoke() ?: 0
    fun sessionLastError(): String = sessionLastErrorFn?.invoke()?.toKString().orEmpty()

    fun uiStart(config: CPointer<keel_xr_ui_config>): Int = uiStartFn?.invoke(config) ?: -1
    fun uiStop(): Int = uiStopFn?.invoke() ?: -1
    fun uiIsRunning(): Int = uiIsRunningFn?.invoke() ?: 0
    fun uiShowDashboard(): Int = uiShowDashboardFn?.invoke() ?: -1
    fun uiSetVisible(visible: Boolean): Int = uiSetVisibleFn?.invoke(if (visible) 1 else 0) ?: -1
    fun uiShowKeyboard(show: Boolean): Int = uiShowKeyboardFn?.invoke(if (show) 1 else 0) ?: -1
    fun uiSetOverlayMode(dashboard: Boolean, hmdDistanceMeters: Float): Int =
        uiSetOverlayModeFn?.invoke(if (dashboard) 1 else 0, hmdDistanceMeters) ?: -1
    fun uiLastError(): String = uiLastErrorFn?.invoke()?.toKString().orEmpty()

    fun submit(bytes: ByteArray, revision: Int): Int = bytes.usePinned { pinned ->
        uiSubmitFn?.invoke(pinned.addressOf(0).reinterpret(), bytes.size.toUInt(), revision.toUInt()) ?: -1
    }

    fun pollEvent(out: CPointer<keel_xr_ui_event>): Int = uiPollEventFn?.invoke(out) ?: -1

    fun saveFrameBmp(path: String): Int = memScoped {
        val utf8 = path.encodeToByteArray()
        val buffer = allocArray<ByteVar>(utf8.size + 1)
        for (i in utf8.indices) buffer[i] = utf8[i]
        buffer[utf8.size] = 0
        uiSaveFrameFn?.invoke(buffer) ?: -1
    }

    fun close() {
        FreeLibrary(module)
    }

    companion object {
        private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100u
        private const val LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000u

        fun load(dllPath: String): KeelXrApi? = memScoped {
            val path = absolutePath(dllPath)
            val module = LoadLibraryExW(
                path,
                null,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
            ) ?: return@memScoped null
            val api = KeelXrApi(module)
            if (api.missing) {
                FreeLibrary(module)
                null
            } else {
                api
            }
        }

        private fun absolutePath(path: String): String {
            val required = GetFullPathNameW(path, 0u, null, null)
            if (required == 0u) return path
            return memScoped {
                val buffer = allocArray<UShortVar>(required.toInt() + 1)
                val written = GetFullPathNameW(path, required + 1u, buffer, null)
                if (written == 0u) path else buffer.toKString()
            }
        }
    }
}
