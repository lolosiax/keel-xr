package moe.lolosia.keelxr.ui.runtime

/** 图片来源：原始字节、Base64 文本或 data URI；格式由 keel-image 统一识别（PNG/JPEG/WebP/GIF）。 */
sealed interface UiImageSource {

    /** 已编码的图片字节（如网络下载、文件读取或组件导出的 PNG/JPEG/WebP/GIF）。 */
    class Bytes(val bytes: ByteArray) : UiImageSource {
        override fun equals(other: Any?): Boolean = other is Bytes && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()

        override fun toString(): String = "UiImageSource.Bytes(${bytes.size})"
    }

    /** 标准或 URL 安全的 Base64 文本（允许换行/空白，不要求 data URI 前缀）。 */
    data class Base64(val text: String) : UiImageSource

    /** `data:image/png;base64,...` 形式的 data URI。 */
    data class DataUri(val uri: String) : UiImageSource
}
