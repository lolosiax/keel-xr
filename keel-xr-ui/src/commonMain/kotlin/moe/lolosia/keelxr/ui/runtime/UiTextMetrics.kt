package moe.lolosia.keelxr.ui.runtime

/** 文本测量启发式（CJK 按 1em、拉丁按 ~0.56em），与 DirectWrite/Java2D 实际排版大致对齐。 */
object UiTextMetrics {

    data class Result(val width: Float, val height: Float, val lines: Int)

    fun measure(text: String, fontSize: Float, weight: Int, maxWidth: Float): Result {
        val lineHeight = fontSize * 1.45f
        if (text.isEmpty()) return Result(0f, lineHeight, 1)
        val boldFactor = if (weight >= 600) 1.03f else 1.0f
        var lineWidth = 0f
        var best = 0f
        var lines = 1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val chars = if (cp > 0xFFFF) 2 else 1
            val ch = if (chars == 2) null else text[i]
            if (ch == '\n') {
                best = maxOf(best, lineWidth)
                lineWidth = 0f
                lines += 1
                i += chars
                continue
            }
            if (ch == ' ' && maxWidth > 0f && lineWidth + fontSize * 0.3f > maxWidth) {
                best = maxOf(best, lineWidth)
                lineWidth = 0f
                lines += 1
                i += chars
                continue
            }
            val w = charWidth(cp, fontSize) * boldFactor
            if (maxWidth > 0f && lineWidth > 0f && lineWidth + w > maxWidth) {
                best = maxOf(best, lineWidth)
                lineWidth = 0f
                lines += 1
            }
            lineWidth += w
            i += chars
        }
        best = maxOf(best, lineWidth)
        val width = if (maxWidth > 0f) minOf(best, maxWidth) else best
        return Result(width, lineHeight * lines, lines)
    }

    private fun charWidth(cp: Int, fontSize: Float): Float = when {
        cp >= 0x2E80 -> fontSize
        cp == ' '.code -> fontSize * 0.28f
        cp in '0'.code..'9'.code -> fontSize * 0.58f
        cp in 'A'.code..'Z'.code -> fontSize * 0.64f
        cp in 'a'.code..'z'.code -> fontSize * 0.54f
        cp == '.'.code || cp == ','.code || cp == ':'.code || cp == ';'.code || cp == '!'.code || cp == '|'.code -> fontSize * 0.32f
        else -> fontSize * 0.56f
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
