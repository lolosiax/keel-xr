package moe.lolosia.keelxr.ui.preview.ime

import com.sun.jna.Library
import com.sun.jna.Pointer

/** `keel_xr_ime_host.dll` C ABI 的 JNA 映射；仅演示/测试环境使用。 */
interface ImeHostLibrary : Library {
    fun keel_xr_ime_abi_version(): Int
    fun keel_xr_ime_start(): Int
    fun keel_xr_ime_stop(): Int
    fun keel_xr_ime_focus(): Int
    fun keel_xr_ime_blur(): Int
    fun keel_xr_ime_cancel_composition(): Int
    fun keel_xr_ime_select_candidate(index: Int): Int
    fun keel_xr_ime_prefetch_candidates(maxPages: Int): Int
    fun keel_xr_ime_inject_key(vk: Int): Int
    fun keel_xr_ime_poll_event(out: Pointer): Int
    fun keel_xr_ime_is_chinese_mode(): Int
    fun keel_xr_ime_is_focused(): Int
    fun keel_xr_ime_last_error(): Pointer?
}
