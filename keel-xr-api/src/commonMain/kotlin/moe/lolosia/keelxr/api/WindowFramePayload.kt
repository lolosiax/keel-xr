package moe.lolosia.keelxr.api

/** 外部插件提交窗口内容帧的原始载荷：窗口 key、revision 与 KXDL DisplayList 字节。 */
data class WindowFramePayload(
    val key: String,
    val revision: Int,
    val displayList: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowFramePayload) return false
        return key == other.key && revision == other.revision && displayList.contentEquals(other.displayList)
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + revision
        result = 31 * result + displayList.contentHashCode()
        return result
    }
}
