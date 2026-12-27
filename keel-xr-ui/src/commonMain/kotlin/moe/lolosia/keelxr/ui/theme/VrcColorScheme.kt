package moe.lolosia.keelxr.ui.theme

import moe.lolosia.keelxr.ui.graphics.UiColor

/**
 * 整套可替换的配色；形态/圆角/间距/动效由 [MicaStyle] 固定，不随主题变化。
 * 页面只消费语义字段，换主题只替换本对象。
 */
data class VrcColorScheme(
    val id: String,
    val displayName: String,
    val mode: ThemeMode,
    val canvas: UiColor,
    val surface: UiColor,
    val surfaceAlt: UiColor,
    val glassRegular: UiColor,
    val glassThick: UiColor,
    val glassThickest: UiColor,
    val inkStrong: UiColor,
    val textPrimary: UiColor,
    val textSecondary: UiColor,
    val accent: UiColor,
    val accentSecondary: UiColor,
    val accentSoft: UiColor,
    val outline: UiColor,
    val shadow: UiColor,
    val onAccent: UiColor,
    val success: UiColor,
    val warning: UiColor,
    val danger: UiColor,
    val info: UiColor,
) {
    val isDark: Boolean get() = mode == ThemeMode.Dark

    companion object {
        private val successColor = UiColor.opaque(0x0D8A7F)
        private val warningColor = UiColor.opaque(0xFFA64D)
        private val dangerColor = UiColor.opaque(0xE05D5D)
        private val infoColor = UiColor.opaque(0x2F7DE1)

        /** 用户自定义主题：种子色 + 明暗模式派生整套语义配色。 */
        fun derive(seed: UiColor, mode: ThemeMode, id: String = "custom", displayName: String = "自定义"): VrcColorScheme {
            val s = seed.withAlphaByte(255)
            return if (mode == ThemeMode.Light) {
                val white = UiColor.opaque(0xFFFFFF)
                val ink = s.mix(UiColor.opaque(0x14121F), 0.62f)
                VrcColorScheme(
                    id = id,
                    displayName = displayName,
                    mode = mode,
                    canvas = s.mix(white, 0.92f),
                    surface = white,
                    surfaceAlt = s.mix(white, 0.86f),
                    glassRegular = white.withAlpha(0.80f),
                    glassThick = white.withAlpha(0.86f),
                    glassThickest = white.withAlpha(0.92f),
                    inkStrong = ink,
                    textPrimary = ink.mix(UiColor.opaque(0x000000), 0.18f),
                    textSecondary = ink.mix(white, 0.42f),
                    accent = s,
                    accentSecondary = s.mix(UiColor.opaque(0x6FA8FF), 0.45f),
                    accentSoft = s.mix(white, 0.84f),
                    outline = s.withAlpha(0.22f),
                    shadow = s.mix(UiColor.opaque(0x1A1230), 0.55f).withAlpha(0.16f),
                    onAccent = white,
                    success = successColor,
                    warning = warningColor,
                    danger = dangerColor,
                    info = infoColor,
                )
            } else {
                val base = UiColor.opaque(0x0A0D14).mix(s, 0.10f)
                val surface = base.mix(UiColor.opaque(0xFFFFFF), 0.05f)
                val light = UiColor.opaque(0xFFFFFF).mix(s, 0.05f)
                VrcColorScheme(
                    id = id,
                    displayName = displayName,
                    mode = mode,
                    canvas = base,
                    surface = surface,
                    surfaceAlt = surface.mix(UiColor.opaque(0xFFFFFF), 0.07f),
                    glassRegular = surface.withAlpha(0.78f),
                    glassThick = surface.withAlpha(0.86f),
                    glassThickest = surface.withAlpha(0.94f),
                    inkStrong = light,
                    textPrimary = light,
                    textSecondary = light.withAlpha(0.62f),
                    accent = s.mix(UiColor.opaque(0xFFFFFF), 0.15f),
                    accentSecondary = s.mix(UiColor.opaque(0x6FA8FF), 0.45f).mix(UiColor.opaque(0xFFFFFF), 0.1f),
                    accentSoft = s.mix(surface, 0.72f),
                    outline = s.withAlpha(0.32f),
                    shadow = UiColor.opaque(0x000000).withAlpha(0.35f),
                    onAccent = UiColor.opaque(0x0A0D14),
                    success = successColor.mix(UiColor.opaque(0xFFFFFF), 0.15f),
                    warning = warningColor,
                    danger = dangerColor.mix(UiColor.opaque(0xFFFFFF), 0.1f),
                    info = infoColor.mix(UiColor.opaque(0xFFFFFF), 0.15f),
                )
            }
        }
    }
}
