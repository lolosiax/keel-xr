package moe.lolosia.keelxr.ui.preview.ime

import com.sun.jna.Memory
import com.sun.jna.Native
import java.io.File

/** JNA 加载与事件解码封装；所有原生调用都在演示主线程（EDT）串行发生。 */
object ImeHostNative {
    private const val ABI_VERSION = 1
    private const val TEXT_OFFSET = 24
    private const val TEXT_SIZE = 8192
    private const val EVENT_SIZE = TEXT_OFFSET + TEXT_SIZE

    private var library: ImeHostLibrary? = null
    private var eventBuffer: Memory? = null

    var lastError: String = ""
        private set

    val loaded: Boolean get() = library != null

    fun load(dllPath: String): Boolean {
        if (library != null) return true
        if (dllPath.isBlank()) {
            lastError = "未指定原生宿主 DLL 路径"
            return false
        }
        return try {
            val file = File(dllPath)
            if (!file.isFile) {
                lastError = "原生宿主 DLL 不存在：${file.absolutePath}"
                return false
            }
            val loadedLibrary = Native.load(file.absolutePath, ImeHostLibrary::class.java)
            val version = loadedLibrary.keel_xr_ime_abi_version()
            if (version != ABI_VERSION) {
                lastError = "原生宿主 ABI 版本不匹配：$version（期望 $ABI_VERSION）"
                return false
            }
            library = loadedLibrary
            eventBuffer = Memory(EVENT_SIZE.toLong())
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun start(): Int {
        val lib = library ?: return -1
        val rc = lib.keel_xr_ime_start()
        if (rc != 0) lastError = readLastError(lib)
        return rc
    }

    fun stop() {
        library?.keel_xr_ime_stop()
    }

    fun focus(): Int {
        val lib = library ?: return -1
        val rc = lib.keel_xr_ime_focus()
        if (rc != 0) lastError = readLastError(lib)
        return rc
    }

    fun blur(): Int = library?.keel_xr_ime_blur() ?: -1

    fun cancelComposition(): Int = library?.keel_xr_ime_cancel_composition() ?: -1

    fun selectCandidate(index: Int): Int = library?.keel_xr_ime_select_candidate(index) ?: -1

    fun prefetchCandidates(maxPages: Int): Int = library?.keel_xr_ime_prefetch_candidates(maxPages) ?: -1

    fun injectKey(vk: Int): Int = library?.keel_xr_ime_inject_key(vk) ?: -1

    fun isChineseMode(): Boolean = library?.keel_xr_ime_is_chinese_mode() == 1

    fun isFocused(): Boolean = library?.keel_xr_ime_is_focused() == 1

    fun pollEvent(): NativeImeEvent? {
        val lib = library ?: return null
        val buffer = eventBuffer ?: return null
        val rc = lib.keel_xr_ime_poll_event(buffer)
        if (rc <= 0) return null
        val type = buffer.getInt(0)
        val index = buffer.getInt(4)
        val count = buffer.getInt(8)
        val composing = buffer.getInt(12) != 0
        return when (type) {
            NativeImeEvent.TYPE_TEXT -> NativeImeEvent.Text(readUtf8(buffer))
            NativeImeEvent.TYPE_COMPOSITION -> NativeImeEvent.Composition(readUtf8(buffer), index, composing)
            NativeImeEvent.TYPE_CANDIDATES -> NativeImeEvent.Candidates(readCandidates(buffer, count), index, composing)
            NativeImeEvent.TYPE_KEY -> NativeImeEvent.Key(index, composing)
            NativeImeEvent.TYPE_STATUS -> NativeImeEvent.Status(index, readUtf8(buffer))
            else -> null
        }
    }

    private fun readLastError(lib: ImeHostLibrary): String = try {
        lib.keel_xr_ime_last_error()?.getString(0, "UTF-8").orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun readUtf8(buffer: Memory): String {
        val bytes = buffer.getByteArray(TEXT_OFFSET.toLong(), TEXT_SIZE)
        var length = 0
        while (length < bytes.size && bytes[length].toInt() != 0) length++
        return if (length == 0) "" else String(bytes, 0, length, Charsets.UTF_8)
    }

    private fun readCandidates(buffer: Memory, declaredCount: Int): List<String> {
        if (declaredCount <= 0) return emptyList()
        val bytes = buffer.getByteArray(TEXT_OFFSET.toLong(), TEXT_SIZE)
        val result = ArrayList<String>(declaredCount)
        var start = 0
        while (start < bytes.size && result.size < declaredCount) {
            var end = start
            while (end < bytes.size && bytes[end].toInt() != 0) end++
            if (end > start) result += String(bytes, start, end - start, Charsets.UTF_8)
            if (end >= bytes.size) break
            start = end + 1
        }
        return result
    }
}
