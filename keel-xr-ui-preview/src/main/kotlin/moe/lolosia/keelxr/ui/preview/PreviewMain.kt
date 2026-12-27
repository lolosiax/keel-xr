package moe.lolosia.keelxr.ui.preview

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import moe.lolosia.keelxr.api.WindowAspect
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.runtime.UiLint
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeButton
import moe.lolosia.keelxr.ui.window.WindowCompositor
import moe.lolosia.keelxr.ui.window.WindowManager

private data class Tile(
    val title: String,
    val theme: VrcColorScheme,
    val width: Int,
    val height: Int,
    val hoverId: String? = null,
    val pressId: String? = null,
    val focusId: String? = null,
)

fun main() {
    val outDir = File(System.getProperty("preview.out") ?: "build/preview")
    outDir.mkdirs()

    val lint = StringBuilder()
    fun renderTile(tile: Tile): Pair<BufferedImage, List<String>> {
        val runtime = UiRuntime(VrcTheme(tile.theme), WidgetGalleryScreen())
        runtime.resize(tile.width.toFloat(), tile.height.toFloat())
        if (tile.hoverId != null) runtime.hoveredId = tile.hoverId
        if (tile.pressId != null) runtime.pressedId = tile.pressId
        if (tile.focusId != null) runtime.focusedId = tile.focusId
        runtime.invalidate()
        val list = runtime.displayList()
        val issues = UiLint.check(runtime.layoutRoot(), tile.width.toFloat(), tile.height.toFloat(), runtime.theme)
        lint.appendLine("[${tile.title}] ${tile.theme.displayName} ${tile.width}x${tile.height}: ${if (issues.isEmpty()) "OK" else issues.joinToString("; ")}")
        return Java2dRenderer.render(list, tile.width, tile.height) to issues
    }

    // 单张主图：默认主题 + 默认 16:9 逻辑窗口 1280x720
    val mainTile = Tile("gallery", VrcColorSchemePresets.BlueWhite, 1280, 720)
    val (mainImage, _) = renderTile(mainTile)
    ImageIO.write(mainImage, "png", File(outDir, "gallery.png"))

    // 多尺寸 × 多主题接触表
    val sheetTiles = listOf(
        Tile("compact", VrcColorSchemePresets.BlueWhite, 360, 720),
        Tile("medium", VrcColorSchemePresets.BlueWhite, 600, 800),
        Tile("wide", VrcColorSchemePresets.BlueWhite, 1280, 720),
        Tile("purple", VrcColorSchemePresets.PurpleWhite, 760, 960),
        Tile("mono", VrcColorSchemePresets.MonoWhite, 760, 960),
        Tile("dark", VrcColorSchemePresets.VrcBlueBlack, 760, 960),
    )
    val rendered = sheetTiles.map { it to renderTile(it).first }
    writeSheet(File(outDir, "contact-sheet.png"), rendered, maxRowWidth = 2340)

    // 交互状态接触表
    val stateTiles = listOf(
        Tile("normal", VrcColorSchemePresets.BlueWhite, 600, 800),
        Tile("hover", VrcColorSchemePresets.BlueWhite, 600, 800, hoverId = "btn.primary"),
        Tile("pressed", VrcColorSchemePresets.BlueWhite, 600, 800, hoverId = "btn.primary", pressId = "btn.primary"),
        Tile("focus", VrcColorSchemePresets.BlueWhite, 600, 800, focusId = "field.nickname"),
    )
    val stateRendered = stateTiles.map { it to renderTile(it).first }
    writeSheet(File(outDir, "states.png"), stateRendered, maxRowWidth = 2600)

    File(outDir, "lint.txt").writeText(lint.toString())
    renderWindowPreview(outDir)
    println("Preview written to ${outDir.absolutePath}")
}

private fun renderWindowPreview(outDir: File) {
    val key = "keel-xr.ui.gallery"

    fun renderWindow(
        title: String,
        theme: VrcColorScheme,
        operate: Boolean,
        active: Boolean,
        locked: Boolean = false,
        hoverButton: WindowChromeButton? = null,
        expandToolbar: Boolean = false,
        titleReadOnly: Boolean = true,
        declaration: WindowDeclaration = WindowDeclaration(
            key = key,
            title = "窗口与材质示例",
            logicalSizePx = WindowSize.Landscape16x9,
        ),
    ): Pair<Tile, BufferedImage> {
        val manager = WindowManager(VrcTheme(theme))
        manager.setShowTitleInReadOnly(titleReadOnly)
        val entry = manager.addWindow(declaration)
        val layout = entry.layout()
        val contentRuntime = UiRuntime(VrcTheme(theme), WidgetGalleryScreen())
        contentRuntime.resize(layout.content.width, layout.content.height)
        val content = contentRuntime.displayList()
        if (locked) entry.locked = true
        manager.setOperateMode(operate, 0L)
        if (operate && active) manager.setActiveWindow(entry.key, 1L)
        var nowMs = 100L
        if (hoverButton != null) {
            val rect = layout.buttonRect(hoverButton)
            manager.onPointerMove(entry.key, rect.centerX / layout.surfaceWidth, rect.centerY / layout.surfaceHeight, nowMs)
            nowMs = 1000L + 100L
            manager.tick(nowMs)
        }
        if (expandToolbar) {
            manager.onPointerMove(entry.key, 8f / layout.surfaceWidth, layout.strip.centerY / layout.surfaceHeight, nowMs)
            nowMs += 1000L
            manager.tick(nowMs)
        }
        val composed = WindowCompositor.compose(manager, entry, content, nowMs)
        val image = Java2dRenderer.render(composed, composed.width.toInt(), composed.height.toInt())
        val tile = Tile(
            title = title,
            theme = theme,
            width = composed.width.toInt(),
            height = composed.height.toInt(),
        )
        return tile to image
    }

    val windowTiles = listOf(
        renderWindow("操作态 · 激活（16:9）", VrcColorSchemePresets.BlueWhite, operate = true, active = true),
        renderWindow(
            "操作态 · tooltip 1s",
            VrcColorSchemePresets.BlueWhite,
            operate = true,
            active = true,
            hoverButton = WindowChromeButton.LOCK,
        ),
        renderWindow("操作态 · 完整工具栏展开", VrcColorSchemePresets.BlueWhite, operate = true, active = true, expandToolbar = true),
        renderWindow("操作态 · 锁定位置", VrcColorSchemePresets.BlueWhite, operate = true, active = true, locked = true),
        renderWindow("只读态 · 隐藏控件保留标题", VrcColorSchemePresets.BlueWhite, operate = false, active = false),
        renderWindow(
            "只读态 · 隐藏标题",
            VrcColorSchemePresets.BlueWhite,
            operate = false,
            active = false,
            titleReadOnly = false,
        ),
        renderWindow(
            "竖屏 9:16（720×1280）",
            VrcColorSchemePresets.PurpleWhite,
            operate = true,
            active = true,
            declaration = WindowDeclaration(
                key = "keel-xr.ui.notes",
                title = "通知",
                aspect = WindowAspect.PORTRAIT_9_16,
                logicalSizePx = WindowSize.Portrait9x16,
            ),
        ),
        renderWindow("暗色主题 · 夜蓝云母", VrcColorSchemePresets.VrcBlueBlack, operate = true, active = true),
    )
    writeSheet(File(outDir, "window-states.png"), windowTiles, maxRowWidth = 2700)
    ImageIO.write(windowTiles[0].second, "png", File(outDir, "window-operate.png"))
    ImageIO.write(windowTiles[4].second, "png", File(outDir, "window-readonly.png"))
}

private fun writeSheet(
    file: File,
    tiles: List<Pair<Tile, BufferedImage>>,
    maxRowWidth: Int,
) {
    val pad = 24
    val captionHeight = 28
    val rows = mutableListOf<MutableList<Pair<Tile, BufferedImage>>>()
    var current = mutableListOf<Pair<Tile, BufferedImage>>()
    var currentWidth = pad
    for (entry in tiles) {
        val width = entry.second.width + pad
        if (current.isNotEmpty() && currentWidth + width > maxRowWidth) {
            rows += current
            current = mutableListOf()
            currentWidth = pad
        }
        current += entry
        currentWidth += width
    }
    if (current.isNotEmpty()) rows += current
    val sheetWidth = max(maxRowWidth.takeIf { rows.any { r -> r.size > 1 } } ?: 0, rows.maxOf { row -> row.sumOf { it.second.width + pad } + pad })
    val sheetHeight = rows.sumOf { row -> row.maxOf { it.second.height } + captionHeight + pad } + pad
    val sheet = BufferedImage(max(1, sheetWidth), max(1, sheetHeight), BufferedImage.TYPE_INT_ARGB)
    val g: Graphics2D = sheet.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = Color(0xEE, 0xF1, 0xF6)
    g.fillRect(0, 0, sheetWidth, sheetHeight)
    var y = pad
    for (row in rows) {
        var x = pad
        val rowHeight = row.maxOf { it.second.height }
        for ((tile, image) in row) {
            g.color = Color(0x33, 0x3A, 0x4A)
            g.font = Font("Microsoft YaHei UI", Font.PLAIN, 13)
            g.drawString("${tile.title} · ${tile.theme.displayName} · ${tile.width}x${tile.height}", x, y + 16)
            g.drawImage(image, x, y + captionHeight, null)
            x += image.width + pad
        }
        y += rowHeight + captionHeight + pad
    }
    g.dispose()
    ImageIO.write(sheet, "png", file)
}
