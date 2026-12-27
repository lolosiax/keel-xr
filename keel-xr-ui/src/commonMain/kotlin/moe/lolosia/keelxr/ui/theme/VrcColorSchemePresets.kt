package moe.lolosia.keelxr.ui.theme

import moe.lolosia.keelxr.ui.graphics.UiColor

/** 内置主题预设：默认蓝白云母，紫白为个人角色主题，另有暖色/无彩与 VRC 暗色。 */
object VrcColorSchemePresets {

    val BlueWhite: VrcColorScheme = lightPreset(
        id = "blue-white",
        name = "蓝白云母",
        canvas = 0xF3F7FF,
        accent = 0x4E7FEA,
        accentSecondary = 0x6FA8FF,
        ink = 0x173B5E,
        textPrimary = 0x2F3A55,
        textSecondary = 0x6B7F9E,
        accentSoft = 0xE6EFFF,
        outline = 0x384E7FEA,
        shadow = 0x292F5FA8,
    )

    val PurpleWhite: VrcColorScheme = lightPreset(
        id = "purple-white",
        name = "紫白云母",
        canvas = 0xF4F0FF,
        accent = 0x9B7BFF,
        accentSecondary = 0xFF8FC7,
        ink = 0x342668,
        textPrimary = 0x2F215F,
        textSecondary = 0x7A6BB0,
        accentSoft = 0xEFE9FF,
        outline = 0x389B7BFF,
        shadow = 0x296046B4,
    )

    val OrangeWhite: VrcColorScheme = lightPreset(
        id = "orange-white",
        name = "橙白云母",
        canvas = 0xFFF7EE,
        accent = 0xF2763D,
        accentSecondary = 0xFFB547,
        ink = 0x5A2A12,
        textPrimary = 0x4A2A18,
        textSecondary = 0x9C7A64,
        accentSoft = 0xFFEBDD,
        outline = 0x38F2763D,
        shadow = 0x29B4531E,
    )

    val RedWhite: VrcColorScheme = lightPreset(
        id = "red-white",
        name = "红白云母",
        canvas = 0xFFF3F3,
        accent = 0xE5484D,
        accentSecondary = 0xFF8A8A,
        ink = 0x5A1D20,
        textPrimary = 0x4A1F22,
        textSecondary = 0xA37478,
        accentSoft = 0xFFE5E5,
        outline = 0x38E5484D,
        shadow = 0x29A3292E,
    )

    val MonoWhite: VrcColorScheme = lightPreset(
        id = "mono-white",
        name = "黑白云母",
        canvas = 0xF5F5F6,
        accent = 0x1C1C1E,
        accentSecondary = 0x6E6E73,
        ink = 0x111113,
        textPrimary = 0x1C1C1E,
        textSecondary = 0x6E6E73,
        accentSoft = 0xE9E9EB,
        outline = 0x331C1C1E,
        shadow = 0x29000000,
    )

    val VrcBlueBlack: VrcColorScheme = darkPreset(
        id = "vrc-blue-black",
        name = "VRC 蓝黑",
        canvas = 0x0B1220,
        surface = 0x141C2E,
        accent = 0x4A9EFF,
        accentSecondary = 0x22314D,
        textPrimary = 0xE8EEF9,
        textSecondary = 0x93A4BF,
    )

    val VrcGreenBlack: VrcColorScheme = darkPreset(
        id = "vrc-green-black",
        name = "VRC 绿黑",
        canvas = 0x0A1410,
        surface = 0x12201A,
        accent = 0x4ADE80,
        accentSecondary = 0x163526,
        textPrimary = 0xE6F5EC,
        textSecondary = 0x8FAF9D,
    )

    /** 顺序即画廊中的主题切换顺序。 */
    val all: List<VrcColorScheme> = listOf(
        BlueWhite,
        PurpleWhite,
        OrangeWhite,
        RedWhite,
        MonoWhite,
        VrcBlueBlack,
        VrcGreenBlack,
    )

    val default: VrcColorScheme get() = BlueWhite

    fun byId(id: String): VrcColorScheme? = all.firstOrNull { it.id == id }

    private fun lightPreset(
        id: String,
        name: String,
        canvas: Long,
        accent: Long,
        accentSecondary: Long,
        ink: Long,
        textPrimary: Long,
        textSecondary: Long,
        accentSoft: Long,
        outline: Long,
        shadow: Long,
    ): VrcColorScheme = VrcColorScheme(
        id = id,
        displayName = name,
        mode = ThemeMode.Light,
        canvas = UiColor.opaque(canvas),
        surface = UiColor.opaque(0xFFFFFF),
        surfaceAlt = UiColor.opaque(canvas).mix(UiColor.opaque(0xFFFFFF), 0.55f),
        glassRegular = UiColor.opaque(0xFFFFFF).withAlpha(0.80f),
        glassThick = UiColor.opaque(0xFFFFFF).withAlpha(0.86f),
        glassThickest = UiColor.opaque(0xFFFFFF).withAlpha(0.92f),
        inkStrong = UiColor.opaque(ink),
        textPrimary = UiColor.opaque(textPrimary),
        textSecondary = UiColor.opaque(textSecondary),
        accent = UiColor.opaque(accent),
        accentSecondary = UiColor.opaque(accentSecondary),
        accentSoft = UiColor.opaque(accentSoft),
        outline = UiColor(outline.toUInt()),
        shadow = UiColor(shadow.toUInt()),
        onAccent = UiColor.opaque(0xFFFFFF),
        success = UiColor.opaque(0x0D8A7F),
        warning = UiColor.opaque(0xFFA64D),
        danger = UiColor.opaque(0xE05D5D),
        info = UiColor.opaque(0x2F7DE1),
    )

    private fun darkPreset(
        id: String,
        name: String,
        canvas: Long,
        surface: Long,
        accent: Long,
        accentSecondary: Long,
        textPrimary: Long,
        textSecondary: Long,
    ): VrcColorScheme = VrcColorScheme(
        id = id,
        displayName = name,
        mode = ThemeMode.Dark,
        canvas = UiColor.opaque(canvas),
        surface = UiColor.opaque(surface),
        surfaceAlt = UiColor.opaque(surface).mix(UiColor.opaque(0xFFFFFF), 0.08f),
        glassRegular = UiColor.opaque(surface).withAlpha(0.78f),
        glassThick = UiColor.opaque(surface).withAlpha(0.86f),
        glassThickest = UiColor.opaque(surface).withAlpha(0.94f),
        inkStrong = UiColor.opaque(textPrimary),
        textPrimary = UiColor.opaque(textPrimary),
        textSecondary = UiColor.opaque(textSecondary),
        accent = UiColor.opaque(accent),
        accentSecondary = UiColor.opaque(accentSecondary),
        accentSoft = UiColor.opaque(accent).mix(UiColor.opaque(surface), 0.72f),
        outline = UiColor.opaque(accent).withAlpha(0.32f),
        shadow = UiColor.opaque(0x000000).withAlpha(0.35f),
        onAccent = UiColor.opaque(0x0A0D14),
        success = UiColor.opaque(0x0D8A7F).mix(UiColor.opaque(0xFFFFFF), 0.15f),
        warning = UiColor.opaque(0xFFA64D),
        danger = UiColor.opaque(0xE05D5D).mix(UiColor.opaque(0xFFFFFF), 0.1f),
        info = UiColor.opaque(0x2F7DE1).mix(UiColor.opaque(0xFFFFFF), 0.15f),
    )
}
