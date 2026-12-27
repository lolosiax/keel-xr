package moe.lolosia.keelxr.ui.graphics

/**
 * 一帧 DisplayList 引用的图片资源：RGBA8 直通 alpha、行优先、左上原点、无行填充。
 * [DrawCommand.Image] 只保存 [id]；渲染后端据此查表并按 id 缓存位图。
 */
class ImageResource(
    val id: String,
    val width: Int,
    val height: Int,
    val pixels: ByteArray,
) {
    init {
        require(id.isNotEmpty()) { "image id must not be empty" }
        require(width > 0 && height > 0) { "invalid image size ${width}x$height" }
        require(pixels.size.toLong() == width.toLong() * height * 4L) {
            "pixels length ${pixels.size} != $width * $height * 4"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageResource) return false
        return id == other.id && width == other.width && height == other.height &&
            pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + pixels.contentHashCode()
        return result
    }

    override fun toString(): String = "ImageResource($id, ${width}x$height, ${pixels.size}B)"
}
