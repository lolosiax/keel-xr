package moe.lolosia.keelxr.ui.preview

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.runtime.UiLint
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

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

    // 单张主图：默认主题 + 默认 2:1 逻辑窗口 1200x600
    val mainTile = Tile("gallery", VrcColorSchemePresets.BlueWhite, 1200, 600)
    val (mainImage, _) = renderTile(mainTile)
    ImageIO.write(mainImage, "png", File(outDir, "gallery.png"))

    // 多尺寸 × 多主题接触表
    val sheetTiles = listOf(
        Tile("compact", VrcColorSchemePresets.BlueWhite, 360, 720),
        Tile("medium", VrcColorSchemePresets.BlueWhite, 600, 800),
        Tile("wide", VrcColorSchemePresets.BlueWhite, 1200, 600),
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
    println("Preview written to ${outDir.absolutePath}")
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
