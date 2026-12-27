package moe.lolosia.keelxr.ui.theme

/** 一套主题 = 固定形态不变量 + 可替换配色。 */
data class VrcTheme(
    val colors: VrcColorScheme = VrcColorSchemePresets.default,
    val style: MicaStyle = MicaStyle,
) {
    val name: String get() = colors.displayName
}
