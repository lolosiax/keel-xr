package moe.lolosia.keelxr.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.cbor.Cbor

/**
 * 桌面主面板宿主插件（manifest id = [HOST_PLUGIN_ID]）与外部插件的 Messenger 协议：
 * 输入/页面事件用 CBOR 编码，页面内容帧复用 [XrHostProtocol] 的紧凑二进制头 + 原始 KXDL 字节。
 *
 * - 外部插件 → 宿主：`keel-xr/desktop-frame`（[WindowFramePayload]）
 * - 宿主 → 页面拥有者：`keel-xr/desktop-input`（[DesktopInputEvent]）、`keel-xr/desktop-page-event`（[DesktopPageEvent]）
 * 页面注册/选择走 `@PublicApi`（`ctx.keelXrDesktopPluginOrNull`）。
 */
@OptIn(ExperimentalSerializationApi::class)
object DesktopHostProtocol {
    const val HOST_PLUGIN_ID = "keel-xr-desktop"
    const val CHANNEL_DESKTOP_FRAME = "keel-xr/desktop-frame"
    const val CHANNEL_DESKTOP_INPUT = "keel-xr/desktop-input"
    const val CHANNEL_DESKTOP_PAGE_EVENT = "keel-xr/desktop-page-event"

    private val cbor = Cbor { ignoreUnknownKeys = true }

    fun encodeDesktopInputEvent(event: DesktopInputEvent): ByteArray =
        cbor.encodeToByteArray(DesktopInputEvent.serializer(), event)

    fun decodeDesktopInputEvent(bytes: ByteArray): DesktopInputEvent? =
        runCatching { cbor.decodeFromByteArray(DesktopInputEvent.serializer(), bytes) }.getOrNull()

    fun encodeDesktopPageEvent(event: DesktopPageEvent): ByteArray =
        cbor.encodeToByteArray(DesktopPageEvent.serializer(), event)

    fun decodeDesktopPageEvent(bytes: ByteArray): DesktopPageEvent? =
        runCatching { cbor.decodeFromByteArray(DesktopPageEvent.serializer(), bytes) }.getOrNull()

    /** 桌面页面内容帧与 VR 窗口帧共用同一二进制布局，避免两套 KXDL 帧编码。 */
    fun encodeDesktopFrame(payload: WindowFramePayload): ByteArray = XrHostProtocol.encodeWindowFrame(payload)

    fun decodeDesktopFrame(bytes: ByteArray): WindowFramePayload? = XrHostProtocol.decodeWindowFrame(bytes)
}
