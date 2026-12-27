package moe.lolosia.keelxr.ui

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import moe.lolosia.keel.image.ImageCodec
import moe.lolosia.keel.image.ImageData
import moe.lolosia.keel.image.ImageFormat
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.DrawCommand
import moe.lolosia.keelxr.ui.runtime.ImageFit
import moe.lolosia.keelxr.ui.runtime.LayoutBox
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiNode
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiImageSource
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme

class UiImageTest {

    private class LambdaScreen(private val content: (UiScope, UiRuntime) -> Unit) : UiScreen {
        override fun build(ui: UiScope, runtime: UiRuntime) = content(ui, runtime)
    }

    private fun runtime(width: Float, height: Float, content: (UiScope, UiRuntime) -> Unit): UiRuntime =
        UiRuntime(VrcTheme(VrcColorSchemePresets.BlueWhite), LambdaScreen(content)).apply {
            resize(width, height)
        }

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val pixels = ByteArray(width * height * 4)
        for (i in 0 until width * height) {
            pixels[i * 4] = (i * 37 % 256).toByte()
            pixels[i * 4 + 1] = (i * 73 % 256).toByte()
            pixels[i * 4 + 2] = 200.toByte()
            pixels[i * 4 + 3] = 255.toByte()
        }
        return ImageCodec.encode(ImageData(width, height, pixels, ImageFormat.PNG), ImageFormat.PNG)
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun base64Of(bytes: ByteArray): String = Base64.Default.encode(bytes)

    private fun findBox(root: LayoutBox, key: String): LayoutBox? {
        if (root.node.key == key) return root
        for (child in root.children) findBox(child, key)?.let { return it }
        return null
    }

    @Test
    fun base64ImageDecodesToResourceAndRoundTripsCodec() {
        val png = pngBytes(4, 2)
        val rt = runtime(320f, 240f) { ui, _ ->
            ui.imageBase64(
                base64 = base64Of(png),
                modifier = Modifier().width(64f).height(40f),
                contentScale = ImageFit.Contain,
                cornerRadius = 8f,
                opacity = 0.8f,
                key = "img.demo",
            )
        }
        val list = rt.displayList()
        val command = list.commands.filterIsInstance<DrawCommand.Image>().single()
        assertEquals("img.demo", findBox(rt.layoutRoot(), "img.demo")?.node?.key)
        assertEquals(0f, command.x)
        assertEquals(0f, command.y)
        assertEquals(64f, command.width)
        assertEquals(40f, command.height)
        assertEquals(ImageFit.Contain, command.fit)
        assertEquals(8f, command.cornerRadius)
        assertEquals(0.8f, command.opacity)
        val resource = assertNotNull(list.images[command.imageId])
        assertEquals(4, resource.width)
        assertEquals(2, resource.height)
        assertEquals(4 * 2 * 4, resource.pixels.size)
        assertEquals(list, DisplayListCodec.decode(DisplayListCodec.encode(list)))
    }

    @Test
    fun dataUriAndBytesSourcesShareDecodePath() {
        val png = pngBytes(3, 3)
        val rt = runtime(200f, 200f) { ui, _ ->
            ui.imageDataUri(
                uri = "data:image/png;base64," + base64Of(png),
                modifier = Modifier().width(32f).height(32f),
                key = "img.uri",
            )
            ui.imageBytes(
                bytes = png,
                modifier = Modifier().width(32f).height(32f),
                key = "img.bytes",
            )
        }
        val list = rt.displayList()
        val images = list.commands.filterIsInstance<DrawCommand.Image>()
        assertEquals(2, images.size)
        // 同一内容按来源内容哈希得到相同 id，资源表只保留一份
        assertEquals(images[0].imageId, images[1].imageId)
        assertEquals(1, list.images.size)
    }

    @Test
    fun invalidImageFallsBackToPlaceholder() {
        val rt = runtime(160f, 120f) { ui, _ ->
            ui.imageBase64(
                base64 = "not-a-valid-image",
                modifier = Modifier().width(64f).height(64f),
                placeholderIcon = "image",
                key = "img.bad",
            )
        }
        val list = rt.displayList()
        assertTrue(list.commands.none { it is DrawCommand.Image })
        assertTrue(list.images.isEmpty())
        assertTrue(list.commands.any { it is DrawCommand.RoundRect })
        assertTrue(list.commands.any { it is DrawCommand.Line || it is DrawCommand.Circle })
    }

    @Test
    fun imageLayoutUsesExplicitSizeAndIntrinsicAspectRatio() {
        val png = pngBytes(40, 20)
        val base64 = base64Of(png)
        val rt = runtime(400f, 300f) { ui, _ ->
            ui.column(modifier = Modifier().fillMaxWidth(), key = "img.column") {
                ui.imageBase64(base64, modifier = Modifier().width(120f), key = "img.width")
                ui.imageBase64(base64, key = "img.intrinsic")
            }
        }
        val root = rt.layoutRoot()
        val fromWidth = assertNotNull(findBox(root, "img.width"))
        assertEquals(120f, fromWidth.width)
        assertEquals(60f, fromWidth.height)
        val intrinsic = assertNotNull(findBox(root, "img.intrinsic"))
        assertEquals(40f, intrinsic.width)
        assertEquals(20f, intrinsic.height)
    }

    @Test
    fun imageNodeWorksWithClickableModifier() {
        val rt = runtime(200f, 200f) { ui, rt ->
            ui.imageBytes(
                bytes = byteArrayOf(),
                modifier = Modifier()
                    .width(64f)
                    .height(64f)
                    .clickable("img.clickable") { rt.state.setFlag("img.clicked", true) },
                key = "img.clickable",
            )
        }
        val target = assertNotNull(rt.findInteractive("img.clickable"))
        val cx = target.x + target.width / 2f
        val cy = target.y + target.height / 2f
        rt.onPointerMove(cx, cy)
        rt.onPointerDown(cx, cy)
        rt.onPointerUp(cx, cy)
        assertTrue(rt.state.flag("img.clicked", false))
        assertTrue(rt.layoutRoot().node is UiNode.Image)
    }
}
