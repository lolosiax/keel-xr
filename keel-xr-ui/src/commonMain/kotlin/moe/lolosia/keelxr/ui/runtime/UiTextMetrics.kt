package moe.lolosia.keelxr.ui.runtime

/** 文本测量启发式（CJK 按 1em、拉丁按 ~0.56em，等宽按 0.6em），与 DirectWrite/Java2D 实际排版大致对齐。 */
object UiTextMetrics {

    /**
     * 可选平台精确测量回调（JVM 预览用 Java2D FontMetrics 安装到此处）；
     * 为空时回退到启发式字符宽度。原生/VR 后端后续可注入 DirectWrite 测量。
     */
    var widthProvider: ((text: String, fontSize: Float, weight: Int, monospace: Boolean) -> Float)? = null

    data class Result(val width: Float, val height: Float, val lines: Int)

    /** 折行后的行切片（UTF-16 下标区间），用于文本绘制与输入框光标定位共享同一套排版。 */
    data class Slice(val start: Int, val end: Int)

    fun measure(
        text: String,
        fontSize: Float,
        weight: Int,
        maxWidth: Float,
        lineHeight: Float = 0f,
        monospace: Boolean = false,
    ): Result {
        val lh = if (lineHeight > 0f) lineHeight else fontSize * 1.45f
        if (text.isEmpty()) return Result(0f, lh, 1)
        val lines = wrapLines(text, fontSize, weight, maxWidth, monospace)
        var best = 0f
        for (line in lines) best = maxOf(best, lineWidth(line, fontSize, weight, monospace))
        val width = if (maxWidth > 0f) minOf(best, maxWidth) else best
        return Result(width, lh * lines.size, lines.size)
    }

    /** 单行不换行的宽度。 */
    fun lineWidth(text: String, fontSize: Float, weight: Int, monospace: Boolean = false): Float {
        widthProvider?.let { provider -> return maxOf(0f, provider(text, fontSize, weight, monospace)) }
        val boldFactor = if (weight >= 600) 1.05f else 1.0f
        var width = 0f
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val chars = if (cp > 0xFFFF) 2 else 1
            width += charWidth(cp, fontSize, monospace) * boldFactor
            i += chars
        }
        return width
    }

    /**
     * 按 [maxWidth] 折行并返回每行在原文中的 UTF-16 区间；`maxWidth<=0` 时只按换行符分段。
     * 绘制与光标命中/上下移动共用此结果，保证视觉行与逻辑下标一致。
     */
    fun layoutSlices(
        text: String,
        fontSize: Float,
        weight: Int,
        maxWidth: Float,
        monospace: Boolean = false,
    ): List<Slice> {
        if (text.isEmpty()) return listOf(Slice(0, 0))
        val out = mutableListOf<Slice>()
        val paragraphs = text.split('\n')
        var paraStart = 0
        for (paragraph in paragraphs) {
            val paraEnd = paraStart + paragraph.length
            if (paragraph.isEmpty()) {
                out += Slice(paraStart, paraStart)
            } else if (maxWidth <= 0f) {
                out += Slice(paraStart, paraEnd)
            } else {
                var lineStart = paraStart
                var lineW = 0f
                var i = 0
                while (i < paragraph.length) {
                    val cp = paragraph.codePointAt(i)
                    val chars = if (cp > 0xFFFF) 2 else 1
                    val piece = paragraph.substring(i, i + chars)
                    val w = lineWidth(piece, fontSize, weight, monospace)
                    val absolute = paraStart + i
                    if (lineStart < absolute && lineW + w > maxWidth + 0.01f) {
                        if (piece == " ") {
                            out += Slice(lineStart, absolute)
                            lineStart = absolute + chars
                            lineW = 0f
                            i += chars
                            continue
                        }
                        out += Slice(lineStart, absolute)
                        lineStart = absolute
                        lineW = 0f
                    }
                    lineW += w
                    i += chars
                }
                out += Slice(lineStart, paraEnd)
            }
            paraStart = paraEnd + 1
        }
        return if (out.isEmpty()) listOf(Slice(0, 0)) else out
    }

    /** 按 maxWidth 折行；maxWidth<=0 时只按换行符分段。 */
    fun wrapLines(
        text: String,
        fontSize: Float,
        weight: Int,
        maxWidth: Float,
        monospace: Boolean = false,
    ): List<String> {
        if (text.isEmpty()) return listOf("")
        return layoutSlices(text, fontSize, weight, maxWidth, monospace).map { slice ->
            text.substring(slice.start.coerceIn(0, text.length), slice.end.coerceIn(0, text.length))
        }
    }

    /** 光标下标落在哪一条视觉行；边界优先归上一行末尾。 */
    fun sliceIndexOfCaret(slices: List<Slice>, caret: Int): Int {
        if (slices.isEmpty()) return 0
        val index = caret.coerceAtLeast(0)
        for (i in slices.indices) {
            val slice = slices[i]
            if (index >= slice.start && index <= slice.end) return i
        }
        return slices.lastIndex
    }

    /** 单行超出 maxWidth 时截断并追加省略号；用于 Text/LIstItem 的单行省略。 */
    fun ellipsize(
        text: String,
        fontSize: Float,
        weight: Int,
        maxWidth: Float,
        monospace: Boolean = false,
        force: Boolean = false,
    ): String {
        if (maxWidth <= 0f) return text
        if (!force && lineWidth(text, fontSize, weight, monospace) <= maxWidth) return text
        val ellipsis = "…"
        if (force && lineWidth(text + ellipsis, fontSize, weight, monospace) <= maxWidth) return text + ellipsis
        var end = text.length
        while (end > 0) {
            val candidate = text.substring(0, end).trimEnd() + ellipsis
            if (lineWidth(candidate, fontSize, weight, monospace) <= maxWidth) return candidate
            end = if (end >= 2 && text[end - 1].isLowSurrogateSafe(text, end - 1)) end - 2 else end - 1
        }
        return ellipsis
    }

    private fun Char.isLowSurrogateSafe(text: String, index: Int): Boolean {
        val low = text[index].code
        if (low !in 0xDC00..0xDFFF || index == 0) return false
        val high = text[index - 1].code
        return high in 0xD800..0xDBFF
    }

    /**
     * 拉丁字符宽度取偏保守（略大于 Segoe UI 实际 advance），避免 DirectWrite 实测略宽于启发式时
     * 文本盒按测量宽度裁切导致末字被切掉；CJK 全角仍按 1em。
     */
    private fun charWidth(cp: Int, fontSize: Float, monospace: Boolean): Float = when {
        monospace && cp < 0x2E80 -> fontSize * 0.6f
        cp >= 0x2E80 -> fontSize
        cp == ' '.code -> fontSize * 0.30f
        cp in '0'.code..'9'.code -> fontSize * 0.62f
        cp in 'A'.code..'Z'.code -> fontSize * 0.70f
        cp in 'a'.code..'z'.code -> fontSize * 0.58f
        cp == '.'.code || cp == ','.code || cp == ':'.code || cp == ';'.code || cp == '!'.code || cp == '|'.code -> fontSize * 0.36f
        else -> fontSize * 0.60f
    }

    private fun String.codePointAt(index: Int): Int {
        val high = this[index].code
        if (high in 0xD800..0xDBFF && index + 1 < length) {
            val low = this[index + 1].code
            if (low in 0xDC00..0xDFFF) {
                return 0x10000 + ((high - 0xD800) shl 10) + (low - 0xDC00)
            }
        }
        return high
    }
}
