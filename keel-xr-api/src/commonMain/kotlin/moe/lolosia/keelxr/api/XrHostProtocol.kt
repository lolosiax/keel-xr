package moe.lolosia.keelxr.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.cbor.Cbor

/**
 * keel-xr 宿主插件（manifest id = [HOST_PLUGIN_ID]）与外部插件的 Messenger 协议：
 * 事件用 CBOR 编码，窗口内容帧用紧凑二进制头 + 原始 KXDL 字节（大字节不进 CBOR）。
 *
 * - 宿主 → 窗口拥有者：`keel-xr/window-event`（[WindowEvent]）、`keel-xr/window-input`（[WindowInputEvent]）
 * - 宿主 → 轮盘所属/外部插件：`keel-xr/wheel-event`（[WheelEvent]）
 * - 外部插件 → 宿主：`keel-xr/window-frame`（[WindowFramePayload]）
 * 注册窗口/轮盘槽位走 `@PublicApi`（`ctx.keelXrUiPluginOrNull`）。
 */
@OptIn(ExperimentalSerializationApi::class)
object XrHostProtocol {
    const val HOST_PLUGIN_ID = "keel-xr-ui"
    const val CHANNEL_WHEEL_EVENT = "keel-xr/wheel-event"
    const val CHANNEL_WINDOW_EVENT = "keel-xr/window-event"
    const val CHANNEL_WINDOW_INPUT = "keel-xr/window-input"
    const val CHANNEL_WINDOW_FRAME = "keel-xr/window-frame"
    const val CHANNEL_WINDOW_TEXT_INPUT = "keel-xr/window-text-input"

    const val FRAME_MAGIC_VERSION = 1
    private const val FRAME_HEADER_BYTES = 8

    private val cbor = Cbor { ignoreUnknownKeys = true }

    fun encodeWheelEvent(event: WheelEvent): ByteArray =
        cbor.encodeToByteArray(WheelEvent.serializer(), event)

    fun decodeWheelEvent(bytes: ByteArray): WheelEvent? =
        runCatching { cbor.decodeFromByteArray(WheelEvent.serializer(), bytes) }.getOrNull()

    fun encodeWindowEvent(event: WindowEvent): ByteArray =
        cbor.encodeToByteArray(WindowEvent.serializer(), event)

    fun decodeWindowEvent(bytes: ByteArray): WindowEvent? =
        runCatching { cbor.decodeFromByteArray(WindowEvent.serializer(), bytes) }.getOrNull()

    fun encodeWindowInputEvent(event: WindowInputEvent): ByteArray =
        cbor.encodeToByteArray(WindowInputEvent.serializer(), event)

    fun decodeWindowInputEvent(bytes: ByteArray): WindowInputEvent? =
        runCatching { cbor.decodeFromByteArray(WindowInputEvent.serializer(), bytes) }.getOrNull()

    fun encodeWindowTextInputState(state: WindowTextInputState): ByteArray =
        cbor.encodeToByteArray(WindowTextInputState.serializer(), state)

    fun decodeWindowTextInputState(bytes: ByteArray): WindowTextInputState? =
        runCatching { cbor.decodeFromByteArray(WindowTextInputState.serializer(), bytes) }.getOrNull()

    /** 编码窗口内容帧：`u8 version | u8 flags | u32 revision(LE) | u16 keyLen(LE) | key(UTF-8) | KXDL`。 */
    fun encodeWindowFrame(payload: WindowFramePayload): ByteArray {
        val keyBytes = payload.key.encodeToByteArray()
        require(keyBytes.size in 1..0xFFFF) { "窗口 key 长度非法" }
        val out = ByteArray(FRAME_HEADER_BYTES + keyBytes.size + payload.displayList.size)
        out[0] = FRAME_MAGIC_VERSION.toByte()
        out[1] = 0
        writeU32Le(out, 2, payload.revision)
        out[6] = (keyBytes.size and 0xFF).toByte()
        out[7] = ((keyBytes.size shr 8) and 0xFF).toByte()
        keyBytes.copyInto(out, FRAME_HEADER_BYTES)
        payload.displayList.copyInto(out, FRAME_HEADER_BYTES + keyBytes.size)
        return out
    }

    fun decodeWindowFrame(bytes: ByteArray): WindowFramePayload? {
        if (bytes.size < FRAME_HEADER_BYTES || (bytes[0].toInt() and 0xFF) != FRAME_MAGIC_VERSION) return null
        val revision = readU32Le(bytes, 2).toInt()
        val keyLen = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
        if (keyLen <= 0 || FRAME_HEADER_BYTES + keyLen > bytes.size) return null
        val key = bytes.copyOfRange(FRAME_HEADER_BYTES, FRAME_HEADER_BYTES + keyLen).decodeToString()
        val displayList = bytes.copyOfRange(FRAME_HEADER_BYTES + keyLen, bytes.size)
        return WindowFramePayload(key = key, revision = revision, displayList = displayList)
    }

    private fun writeU32Le(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun readU32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
