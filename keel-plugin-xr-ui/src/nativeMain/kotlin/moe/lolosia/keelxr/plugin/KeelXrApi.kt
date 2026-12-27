package moe.lolosia.keelxr.plugin

import kotlinx.cinterop.*
import keelxrui.keel_xr_session_config
import keelxrui.keel_xr_window_config
import keelxrui.keel_xr_window_event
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

    private val uiStartFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_start")?.reinterpret()
    private val uiStopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_stop")?.reinterpret()
    private val uiIsRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_is_running")?.reinterpret()
    private val uiLastErrorFn: CPointer<CFunction<() -> CPointer<kotlinx.cinterop.ByteVar>?>>? =
        GetProcAddress(module, "keel_xr_ui_last_error")?.reinterpret()
    private val uiPollEventFn: CPointer<CFunction<(CPointer<keel_xr_window_event>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_poll_event")?.reinterpret()

    private val windowRegisterFn: CPointer<CFunction<(CPointer<keel_xr_window_config>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_register")?.reinterpret()
    private val windowUnregisterFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_unregister")?.reinterpret()
    private val windowSubmitFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<UByteVar>?, UInt, UInt) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_submit")?.reinterpret()
    private val windowSetGeometryFn: CPointer<CFunction<(CPointer<ByteVar>?, UInt, UInt, UInt, UInt, Float, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_geometry")?.reinterpret()
    private val windowSetLodFn: CPointer<CFunction<(CPointer<ByteVar>?, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_lod")?.reinterpret()
    private val windowSetPolarPoseFn: CPointer<CFunction<(CPointer<ByteVar>?, Float, Float, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_polar_pose")?.reinterpret()
    private val windowSetPlacementFn: CPointer<CFunction<(CPointer<ByteVar>?, UInt, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_placement")?.reinterpret()
    private val windowSetVisibleFn: CPointer<CFunction<(CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_visible")?.reinterpret()
    private val windowShowKeyboardFn: CPointer<CFunction<(CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_show_keyboard")?.reinterpret()
    private val windowMeasureFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<FloatVar>?, CPointer<FloatVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_measure")?.reinterpret()
    private val windowSaveFrameFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_save_frame_bmp")?.reinterpret()

    private val missing: Boolean =
        sessionStartFn == null || sessionStopFn == null || sessionIsRunningFn == null || sessionLastErrorFn == null ||
            uiStartFn == null || uiStopFn == null || uiIsRunningFn == null || uiLastErrorFn == null || uiPollEventFn == null ||
            windowRegisterFn == null || windowUnregisterFn == null || windowSubmitFn == null ||
            windowSetGeometryFn == null || windowSetLodFn == null || windowSetPolarPoseFn == null ||
            windowSetPlacementFn == null || windowSetVisibleFn == null || windowShowKeyboardFn == null ||
            windowMeasureFn == null || windowSaveFrameFn == null

    fun sessionStart(config: CPointer<keel_xr_session_config>): Int = sessionStartFn?.invoke(config) ?: -1
    fun sessionStop(): Int = sessionStopFn?.invoke() ?: -1
    fun sessionIsRunning(): Int = sessionIsRunningFn?.invoke() ?: 0
    fun sessionLastError(): String = sessionLastErrorFn?.invoke()?.toKString().orEmpty()

    fun uiStart(): Int = uiStartFn?.invoke() ?: -1
    fun uiStop(): Int = uiStopFn?.invoke() ?: -1
    fun uiIsRunning(): Int = uiIsRunningFn?.invoke() ?: 0
    fun uiLastError(): String = uiLastErrorFn?.invoke()?.toKString().orEmpty()
    fun pollEvent(out: CPointer<keel_xr_window_event>): Int = uiPollEventFn?.invoke(out) ?: -1

    fun windowRegister(config: CPointer<keel_xr_window_config>): Int = windowRegisterFn?.invoke(config) ?: -1

    fun windowUnregister(key: String): Int = withCString(key) { keyPtr ->
        windowUnregisterFn?.invoke(keyPtr) ?: -1
    }

    fun windowSubmit(key: String, bytes: ByteArray, revision: Int): Int = bytes.usePinned { pinned ->
        withCString(key) { keyPtr ->
            windowSubmitFn?.invoke(keyPtr, pinned.addressOf(0).reinterpret(), bytes.size.toUInt(), revision.toUInt()) ?: -1
        }
    }

    fun windowSetGeometry(
        key: String,
        surfaceWidthDp: Float,
        surfaceHeightDp: Float,
        cardWidthDp: Float,
        cardHeightDp: Float,
        dpi: Float,
        widthMetersAtDpi1: Float,
    ): Int = withCString(key) { keyPtr ->
        windowSetGeometryFn?.invoke(
            keyPtr,
            surfaceWidthDp.toUInt(),
            surfaceHeightDp.toUInt(),
            cardWidthDp.toUInt(),
            cardHeightDp.toUInt(),
            dpi,
            widthMetersAtDpi1,
        ) ?: -1
    }

    fun windowSetLod(key: String, scale: Float): Int = withCString(key) { keyPtr ->
        windowSetLodFn?.invoke(keyPtr, scale) ?: -1
    }

    fun windowSetPolarPose(key: String, azimuthDeg: Float, radiusMeters: Float, heightMeters: Float): Int =
        withCString(key) { keyPtr ->
            windowSetPolarPoseFn?.invoke(keyPtr, azimuthDeg, radiusMeters, heightMeters) ?: -1
        }

    fun windowSetPlacement(key: String, followHead: Boolean, distanceMeters: Float): Int = withCString(key) { keyPtr ->
        windowSetPlacementFn?.invoke(keyPtr, if (followHead) 1u else 0u, distanceMeters) ?: -1
    }

    fun windowSetVisible(key: String, visible: Boolean): Int = withCString(key) { keyPtr ->
        windowSetVisibleFn?.invoke(keyPtr, if (visible) 1 else 0) ?: -1
    }

    fun windowShowKeyboard(key: String, show: Boolean): Int = withCString(key) { keyPtr ->
        windowShowKeyboardFn?.invoke(keyPtr, if (show) 1 else 0) ?: -1
    }

    fun windowMeasure(key: String): Pair<Float, Float>? = memScoped {
        val distance = alloc<FloatVar>()
        val angular = alloc<FloatVar>()
        val rc = withCString(key) { keyPtr ->
            windowMeasureFn?.invoke(keyPtr, distance.ptr, angular.ptr) ?: -1
        }
        if (rc == 0) distance.value to angular.value else null
    }

    fun windowSaveFrameBmp(key: String, path: String): Int = withCString(key) { keyPtr ->
        withCString(path) { pathPtr ->
            windowSaveFrameFn?.invoke(keyPtr, pathPtr) ?: -1
        }
    }

    fun close() {
        FreeLibrary(module)
    }

    private inline fun <T> withCString(text: String, block: (CPointer<ByteVar>) -> T): T = memScoped {
        val utf8 = text.encodeToByteArray()
        val buffer = allocArray<ByteVar>(utf8.size + 1)
        for (i in utf8.indices) buffer[i] = utf8[i]
        buffer[utf8.size] = 0
        block(buffer)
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
