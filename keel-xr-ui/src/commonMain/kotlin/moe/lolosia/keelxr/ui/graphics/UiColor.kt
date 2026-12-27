package moe.lolosia.keelxr.ui.graphics

import kotlin.jvm.JvmInline

/** 打包的 ARGB 颜色（0xAARRGGBB），与 C 侧 `0xRRGGBBAA` 约定在编解码层做转换。 */
@JvmInline
value class UiColor(val argb: UInt) {

    val alpha: Float get() = ((argb shr 24) and 0xFFu).toFloat() / 255f
    val red: Int get() = ((argb shr 16) and 0xFFu).toInt()
    val green: Int get() = ((argb shr 8) and 0xFFu).toInt()
    val blue: Int get() = (argb and 0xFFu).toInt()

    fun withAlpha(fraction: Float): UiColor {
        val a = (fraction.coerceIn(0f, 1f) * 255f).toInt().toUInt()
        return UiColor((a shl 24) or (argb and 0x00FFFFFFu))
    }

    fun withAlphaByte(a: Int): UiColor =
        UiColor(((a.coerceIn(0, 255)).toUInt() shl 24) or (argb and 0x00FFFFFFu))

    /** amount=0 返回自身，amount=1 返回 [other]。 */
    fun mix(other: UiColor, amount: Float): UiColor {
        val t = amount.coerceIn(0f, 1f)
        return UiColor(
            (0xFFu shl 24) or
                (mixChannel(red, other.red, t).toUInt() shl 16) or
                (mixChannel(green, other.green, t).toUInt() shl 8) or
                mixChannel(blue, other.blue, t).toUInt(),
        )
    }

    /** 与透明度分开混合的 RGB 插值，结果不透明。 */
    fun mixRgb(other: UiColor, amount: Float): UiColor =
        withAlphaByte(255).mix(other.withAlphaByte(255), amount)

    private fun mixChannel(a: Int, b: Int, t: Float): Int =
        (a + (b - a) * t + 0.5f).toInt().coerceIn(0, 255)

    companion object {
        val Transparent = UiColor(0x00000000u)

        fun opaque(hex: Long): UiColor = UiColor((hex.toUInt() and 0x00FFFFFFu) or 0xFF000000u)

        fun fromArgb(alpha: Int, red: Int, green: Int, blue: Int): UiColor =
            UiColor(
                (alpha.coerceIn(0, 255).toUInt() shl 24) or
                    (red.coerceIn(0, 255).toUInt() shl 16) or
                    (green.coerceIn(0, 255).toUInt() shl 8) or
                    blue.coerceIn(0, 255).toUInt(),
            )
    }
}
