package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 功能区类型（对应 Windows 的客户区/非客户区与 WM_NCHITTEST 语义）。 */
@Serializable
enum class ChromeRegionKind {
    CONTENT,
    CAPTION,
    RESIZE_BR,
    DPI_SLIDER,
    CAPSULE_BUTTON,
    CUSTOM,
}
