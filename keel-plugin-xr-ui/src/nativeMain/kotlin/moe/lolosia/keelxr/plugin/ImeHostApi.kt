package moe.lolosia.keelxr.plugin

import kotlinx.cinterop.*
import moe.lolosia.keelxr.ui.ime.KeyboardImeEvent
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW

/**
 * 动态加载 keel_xr_ime_host.dll（Windows IMM32 隐藏宿主窗口），把系统输入法的组合串、
 * 候选列表、提交文本与按键事件回传给 VR 虚拟键盘弹窗。与 KeelXrApi 一样走 LoadLibraryExW + GetProcAddress，
 * 不静态链接；事件用定长二进制结构体轮询，不走 JSON。
 */
class ImeHostApi private constructor(private val module: HMODULE) {

    private val abiVersionFn: CPointer<CFunction<() -> UInt>>? =
        GetProcAddress(module, "keel_xr_ime_abi_version")?.reinterpret()
    private val startFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_start")?.reinterpret()
    private val stopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_stop")?.reinterpret()
    private val focusFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_focus")?.reinterpret()
    private val blurFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_blur")?.reinterpret()
    private val cancelCompositionFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_cancel_composition")?.reinterpret()
    private val selectCandidateFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_select_candidate")?.reinterpret()
    private val prefetchCandidatesFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_prefetch_candidates")?.reinterpret()
    private val injectKeyFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_inject_key")?.reinterpret()
    private val pollEventFn: CPointer<CFunction<(CPointer<kotlinx.cinterop.ByteVar>?) -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_poll_event")?.reinterpret()
    private val isChineseModeFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_is_chinese_mode")?.reinterpret()
    private val isFocusedFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "keel_xr_ime_is_focused")?.reinterpret()
    private val lastErrorFn: CPointer<CFunction<() -> CPointer<kotlinx.cinterop.ByteVar>?>>? =
        GetProcAddress(module, "keel_xr_ime_last_error")?.reinterpret()

    private val eventBuffer: ByteArray = ByteArray(EVENT_SIZE)

    private val missing: Boolean =
        abiVersionFn == null || startFn == null || stopFn == null || focusFn == null || blurFn == null ||
            cancelCompositionFn == null || selectCandidateFn == null || prefetchCandidatesFn == null ||
            injectKeyFn == null || pollEventFn == null || isChineseModeFn == null || isFocusedFn == null ||
            lastErrorFn == null

    fun abiVersion(): Int = abiVersionFn?.invoke()?.toInt() ?: -1
    fun start(): Int = startFn?.invoke() ?: -1
    fun stop(): Int = stopFn?.invoke() ?: -1
    fun focus(): Int = focusFn?.invoke() ?: -1
    fun blur(): Int = blurFn?.invoke() ?: -1
    fun cancelComposition(): Int = cancelCompositionFn?.invoke() ?: -1
    fun selectCandidate(index: Int): Int = selectCandidateFn?.invoke(index) ?: -1
    fun prefetchCandidates(maxPages: Int): Int = prefetchCandidatesFn?.invoke(maxPages) ?: -1
    fun injectKey(vk: Int): Int = injectKeyFn?.invoke(vk) ?: -1
    fun isChineseMode(): Boolean = isChineseModeFn?.invoke() == 1
    fun isFocused(): Boolean = isFocusedFn?.invoke() == 1
    fun lastError(): String = lastErrorFn?.invoke()?.toKString().orEmpty()

    /** 轮询一条原生事件；0 表示队列为空，负数表示宿主未运行。 */
    fun pollEvent(): KeyboardImeEvent? {
        val rc = eventBuffer.usePinned { pinned ->
            pollEventFn?.invoke(pinned.addressOf(0)) ?: -1
        }
        if (rc <= 0) return null
        val type = intAt(0)
        val index = intAt(4)
        val count = intAt(8)
        val composing = intAt(12) != 0
        return when (type) {
            KeyboardImeEvent.TYPE_TEXT -> KeyboardImeEvent.Text(readUtf8())
            KeyboardImeEvent.TYPE_COMPOSITION -> KeyboardImeEvent.Composition(readUtf8(), index, composing)
            KeyboardImeEvent.TYPE_CANDIDATES -> KeyboardImeEvent.Candidates(readCandidates(count), index, composing)
            KeyboardImeEvent.TYPE_KEY -> KeyboardImeEvent.Key(index, composing)
            KeyboardImeEvent.TYPE_STATUS -> KeyboardImeEvent.Status(index, readUtf8())
            else -> null
        }
    }

    fun close() {
        FreeLibrary(module)
    }

    private fun intAt(offset: Int): Int {
        val b = eventBuffer
        return (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readUtf8(): String {
        val start = TEXT_OFFSET
        var length = 0
        while (length < TEXT_SIZE && eventBuffer[start + length].toInt() != 0) length++
        if (length == 0) return ""
        return eventBuffer.decodeToString(start, start + length)
    }

    private fun readCandidates(declaredCount: Int): List<String> {
        if (declaredCount <= 0) return emptyList()
        val result = ArrayList<String>(declaredCount)
        val limit = TEXT_OFFSET + TEXT_SIZE
        var start = TEXT_OFFSET
        while (start < limit && result.size < declaredCount) {
            var end = start
            while (end < limit && eventBuffer[end].toInt() != 0) end++
            if (end > start) result += eventBuffer.decodeToString(start, end)
            if (end >= limit) break
            start = end + 1
        }
        return result
    }

    companion object {
        private const val ABI_VERSION = 1
        private const val TEXT_OFFSET = 24
        private const val TEXT_SIZE = 8192
        private const val EVENT_SIZE = TEXT_OFFSET + TEXT_SIZE
        private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100u
        private const val LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000u

        fun load(dllPath: String): ImeHostApi? {
            val path = absolutePath(dllPath)
            val module = LoadLibraryExW(
                path,
                null,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
            ) ?: return null
            val api = ImeHostApi(module)
            if (api.missing || api.abiVersion() != ABI_VERSION) {
                FreeLibrary(module)
                return null
            }
            return api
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
