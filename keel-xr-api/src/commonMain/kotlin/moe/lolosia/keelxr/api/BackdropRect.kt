package moe.lolosia.keelxr.api

/** 背景帧内的像素脏区（左上原点）。 */
data class BackdropRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)
