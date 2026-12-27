package moe.lolosia.keelxr.plugin

import keelxrdesktop.KEEL_XR_DESKTOP_ABI_VERSION
import keelxrdesktop.KEEL_XR_DESKTOP_E_BUFFER_TOO_SMALL
import keelxrdesktop.keel_xr_desktop_config
import keelxrdesktop.keel_xr_desktop_event
import kotlinx.cinterop.*
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW

/**
 * 动态加载 keel_xr_desktop.dll（桌面窗口运行时，原生 DLL 在插件资源中物化，不由链接器静态绑定）。
 * cinterop 只用于结构体/常量定义，函数全部走 GetProcAddress。
 */
class KeelDesktopApi private constructor(private val module: HMODULE) {

    class Event(
        val type: Int,
        val x: Float,
        val y: Float,
        val button: Int,
        val codepoint: Int,
        val wheel: Float,
        val widthDp: Float,
        val heightDp: Float,
        val files: List<String>,
    )

    private val abiVersionFn: CPointer<CFunction<() -> UInt>>? =
        GetProcAddress(module, "keel_xr_desktop_abi_version")?.reinterpret()
    private val startFn: CPointer<CFunction<(CPointer<keel_xr_desktop_config>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_start")?.reinterpret()
    private val stopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_stop")?.reinterpret()
    private val destroyFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_destroy")?.reinterpret()
    private val isRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_is_running")?.reinterpret()
    private val showFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_show")?.reinterpret()
    private val hideFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_hide")?.reinterpret()
    private val setTitleFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_set_title")?.reinterpret()
    private val setSizeFn: CPointer<CFunction<(UInt, UInt) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_set_size")?.reinterpret()
    private val submitFrameFn: CPointer<CFunction<(CPointer<UByteVar>?, UInt, UInt) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_submit_frame")?.reinterpret()
    private val getSizeFn: CPointer<CFunction<(CPointer<FloatVar>?, CPointer<FloatVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_get_size")?.reinterpret()
    private val pollEventFn: CPointer<CFunction<(CPointer<keel_xr_desktop_event>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_poll_event")?.reinterpret()
    private val clipboardGetFn: CPointer<CFunction<(CPointer<ByteVar>?, UInt, CPointer<UIntVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_clipboard_get")?.reinterpret()
    private val clipboardSetFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_clipboard_set")?.reinterpret()
    private val openUrlFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_desktop_open_url")?.reinterpret()
    private val lastErrorFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>? =
        GetProcAddress(module, "keel_xr_desktop_last_error")?.reinterpret()

    private val missing: Boolean =
        abiVersionFn == null || startFn == null || stopFn == null || destroyFn == null || isRunningFn == null ||
            showFn == null || hideFn == null || setTitleFn == null || setSizeFn == null || submitFrameFn == null ||
            getSizeFn == null || pollEventFn == null || clipboardGetFn == null || clipboardSetFn == null ||
            openUrlFn == null || lastErrorFn == null

    fun abiVersion(): UInt = abiVersionFn?.invoke() ?: 0u

    fun start(widthDp: Int, heightDp: Int, title: String): Int = memScoped {
        val config = alloc<keel_xr_desktop_config>()
        config.abi_version = KEEL_XR_DESKTOP_ABI_VERSION.toUInt()
        config.width_dp = widthDp.coerceAtLeast(0).toUInt()
        config.height_dp = heightDp.coerceAtLeast(0).toUInt()
        writeText(config.title, 256, title)
        startFn?.invoke(config.ptr) ?: -1
    }

    fun stop(): Int = stopFn?.invoke() ?: -1
    fun destroy(): Int = destroyFn?.invoke() ?: -1
    fun isRunning(): Boolean = (isRunningFn?.invoke() ?: 0) != 0
    fun show(): Int = showFn?.invoke() ?: -1
    fun hide(): Int = hideFn?.invoke() ?: -1

    fun setTitle(title: String): Int = withCString(title) { titlePtr ->
        setTitleFn?.invoke(titlePtr) ?: -1
    }

    fun setSize(widthDp: Int, heightDp: Int): Int =
        setSizeFn?.invoke(widthDp.coerceAtLeast(0).toUInt(), heightDp.coerceAtLeast(0).toUInt()) ?: -1

    fun submitFrame(bytes: ByteArray, revision: Int): Int {
        if (bytes.isEmpty()) return -1
        return bytes.usePinned { pinned ->
            submitFrameFn?.invoke(pinned.addressOf(0).reinterpret(), bytes.size.toUInt(), revision.toUInt()) ?: -1
        }
    }

    fun getSize(): Pair<Float, Float>? = memScoped {
        val width = alloc<FloatVar>()
        val height = alloc<FloatVar>()
        val rc = getSizeFn?.invoke(width.ptr, height.ptr) ?: -1
        if (rc != 0) null else width.value to height.value
    }

    fun pollEvent(): Event? {
        val fn = pollEventFn ?: return null
        return memScoped {
            val event = alloc<keel_xr_desktop_event>()
            if (fn(event.ptr) <= 0) return@memScoped null
            val files = readFiles(event)
            Event(
                type = event.type.toInt(),
                x = event.x,
                y = event.y,
                button = event.button,
                codepoint = event.codepoint.toInt(),
                wheel = event.wheel,
                widthDp = event.width_dp,
                heightDp = event.height_dp,
                files = files,
            )
        }
    }

    fun clipboardGet(): String? = memScoped {
        val fn = clipboardGetFn ?: return@memScoped null
        val required = alloc<UIntVar>()
        val probe = fn(null, 0u, required.ptr)
        if (probe != KEEL_XR_DESKTOP_E_BUFFER_TOO_SMALL && probe != 0) return@memScoped null
        val size = required.value.toInt().coerceAtLeast(1)
        val buffer = ByteArray(size)
        val rc = buffer.usePinned { pinned ->
            fn(pinned.addressOf(0).reinterpret(), size.toUInt(), required.ptr)
        }
        if (rc != 0) return@memScoped null
        buffer.decodeToString().substringBefore('\u0000')
    }

    fun clipboardSet(text: String): Int = withCString(text) { textPtr ->
        clipboardSetFn?.invoke(textPtr) ?: -1
    }

    fun openUrl(url: String): Int = withCString(url) { urlPtr ->
        openUrlFn?.invoke(urlPtr) ?: -1
    }

    fun lastError(): String = lastErrorFn?.invoke()?.toKString().orEmpty()

    fun close() {
        FreeLibrary(module)
    }

    private fun readFiles(event: keel_xr_desktop_event): List<String> {
        val length = event.files_length.toInt()
        if (length <= 0) return emptyList()
        val bytes = event.files_utf8.readBytes(length)
        if (bytes.isEmpty()) return emptyList()
        return bytes.decodeToString().split('\u0000').filter { it.isNotEmpty() }
    }

    private inline fun <T> withCString(text: String, block: (CPointer<ByteVar>) -> T): T = memScoped {
        val utf8 = text.encodeToByteArray()
        val buffer = allocArray<ByteVar>(utf8.size + 1)
        for (i in utf8.indices) buffer[i] = utf8[i]
        buffer[utf8.size] = 0
        block(buffer)
    }

    private fun writeText(target: CPointer<ByteVar>, capacity: Int, text: String) {
        val bytes = text.encodeToByteArray()
        val length = minOf(bytes.size, capacity - 1)
        for (i in 0 until length) target[i] = bytes[i]
        target[length] = 0
    }

    companion object {
        private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100u
        private const val LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000u

        fun load(dllPath: String): KeelDesktopApi? = memScoped {
            val path = absolutePath(dllPath)
            val module = LoadLibraryExW(
                path,
                null,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
            ) ?: return@memScoped null
            val api = KeelDesktopApi(module)
            if (api.missing || api.abiVersion() != KEEL_XR_DESKTOP_ABI_VERSION.toUInt()) {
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
