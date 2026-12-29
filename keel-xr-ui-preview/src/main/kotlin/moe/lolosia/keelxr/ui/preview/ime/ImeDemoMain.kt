package moe.lolosia.keelxr.ui.preview.ime

import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.Timer

fun main() {
    moe.lolosia.keelxr.ui.preview.Java2dRenderer.installTextMeasurement()
    val dllPath = System.getProperty("keel.ime.native").orEmpty()
    val loaded = ImeHostNative.load(dllPath)
    if (!loaded) {
        System.err.println("加载 IME 宿主失败：${ImeHostNative.lastError}")
    }

    val androidStyle = (System.getenv("KEEL_XR_IME_VARIANT") ?: "").equals("android", ignoreCase = true)
    val variant = if (androidStyle) {
        moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant.ANDROID
    } else {
        moe.lolosia.keelxr.ui.ime.VirtualKeyboardVariant.TRADITIONAL
    }
    SwingUtilities.invokeLater {
        val frame = JFrame(if (androidStyle) "Keel XR · Android 风格普通 UI 键盘" else "Keel XR · IME 与虚拟键盘演示")
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        val controller = ImeDemoController(
            keyboardVariant = variant,
            onExit = { frame.dispatchEvent(WindowEvent(frame, WindowEvent.WINDOW_CLOSING)) },
        )
        val panel = ImeDemoPanel(controller)
        frame.contentPane = panel
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isResizable = false
        frame.isAlwaysOnTop = true
        if (loaded) {
            // 系统键盘焦点由隐藏宿主窗口持有；演示窗口不可聚焦，鼠标仍作为指针点击它
            frame.setFocusableWindowState(false)
        } else {
            panel.isFocusable = true
            panel.addKeyListener(object : KeyAdapter() {
                override fun keyTyped(e: KeyEvent) {
                    val ch = e.keyChar
                    if (ch.code >= 32 && ch != '\u007f') {
                        controller.onFallbackKeyChar(ch.code)
                        panel.repaint()
                    }
                }

                override fun keyPressed(e: KeyEvent) {
                    when (e.keyCode) {
                        KeyEvent.VK_BACK_SPACE -> controller.onFallbackBackspace()
                        KeyEvent.VK_ENTER -> controller.onFallbackEnter()
                        KeyEvent.VK_ESCAPE -> controller.onFallbackEscape()
                        else -> return
                    }
                    panel.repaint()
                }
            })
        }

        val timer = Timer(10) {
            controller.pollNativeEvents()
            if (controller.needsRedraw()) panel.repaint()
        }
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                timer.stop()
                controller.shutdown()
                frame.dispose()
            }
        })
        frame.isVisible = true
        controller.startNativeSession()
        if (!loaded) panel.requestFocusInWindow()
        timer.start()
    }
}
