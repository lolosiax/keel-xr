package moe.lolosia.keelxr.plugin

import kotlinx.cinterop.*
import keelxrui.keel_xr_scene3d_config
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
    private val uiSetWheelActiveFn: CPointer<CFunction<(Int, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_set_wheel_active")?.reinterpret()
    private val uiSetOperateFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ui_set_operate")?.reinterpret()
    private val windowSetRotationFn: CPointer<CFunction<(CPointer<ByteVar>?, Float, Float, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_rotation")?.reinterpret()
    private val windowSetPointerCaptureFn: CPointer<CFunction<(CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_pointer_capture")?.reinterpret()
    private val windowSetPointerCaptureExFn: CPointer<CFunction<(CPointer<ByteVar>?, Int, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_pointer_capture_ex")?.reinterpret()
    private val scene3dRegisterFn: CPointer<CFunction<(CPointer<keel_xr_scene3d_config>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_register")?.reinterpret()
    private val scene3dUnregisterFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_unregister")?.reinterpret()
    private val scene3dSubmitFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<UByteVar>?, UInt, UInt) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_submit")?.reinterpret()
    private val scene3dSetAnchorFn: CPointer<CFunction<(CPointer<ByteVar>?, UInt, Float, Float, Float, CPointer<ByteVar>?, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_set_anchor")?.reinterpret()
    private val scene3dSetVisibleFn: CPointer<CFunction<(CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_set_visible")?.reinterpret()
    private val scene3dSetModeFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_scene3d_set_mode")?.reinterpret()
    private val windowSetOpacityFn: CPointer<CFunction<(CPointer<ByteVar>?, Float) -> Int>>? =
        GetProcAddress(module, "keel_xr_window_set_opacity")?.reinterpret()
    private val hapticPulseFn: CPointer<CFunction<(Int, Double) -> Int>>? =
        GetProcAddress(module, "keel_xr_haptic_pulse")?.reinterpret()

    private val missing: Boolean =
        sessionStartFn == null || sessionStopFn == null || sessionIsRunningFn == null || sessionLastErrorFn == null ||
            uiStartFn == null || uiStopFn == null || uiIsRunningFn == null || uiLastErrorFn == null || uiPollEventFn == null ||
            windowRegisterFn == null || windowUnregisterFn == null || windowSubmitFn == null ||
            windowSetGeometryFn == null || windowSetLodFn == null || windowSetPolarPoseFn == null ||
            windowSetPlacementFn == null || windowSetVisibleFn == null || windowShowKeyboardFn == null ||
            windowMeasureFn == null || windowSaveFrameFn == null || uiSetWheelActiveFn == null || uiSetOperateFn == null ||
            windowSetRotationFn == null || windowSetPointerCaptureFn == null ||
            scene3dRegisterFn == null || scene3dUnregisterFn == null ||
            scene3dSubmitFn == null || scene3dSetAnchorFn == null || scene3dSetVisibleFn == null ||
            scene3dSetModeFn == null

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

    /** 边框拖拽指针捕获；mode 0=冻结平面坐标（缩放/DPI），1=圆柱面移动（引擎直接求解位姿）。 */
    fun windowSetPointerCapture(key: String, active: Boolean, mode: Int = 0): Int = withCString(key) { keyPtr ->
        val flag = if (active) 1 else 0
        windowSetPointerCaptureExFn?.invoke(keyPtr, flag, mode)
            ?: windowSetPointerCaptureFn?.invoke(keyPtr, flag)
            ?: -1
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

    fun windowSetOpacity(key: String, opacity: Float): Int = withCString(key) { keyPtr ->
        windowSetOpacityFn?.invoke(keyPtr, opacity) ?: -1
    }

    /** 控制器触觉脉冲（hand: 0 左 / 1 右；时长由引擎夹到 2~4ms）。 */
    fun hapticPulse(hand: Int, durationSeconds: Double = 0.03): Int = hapticPulseFn?.invoke(hand, durationSeconds) ?: -1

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

    /** 轮盘展开/收起时按手提权对应 action set 优先级（hand: -1 双手 / 0 左 / 1 右）。 */
    fun uiSetWheelActive(active: Boolean, hand: Int = -1): Int =
        uiSetWheelActiveFn?.invoke(if (active) 1 else 0, hand) ?: -1

    /** 进入/退出操作模式：切换窗口 Overlay 的 SteamVR 激光鼠标交互。 */
    fun uiSetOperate(active: Boolean): Int =
        uiSetOperateFn?.invoke(if (active) 1 else 0) ?: -1

    fun windowSetRotation(key: String, yawDeg: Float, pitchDeg: Float, rollDeg: Float): Int =
        withCString(key) { keyPtr ->
            windowSetRotationFn?.invoke(keyPtr, yawDeg, pitchDeg, rollDeg) ?: -1
        }

    fun scene3dRegister(config: CPointer<keel_xr_scene3d_config>): Int = scene3dRegisterFn?.invoke(config) ?: -1

    fun scene3dUnregister(key: String): Int = withCString(key) { keyPtr ->
        scene3dUnregisterFn?.invoke(keyPtr) ?: -1
    }

    fun scene3dSubmit(key: String, bytes: ByteArray, revision: Int): Int = bytes.usePinned { pinned ->
        withCString(key) { keyPtr ->
            scene3dSubmitFn?.invoke(keyPtr, pinned.addressOf(0).reinterpret(), bytes.size.toUInt(), revision.toUInt()) ?: -1
        }
    }

    fun scene3dSetAnchor(
        key: String,
        billboard: Int,
        anchorX: Float,
        anchorY: Float,
        anchorZ: Float,
        anchorWindow: String,
        offsetMeters: Float,
    ): Int = withCString(key) { keyPtr ->
        withCString(anchorWindow) { windowPtr ->
            scene3dSetAnchorFn?.invoke(keyPtr, billboard.toUInt(), anchorX, anchorY, anchorZ, windowPtr, offsetMeters) ?: -1
        }
    }

    fun scene3dSetVisible(key: String, visible: Boolean): Int = withCString(key) { keyPtr ->
        scene3dSetVisibleFn?.invoke(keyPtr, if (visible) 1 else 0) ?: -1
    }

    fun scene3dSetMode(mode: Int): Int = scene3dSetModeFn?.invoke(mode) ?: -1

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
