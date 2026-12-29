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
import moe.lolosia.keelxr.ui.gallery.ComponentGalleryScreen
import moe.lolosia.keelxr.ui.gallery.WidgetGalleryScreen
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardCompositor
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardPage
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardState
import moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant
import moe.lolosia.keelxr.ui.preview.ime.ImeDemoScreen
import moe.lolosia.keelxr.ui.runtime.UiLint
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScreen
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
    val setup: (UiRuntime) -> Unit = {},
)

fun main() {
    Java2dRenderer.installTextMeasurement()
    val outDir = File(System.getProperty("preview.out") ?: "build/preview")
    outDir.mkdirs()

    val lint = StringBuilder()
    fun renderTile(tile: Tile, screenFactory: () -> UiScreen = { WidgetGalleryScreen() }): Pair<BufferedImage, List<String>> {
        val runtime = UiRuntime(VrcTheme(tile.theme), screenFactory())
        runtime.resize(tile.width.toFloat(), tile.height.toFloat())
        if (tile.hoverId != null) runtime.hoveredId = tile.hoverId
        if (tile.pressId != null) runtime.pressedId = tile.pressId
        if (tile.focusId != null) runtime.focusedId = tile.focusId
        tile.setup(runtime)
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

    // 扩展控件展示：文字排版 / 输入框增强 / 导航与分段 / 图标 / 进度 / 布局 / 对话框
    val componentFactory: () -> UiScreen = { ComponentGalleryScreen() }
    val controlsMain = renderTile(Tile("controls", VrcColorSchemePresets.BlueWhite, 1280, 720), componentFactory).first
    ImageIO.write(controlsMain, "png", File(outDir, "controls.png"))
    val componentTiles = listOf(
        Tile("compact", VrcColorSchemePresets.BlueWhite, 360, 720),
        Tile("medium", VrcColorSchemePresets.BlueWhite, 600, 800),
        Tile("wide", VrcColorSchemePresets.BlueWhite, 1280, 720),
        Tile("purple", VrcColorSchemePresets.PurpleWhite, 760, 960),
        Tile("dark", VrcColorSchemePresets.VrcBlueBlack, 760, 960),
    )
    val componentRendered = componentTiles.map { it to renderTile(it, componentFactory).first }
    writeSheet(File(outDir, "controls-sheet.png"), componentRendered, maxRowWidth = 2340)

    val dialogTiles = listOf(
        Tile("确认对话框 · 浅色", VrcColorSchemePresets.BlueWhite, 900, 700, setup = { it.state.setFlag("comp.dialog", true) }),
        Tile("确认对话框 · 暗色", VrcColorSchemePresets.VrcBlueBlack, 900, 700, setup = { it.state.setFlag("comp.dialog", true) }),
        Tile("可点击 Box 悬停", VrcColorSchemePresets.BlueWhite, 760, 960, hoverId = "comp.click.box"),
    )
    val dialogRendered = dialogTiles.map { it to renderTile(it, componentFactory).first }
    writeSheet(File(outDir, "controls-states.png"), dialogRendered, maxRowWidth = 2700)
    ImageIO.write(dialogRendered[0].second, "png", File(outDir, "dialog.png"))

    // 滚动到中下部的分段接触表：导航/评分/按钮/进度/布局/图标
    val sectionTiles = listOf(
        Tile("输入框与导航", VrcColorSchemePresets.BlueWhite, 1280, 720, setup = { it.scrollOffsets["components"] = 300f }),
        Tile("按钮与状态", VrcColorSchemePresets.BlueWhite, 1280, 720, setup = { it.scrollOffsets["components"] = 720f }),
        Tile("布局与图标", VrcColorSchemePresets.BlueWhite, 1280, 720, setup = { it.scrollOffsets["components"] = 9999f }),
        Tile("暗色 · 布局与图标", VrcColorSchemePresets.VrcBlueBlack, 1280, 720, setup = { it.scrollOffsets["components"] = 9999f }),
    )
    val sectionRendered = sectionTiles.map { it to renderTile(it, componentFactory).first }
    writeSheet(File(outDir, "controls-sections.png"), sectionRendered, maxRowWidth = 2700)
    ImageIO.write(sectionRendered[1].second, "png", File(outDir, "controls-sections-2.png"))
    ImageIO.write(sectionRendered[2].second, "png", File(outDir, "controls-sections-3.png"))

    File(outDir, "lint.txt").writeText(lint.toString())
    renderWindowPreview(outDir)
    renderWheelPreview(outDir)
    renderGizmoPreview(outDir)
    renderImePreview(outDir, lint)
    File(outDir, "lint.txt").writeText(lint.toString())
    println("Preview written to ${outDir.absolutePath}")
}

private fun renderImePreview(outDir: File, lint: StringBuilder) {
    val candidates = listOf(
        "你好", "拟好", "尼豪", "妮好", "你", "尼", "泥", "逆", "昵", "呢",
        "嗯", "腻", "霓", "倪", "溺", "匿", "睨", "钯", "怩", "霓虹",
        "妮", "猊", "铌", "鲵", "麑", "你好吗", "你好的", "拟定", "拟稿", "逆光",
        "匿名", "泥泞", "霓裳", "呢喃", "逆流", "昵称", "溺爱", "腻烦", "倪端", "霓虹灯",
    )

    fun render(
        state: VirtualKeyboardState,
        theme: VrcColorScheme,
        name: String,
        previewText: String,
        fieldId: String = "ime.input",
        preedit: String = "nihao",
        shownCandidates: List<String> = candidates,
        hoveredId: String? = "vk.letter.r2.d",
    ) {
        val rt = UiRuntime(VrcTheme(theme), ImeDemoScreen())
        rt.resize(1280f, 800f)
        val fieldStateKey = when (fieldId) {
            "ime.number" -> "ime.number"
            "ime.password" -> "ime.password"
            "ime.email" -> "ime.email"
            else -> "ime.text"
        }
        rt.state.setText(fieldStateKey, previewText)
        rt.state.setFlag("ime.nativeReady", true)
        rt.state.setFlag("ime.nativeFocus", true)
        rt.state.setFlag("ime.chinese", state.language == moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage.CHINESE)
        rt.state.setText("ime.imeName", "搜狗拼音输入法")
        rt.state.setText("ime.language", state.language.displayName)
        rt.state.setText("ime.layout", state.variant.displayName)
        rt.state.setText("ime.affinity", when (fieldId) {
            "ime.number" -> "数字"
            "ime.password" -> "密码"
            "ime.email" -> "邮箱"
            else -> "文本"
        })
        rt.state.setText("ime.page", when (state.page) {
            VirtualKeyboardPage.LETTERS -> "中英文"
            VirtualKeyboardPage.SYMBOLS -> "符号"
            VirtualKeyboardPage.NUMBER -> "数字"
        })
        rt.state.setFlag("ime.symbolLocked", state.symbolLocked)
        rt.state.setText(
            "ime.symbolCategory",
            moe.lolosia.keelxr.ui.ime.SymbolCategory.entries
                .getOrElse(state.symbolCategory.coerceIn(0, moe.lolosia.keelxr.ui.ime.SymbolCategory.entries.lastIndex)) {
                    moe.lolosia.keelxr.ui.ime.SymbolCategory.COMMON
                }.title,
        )
        rt.state.setFlag("ime.composing", preedit.isNotEmpty())
        rt.state.setText("ime.preedit", preedit)
        rt.state.setNumber("ime.candidateCount", shownCandidates.size.toFloat())
        rt.state.setText(
            "ime.message",
            when (state.page) {
                VirtualKeyboardPage.SYMBOLS -> "Unicode 符号大全：顶部切换分类，锁定时停留符号页，解锁时输入后自动返回。"
                VirtualKeyboardPage.NUMBER -> "数字输入框亲和：直接输入数字、小数或负号，Tab 切换下一个输入框。"
                else -> "已接管系统 IME 焦点；左上角气泡显示预编辑串，右上角单按钮收起/展开整屏候选。"
            },
        )
        rt.invalidate()
        val field = rt.findInteractive(fieldId) ?: error("IME 演示输入框缺失：$fieldId")
        rt.onPointerDown(field.x + field.width - 12f, field.y + field.height / 2f)
        rt.onPointerUp(field.x + field.width - 12f, field.y + field.height / 2f)
        if (preedit.isNotEmpty()) rt.setImeComposition(preedit, preedit.length)
        val base = rt.displayList()
        val image = Java2dRenderer.render(base, 1280, 800)
        val overlay = VirtualKeyboardCompositor.compose(
            width = 1280f,
            height = 800f,
            theme = rt.theme,
            state = state,
            candidates = shownCandidates,
            preedit = preedit,
            chineseMode = state.language == moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage.CHINESE,
            focused = true,
            hasText = previewText.isNotEmpty() || preedit.isNotEmpty(),
            hoveredId = hoveredId,
            pressedId = null,
        )
        Java2dRenderer.composeInto(image, overlay)
        ImageIO.write(image, "png", File(outDir, name))
        val issues = UiLint.check(rt.layoutRoot(), 1280f, 800f, rt.theme)
        lint.appendLine("[ime:$name] ${theme.displayName} 1280x800: ${if (issues.isEmpty()) "OK" else issues.joinToString("; ")}")
    }

    render(
        VirtualKeyboardState(selectedIndex = 0, inputMethodLabel = "搜狗"),
        VrcColorSchemePresets.BlueWhite,
        "ime-keyboard.png",
        "你好，keel-xr",
    )
    render(
        VirtualKeyboardState(candidateExpanded = true, candidatePage = 0, selectedIndex = 2, inputMethodLabel = "搜狗"),
        VrcColorSchemePresets.BlueWhite,
        "ime-keyboard-expanded.png",
        "你好，keel-xr",
        hoveredId = "cand:12",
    )
    render(
        VirtualKeyboardState(
            page = VirtualKeyboardPage.SYMBOLS,
            symbolCategory = 0,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.BlueWhite,
        "ime-keyboard-symbols.png",
        "你好，keel-xr",
        preedit = "",
        shownCandidates = emptyList(),
        hoveredId = "category:0",
    )
    render(
        VirtualKeyboardState(
            page = VirtualKeyboardPage.SYMBOLS,
            symbolCategory = 7,
            symbolLocked = true,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.VrcBlueBlack,
        "ime-keyboard-symbols-dark.png",
        "Hello 123",
        preedit = "",
        shownCandidates = emptyList(),
        hoveredId = "vk.symbol_catalog.other.0",
    )
    render(
        VirtualKeyboardState(
            page = VirtualKeyboardPage.NUMBER,
            language = moe.lolosia.keelxr.ui.ime.VirtualKeyboardLanguage.ENGLISH,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.BlueWhite,
        "ime-keyboard-number.png",
        "3.14",
        fieldId = "ime.number",
        preedit = "",
        shownCandidates = emptyList(),
        hoveredId = "vk.number.7",
    )
    // Android 普通 UI 风格键盘：10 列 QWERTY 与手机底排
    render(
        VirtualKeyboardState(
            variant = VirtualKeyboardVariant.ANDROID,
            selectedIndex = 0,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.BlueWhite,
        "ime-android.png",
        "你好，keel-xr",
        hoveredId = "vk.letter.r2.d",
    )
    render(
        VirtualKeyboardState(
            variant = VirtualKeyboardVariant.ANDROID,
            page = VirtualKeyboardPage.SYMBOLS,
            symbolCategory = 0,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.BlueWhite,
        "ime-android-symbols.png",
        "你好，keel-xr",
        preedit = "",
        shownCandidates = emptyList(),
        hoveredId = "category:0",
    )
    render(
        VirtualKeyboardState(
            variant = VirtualKeyboardVariant.ANDROID,
            selectedIndex = 0,
            inputMethodLabel = "搜狗",
        ),
        VrcColorSchemePresets.VrcBlueBlack,
        "ime-android-dark.png",
        "Hello 123",
        hoveredId = "vk.android.123",
    )
}

private fun renderGizmoPreview(outDir: File) {
    fun renderGizmo(
        title: String,
        theme: VrcColorScheme,
        setup: (moe.lolosia.keelxr.ui.gizmo.GizmoController) -> Unit = {},
    ): Pair<Tile, BufferedImage> {
        val controller = moe.lolosia.keelxr.ui.gizmo.GizmoController(
            initialPose = moe.lolosia.keelxr.ui.window.WindowPose(),
            windowKey = "keel-xr.ui.gallery",
        )
        setup(controller)
        val list = moe.lolosia.keelxr.ui.gizmo.GizmoCompositor.compose(controller, VrcTheme(theme))
        val image = Java2dRenderer.render(list, list.width.toInt(), list.height.toInt())
        val tile = Tile(
            title = title,
            theme = theme,
            width = list.width.toInt(),
            height = list.height.toInt(),
        )
        return tile to image
    }

    val projection = moe.lolosia.keelxr.ui.gizmo.GizmoProjection()
    val size = moe.lolosia.keelxr.ui.gizmo.GizmoMetrics.SURFACE_SIZE_DP
    fun norm(point: moe.lolosia.keelxr.ui.gizmo.GizmoPoint): Pair<Float, Float> =
        (point.x / size) to (point.y / size)

    val gizmoTiles = listOf(
        renderGizmo("坐标轴 · 空闲", VrcColorSchemePresets.BlueWhite),
        renderGizmo("坐标轴 · 悬停 X 轴", VrcColorSchemePresets.BlueWhite) { ctrl ->
            val (nx, ny) = norm(projection.project(0.55f, 0f, 0f))
            ctrl.onPointerMove(nx, ny)
        },
        renderGizmo("坐标轴 · 拖拽 X 轴（吸附 +0.06m）", VrcColorSchemePresets.BlueWhite) { ctrl ->
            val (sx, sy) = norm(projection.project(0.5f, 0f, 0f))
            ctrl.onPointerMove(sx, sy)
            ctrl.onPointerDown(sx, sy, 0L)
            val (tx, ty) = norm(projection.project(0.8f, 0f, 0f))
            ctrl.onPointerMove(tx, ty)
        },
        renderGizmo("坐标轴 · 悬停 Y 旋转环", VrcColorSchemePresets.PurpleWhite) { ctrl ->
            val r = moe.lolosia.keelxr.ui.gizmo.GizmoMetrics.RING_RADIUS_UNITS
            val t = 225f * Math.PI.toFloat() / 180f
            val (nx, ny) = norm(projection.project(r * kotlin.math.cos(t), 0f, r * kotlin.math.sin(t)))
            ctrl.onPointerMove(nx, ny)
        },
        renderGizmo("坐标轴 · 暗色主题", VrcColorSchemePresets.VrcBlueBlack) { ctrl ->
            val origin = projection.project(0f, 0f, 0f)
            val (nx, ny) = norm(origin)
            ctrl.onPointerMove(nx, ny)
        },
    )
    writeSheet(File(outDir, "gizmo-states.png"), gizmoTiles, maxRowWidth = 2400)
    ImageIO.write(gizmoTiles[2].second, "png", File(outDir, "gizmo.png"))
}

private fun renderWheelPreview(outDir: File) {
    fun renderWheel(
        title: String,
        theme: VrcColorScheme,
        hoverSector: moe.lolosia.keelxr.api.WheelSector? = null,
        hoverPluginSlot: Boolean = false,
        submenuChildSector: moe.lolosia.keelxr.api.WheelSector? = null,
    ): Pair<Tile, BufferedImage> {
        val manager = moe.lolosia.keelxr.ui.wheel.WheelManager(VrcTheme(theme))
        manager.updateDeclaration(
            moe.lolosia.keelxr.api.WheelDeclaration(
                pluginId = "keel-plugin-xr-ui",
                slots = listOf(
                    moe.lolosia.keelxr.api.WheelSlot(
                        id = "keel-plugin-xr-ui.mute",
                        pluginId = "keel-plugin-xr-ui",
                        title = "静音",
                        sector = moe.lolosia.keelxr.api.WheelSector.LEFT,
                        iconId = "speaker",
                        action = "demo.toggleMute",
                    ),
                    moe.lolosia.keelxr.api.WheelSlot(
                        id = "keel-plugin-xr-ui.more",
                        pluginId = "keel-plugin-xr-ui",
                        title = "更多",
                        sector = moe.lolosia.keelxr.api.WheelSector.UP,
                        iconId = "reset",
                        children = listOf(
                            moe.lolosia.keelxr.api.WheelSlot(
                                id = "keel-plugin-xr-ui.more.reset",
                                title = "重置视图",
                                sector = moe.lolosia.keelxr.api.WheelSector.LEFT,
                                iconId = "reset",
                                action = "demo.resetView",
                            ),
                            moe.lolosia.keelxr.api.WheelSlot(
                                id = "keel-plugin-xr-ui.more.shot",
                                title = "截图",
                                sector = moe.lolosia.keelxr.api.WheelSector.UP,
                                iconId = "default",
                                action = "demo.screenshot",
                            ),
                        ),
                    ),
                    moe.lolosia.keelxr.api.WheelSlot(
                        id = "keel-plugin-xr-ui.mic",
                        pluginId = "keel-plugin-xr-ui",
                        title = "麦克风",
                        sector = moe.lolosia.keelxr.api.WheelSector.DOWN,
                        iconId = "mic",
                        action = "demo.toggleMic",
                        enabled = false,
                    ),
                ),
            ),
        )
        manager.open(0L)
        fun moveTo(slot: moe.lolosia.keelxr.api.WheelSlot, time: Long) {
            val nx = moe.lolosia.keelxr.ui.wheel.WheelGeometry.slotCenterX(slot) /
                moe.lolosia.keelxr.ui.wheel.WheelDefaults.SURFACE_WIDTH_DP
            val ny = moe.lolosia.keelxr.ui.wheel.WheelGeometry.slotCenterY(slot) /
                moe.lolosia.keelxr.ui.wheel.WheelDefaults.SURFACE_HEIGHT_DP
            manager.onPointerMove(nx, ny, time)
        }
        if (submenuChildSector != null) {
            val parent = manager.resolvedSlots().first { it.children.isNotEmpty() }
            moveTo(parent, 5L)
            manager.confirm(6L)
            manager.currentSlots().firstOrNull { it.sector == submenuChildSector }?.let { moveTo(it, 12L) }
        } else if (hoverSector != null) {
            val slots = manager.resolvedSlots()
            val target = slots.firstOrNull {
                (hoverPluginSlot && it.pluginId != moe.lolosia.keelxr.ui.wheel.WheelDefaults.SYSTEM_PLUGIN_ID) ||
                    (!hoverPluginSlot && it.id == moe.lolosia.keelxr.ui.wheel.WheelDefaults.OPERATE_SLOT_ID)
            } ?: slots.firstOrNull { it.sector == hoverSector }
            if (target != null) {
                val nx = moe.lolosia.keelxr.ui.wheel.WheelGeometry.slotCenterX(target) /
                    moe.lolosia.keelxr.ui.wheel.WheelDefaults.SURFACE_WIDTH_DP
                val ny = moe.lolosia.keelxr.ui.wheel.WheelGeometry.slotCenterY(target) /
                    moe.lolosia.keelxr.ui.wheel.WheelDefaults.SURFACE_HEIGHT_DP
                manager.onPointerMove(nx, ny, 10L)
            }
        }
        val list = manager.renderList(10L)
            ?: error("wheel preview should render when opened and not EXTERNAL")
        val image = Java2dRenderer.render(list, list.width.toInt(), list.height.toInt())
        val tile = Tile(
            title = title,
            theme = theme,
            width = list.width.toInt(),
            height = list.height.toInt(),
        )
        return tile to image
    }

    val wheelTiles = listOf(
        renderWheel("轮盘 · 空闲", VrcColorSchemePresets.BlueWhite),
        renderWheel(
            "轮盘 · 悬停右扇区操作模式",
            VrcColorSchemePresets.BlueWhite,
            hoverSector = moe.lolosia.keelxr.api.WheelSector.RIGHT,
        ),
        renderWheel(
            "轮盘 · 悬停左扇区插件槽位",
            VrcColorSchemePresets.PurpleWhite,
            hoverSector = moe.lolosia.keelxr.api.WheelSector.LEFT,
            hoverPluginSlot = true,
        ),
        renderWheel(
            "轮盘 · 暗色主题",
            VrcColorSchemePresets.VrcBlueBlack,
            hoverSector = moe.lolosia.keelxr.api.WheelSector.UP,
            hoverPluginSlot = true,
        ),
        renderWheel(
            "轮盘 · 二级子菜单",
            VrcColorSchemePresets.BlueWhite,
            submenuChildSector = moe.lolosia.keelxr.api.WheelSector.LEFT,
        ),
    )
    writeSheet(File(outDir, "wheel-states.png"), wheelTiles, maxRowWidth = 2200)
    ImageIO.write(wheelTiles[1].second, "png", File(outDir, "wheel-open.png"))
    ImageIO.write(wheelTiles[4].second, "png", File(outDir, "wheel-submenu.png"))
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
        settingsOpen: Boolean = false,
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
        if (operate && settingsOpen) entry.settingsOpen = true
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
    val settingsTiles = listOf(
        renderWindow("设置对话框 · 浅色", VrcColorSchemePresets.BlueWhite, operate = true, active = true, settingsOpen = true),
        renderWindow("设置对话框 · 暗色", VrcColorSchemePresets.VrcBlueBlack, operate = true, active = true, settingsOpen = true),
    )
    writeSheet(File(outDir, "window-states.png"), windowTiles, maxRowWidth = 2700)
    writeSheet(File(outDir, "window-settings.png"), settingsTiles, maxRowWidth = 1400)
    ImageIO.write(windowTiles[0].second, "png", File(outDir, "window-operate.png"))
    ImageIO.write(windowTiles[4].second, "png", File(outDir, "window-readonly.png"))
    ImageIO.write(settingsTiles[0].second, "png", File(outDir, "window-settings-open.png"))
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
