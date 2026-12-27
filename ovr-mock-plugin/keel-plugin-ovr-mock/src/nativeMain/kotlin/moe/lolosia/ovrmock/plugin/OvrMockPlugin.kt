package moe.lolosia.ovrmock.plugin

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.messaging.Message
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite

/**
 * 开发调试用模拟器插件：把内嵌的 mock `openvr_api.dll` 物化到稳定数据目录，
 * 供 vrc-panel 在 `runtimeMode=desktop` 时加载。仅通过 runPlugin 加载，不进入单 exe。
 */
@KeelPluginMain
class OvrMockPlugin : Plugin {

    private var context: PluginContext? = null
    private var dllPath = ""

    override fun onLoad(context: PluginContext) {
        this.context = context
    }

    override fun onEnable() {
        val ctx = context ?: return
        val nativeDir = ctx.materialize("native")
        val source = "$nativeDir\\openvr_api.dll"
        val target = "${ctx.dataDir}\\openvr_api.dll"
        val bytes = readBytes(source)
        if (bytes == null || bytes.isEmpty()) {
            Log.warn("读取 mock openvr_api.dll 失败：$source")
            return
        }
        if (!writeBytes(target, bytes)) {
            Log.warn("写入 mock openvr_api.dll 失败：$target")
            return
        }
        dllPath = target
        Log.info("OVR Mock 已启用：$target（vrc-panel 设置 runtimeMode=desktop 调试）")
    }

    override fun onDisable() {
        Log.info("OVR Mock 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel != "ovr-mock/openvr-dll") return null
        return dllPath.encodeToByteArray()
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readBytes(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            val chunks = mutableListOf<ByteArray>()
            var total = 0
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = buffer.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1uL, buffer.size.toULong(), file).toInt()
                }
                if (read <= 0) break
                chunks += buffer.copyOf(read)
                total += read
                if (total > 16 * 1024 * 1024) return null
            }
            val result = ByteArray(total)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
            return result
        } finally {
            fclose(file)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun writeBytes(path: String, bytes: ByteArray): Boolean {
        val file = fopen(path, "wb") ?: return false
        try {
            val written = bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1uL, bytes.size.toULong(), file).toInt()
            }
            return written == bytes.size
        } finally {
            fclose(file)
        }
    }
}
