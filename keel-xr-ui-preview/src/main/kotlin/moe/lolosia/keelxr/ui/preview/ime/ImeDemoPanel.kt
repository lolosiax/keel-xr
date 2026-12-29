package moe.lolosia.keelxr.ui.preview.ime

import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JPanel

/** 演示画布：把逻辑 1280×800 的 DisplayList 渲染结果等比/整数缩放到面板，并把鼠标坐标映射为逻辑指针坐标。 */
internal class ImeDemoPanel(private val controller: ImeDemoController) : JPanel() {
    init {
        preferredSize = Dimension(ImeDemoController.DEFAULT_WIDTH, ImeDemoController.DEFAULT_HEIGHT)
        background = Color(0xF3, 0xF7, 0xFF)
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                controller.onPointerMove(logicalX(e.x), logicalY(e.y))
                repaint()
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1) return
                controller.onPointerDown(logicalX(e.x), logicalY(e.y))
                repaint()
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1) return
                controller.onPointerUp(logicalX(e.x), logicalY(e.y))
                repaint()
            }

            override fun mouseExited(e: MouseEvent) {
                controller.onPointerMove(-1f, -1f)
                repaint()
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun logicalX(px: Int): Float =
        px * ImeDemoController.DEFAULT_WIDTH.toFloat() / width.coerceAtLeast(1)

    private fun logicalY(py: Int): Float =
        py * ImeDemoController.DEFAULT_HEIGHT.toFloat() / height.coerceAtLeast(1)

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val image = controller.currentFrame()
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g2.drawImage(image, 0, 0, width, height, null)
        } finally {
            g2.dispose()
        }
    }
}
