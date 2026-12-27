package moe.lolosia.keelxr.ui.runtime

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.max
import moe.lolosia.keel.image.ImageCodec
import moe.lolosia.keel.image.ImageData

/**
 * 图片解码缓存：来源归一化（字节/Base64/data URI）后交给 keel-image 解码为 RGBA8。
 * 同步解码，供 [UiPainter]/[LayoutEngine] 在重建帧时调用；同一来源按目标边长分桶缓存。
 */
internal class UiImageCache {
    private class SourceEntry(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val id: String,
    )

    private val sources = mutableMapOf<String, SourceEntry>()
    private val decoded = mutableMapOf<String, ImageData>()
    private var decodedBytes: Long = 0L
    private var sourceBytes: Long = 0L

    /** 把目标最长边归一到 2 的幂分桶，避免同一图片因几像素误差反复解码。 */
    fun bucketEdge(edge: Float): Int {
        var value = 32
        val wanted = max(32, edge.toInt())
        while (value < wanted && value < MAX_EDGE) value *= 2
        return value.coerceAtMost(MAX_EDGE)
    }

    /** 稳定图片 id（来源内容哈希），写入 [DrawCommand.Image] 与 KXDL 资源表。 */
    fun imageId(source: UiImageSource): String? = sourceEntry(source)?.id

    /** 只读头部得到原始尺寸；不合法的来源返回 null。 */
    fun probe(source: UiImageSource): Pair<Int, Int>? {
        val entry = sourceEntry(source) ?: return null
        return entry.width to entry.height
    }

    /** 解码到目标最长边以内；失败返回 null（调用方绘制占位）。 */
    fun resolve(source: UiImageSource, maxEdge: Int): ImageData? {
        val entry = sourceEntry(source) ?: return null
        val edge = maxEdge.coerceIn(16, MAX_EDGE)
        val key = "${entry.id}@$edge"
        decoded[key]?.let { return it }
        val result = runCatching { ImageCodec.decodeScaled(entry.bytes, edge) }.getOrNull() ?: return null
        val bytes = result.width.toLong() * result.height * 4L
        if (decodedBytes + bytes > MAX_DECODED_BYTES) {
            decoded.clear()
            decodedBytes = 0L
        }
        decoded[key] = result
        decodedBytes += bytes
        return result
    }

    fun clear() {
        sources.clear()
        decoded.clear()
        decodedBytes = 0L
        sourceBytes = 0L
    }

    private fun sourceEntry(source: UiImageSource): SourceEntry? {
        val key = sourceKey(source)
        sources[key]?.let { return it }
        val bytes = when (source) {
            is UiImageSource.Bytes -> source.bytes
            is UiImageSource.Base64 -> decodeBase64(source.text)
            is UiImageSource.DataUri -> decodeDataUri(source.uri)
        } ?: return null
        if (bytes.isEmpty()) return null
        val info = runCatching { ImageCodec.probe(bytes) }.getOrNull() ?: return null
        if (info.width <= 0 || info.height <= 0) return null
        if (sources.size >= MAX_SOURCES || sourceBytes + bytes.size > MAX_SOURCE_BYTES) {
            sources.clear()
            decoded.clear()
            sourceBytes = 0L
            decodedBytes = 0L
        }
        val id = "img-${fnv64(bytes)}-${bytes.size}"
        val entry = SourceEntry(bytes, info.width, info.height, id)
        sources[key] = entry
        sourceBytes += bytes.size
        return entry
    }

    private fun sourceKey(source: UiImageSource): String = when (source) {
        is UiImageSource.Bytes -> "b:${fnv64(source.bytes)}:${source.bytes.size}"
        is UiImageSource.Base64 -> "s:${fnv64(source.text)}:${source.text.length}"
        is UiImageSource.DataUri -> "u:${fnv64(source.uri)}:${source.uri.length}"
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeBase64(text: String): ByteArray? {
        val cleaned = text.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return null
        return runCatching { Base64.Default.decode(cleaned) }
            .recoverCatching { Base64.UrlSafe.decode(cleaned) }
            .getOrNull()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeDataUri(uri: String): ByteArray? {
        val trimmed = uri.trim()
        if (!trimmed.startsWith("data:", ignoreCase = true)) return null
        val comma = trimmed.indexOf(',')
        if (comma <= 0) return null
        val header = trimmed.substring(5, comma)
        if (!header.contains(";base64", ignoreCase = true)) return null
        return decodeBase64(trimmed.substring(comma + 1))
    }

    companion object {
        private const val MAX_EDGE = 2048
        private const val MAX_SOURCES = 128
        private const val MAX_SOURCE_BYTES = 32L * 1024 * 1024
        private const val MAX_DECODED_BYTES = 64L * 1024 * 1024

        private fun fnv64(bytes: ByteArray): String {
            var hash = 0xcbf29ce484222325uL
            for (b in bytes) {
                hash = hash xor (b.toULong() and 0xFFuL)
                hash *= 0x100000001b3uL
            }
            return hash.toString(16).padStart(16, '0')
        }

        private fun fnv64(text: String): String {
            var hash = 0xcbf29ce484222325uL
            for (ch in text) {
                hash = hash xor (ch.code.toULong() and 0xFFuL)
                hash *= 0x100000001b3uL
            }
            return hash.toString(16).padStart(16, '0')
        }
    }
}
