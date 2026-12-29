package moe.lolosia.keelxr.plugin

import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_BLUR
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_CLOSE
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_FILE_DROP
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_FOCUS
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_BACKSPACE
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_CHAR
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_DELETE
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_DOWN
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_END
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_ENTER
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_ESC
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_HOME
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_LEFT
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_RIGHT
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_KEY_UP
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_POINTER_DOWN
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_POINTER_MOVE
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_POINTER_UP
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_RESIZE
import keelxrdesktop.KEEL_XR_DESKTOP_EVENT_WHEEL
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.annotation.PublicApi
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.DesktopInputEvent
import moe.lolosia.keelxr.api.DesktopInputType
import moe.lolosia.keelxr.api.DesktopPageDeclaration
import moe.lolosia.keelxr.api.DesktopPageEvent
import moe.lolosia.keelxr.api.DesktopPageEventType
import moe.lolosia.keelxr.api.WindowFramePayload
import moe.lolosia.keelxr.ui.graphics.DisplayList
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import platform.posix.getenv

/**
 * 桌面主面板宿主插件：加载 keel_xr_desktop.dll，负责页面注册/导航、内容帧缓存与合成、
 * 输入事件转发、剪贴板与外部链接转发。所有状态变更经 [commands] 排进事件循环串行执行。
 */
@KeelPluginMain
class KeelXrDesktopPlugin : Plugin {

    private class PageState(
        var declaration: DesktopPageDeclaration,
        val owner: String,
    ) {
        var content: DisplayList? = null
        var hasFrame: Boolean = false
        var frameRevision: Int = 0
        var acceptedFrameCount: Int = 0
    }

    private sealed class HostCommand {
        class RegisterPage(val declaration: DesktopPageDeclaration, val reply: CompletableDeferred<String>) : HostCommand()
        class UnregisterPage(val key: String, val reply: CompletableDeferred<String>) : HostCommand()
        class SelectPage(val key: String, val reply: CompletableDeferred<String>) : HostCommand()
        class ClipboardGet(val reply: CompletableDeferred<String>) : HostCommand()
        class ClipboardSet(val text: String, val reply: CompletableDeferred<String>) : HostCommand()
        class OpenUrl(val url: String, val reply: CompletableDeferred<String>) : HostCommand()
        class SubmitFrame(val source: String, val payload: WindowFramePayload) : HostCommand()
    }

    private var context: PluginContext? = null
    private var api: KeelDesktopApi? = null
    private var job: Job? = null
    private val commands: Channel<HostCommand> = Channel(Channel.UNLIMITED)
    private val pages: MutableMap<String, PageState> = linkedMapOf()
    private var selectedKey: String? = null
    private var windowWidthDp: Float = 1280f
    private var windowHeightDp: Float = 800f
    private var composedRevision: Int = 0
    private var dirty: Boolean = false
    private var closeLogged: Boolean = false
    private var theme: VrcTheme = VrcTheme()

    override fun onLoad(context: PluginContext) {
        this.context = context
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_FRAME) {
            val payload = DesktopHostProtocol.decodeDesktopFrame(message.payload)
            if (payload != null) {
                commands.trySend(HostCommand.SubmitFrame(message.source, payload))
                return ByteArray(0)
            }
            Log.warn("桌面页面内容帧解码失败（source=${message.source}）")
            return null
        }
        return null
    }

    // ---- 宿主桥接 @PublicApi：供外部插件注册页面、读写剪贴板与打开外部链接 ----

    /** 注册（或同拥有者更新）桌面页面；返回空串表示成功。 */
    @PublicApi
    suspend fun registerDesktopPage(declaration: DesktopPageDeclaration): String =
        submitHostCommand { HostCommand.RegisterPage(declaration, it) }

    /** 注销桌面页面。 */
    @PublicApi
    suspend fun unregisterDesktopPage(key: String): String =
        submitHostCommand { HostCommand.UnregisterPage(key, it) }

    /** 切换当前选中的桌面页面。 */
    @PublicApi
    suspend fun selectDesktopPage(key: String): String =
        submitHostCommand { HostCommand.SelectPage(key, it) }

    /** 读取系统剪贴板 UTF-8 文本；失败或为空返回空串（详细错误见宿主日志/原生 last_error）。 */
    @PublicApi
    suspend fun desktopClipboardGet(): String =
        submitHostCommand { HostCommand.ClipboardGet(it) }

    /** 写入系统剪贴板 UTF-8 文本；空串成功。 */
    @PublicApi
    suspend fun desktopClipboardSet(text: String): String =
        submitHostCommand { HostCommand.ClipboardSet(text, it) }

    /** 用系统默认浏览器打开外部链接（仅 http/https）；空串成功。 */
    @PublicApi
    suspend fun desktopOpenUrl(url: String): String =
        submitHostCommand { HostCommand.OpenUrl(url, it) }

    private suspend fun submitHostCommand(build: (CompletableDeferred<String>) -> HostCommand): String {
        if (api == null) return "宿主未启动"
        val reply = CompletableDeferred<String>()
        if (!commands.trySend(build(reply)).isSuccess) return "宿主繁忙"
        return withTimeoutOrNull(3000L) { reply.await() } ?: "宿主无响应"
    }

    override fun onEnable() {
        val ctx = context ?: return
        if (api != null) return
        val nativeDir = runCatching { ctx.materialize("native") }
            .onFailure { Log.warn("物化原生资源失败：${it.message}") }
            .getOrNull() ?: return
        val dllPath = "$nativeDir\\keel_xr_desktop.dll"
        val loaded = KeelDesktopApi.load(dllPath)
        if (loaded == null) {
            Log.warn("加载 keel_xr_desktop.dll 失败：$dllPath")
            return
        }
        if (!envFlag("KEEL_XR_DESKTOP", default = true)) {
            Log.info("桌面窗口自动启动已关闭（KEEL_XR_DESKTOP=0）")
            loaded.close()
            return
        }
        val widthDp = envInt("KEEL_XR_DESKTOP_WIDTH", 1280).coerceIn(480, 7680)
        val heightDp = envInt("KEEL_XR_DESKTOP_HEIGHT", 800).coerceIn(360, 4320)
        val title = envString("KEEL_XR_DESKTOP_TITLE", "Keel")
        val rc = loaded.start(widthDp, heightDp, title)
        if (rc != 0) {
            Log.warn("启动桌面窗口失败：$rc（${loaded.lastError()}）")
            loaded.close()
            return
        }
        val size = loaded.getSize()
        if (size != null) {
            windowWidthDp = size.first.coerceAtLeast(1f)
            windowHeightDp = size.second.coerceAtLeast(1f)
        } else {
            windowWidthDp = widthDp.toFloat()
            windowHeightDp = heightDp.toFloat()
        }
        theme = VrcTheme(VrcColorSchemePresets.byId(envString("KEEL_XR_THEME", "")) ?: VrcColorSchemePresets.default)
        pages.clear()
        selectedKey = null
        composedRevision = 0
        dirty = true
        closeLogged = false
        api = loaded
        job = ctx.scope.launch(ctx.dispatchers.io) { pump(loaded) }
        Log.info("Keel XR 桌面宿主已启动（窗口=${windowWidthDp.toInt()}x${windowHeightDp.toInt()}dp）")
    }

    override fun onDisable() {
        val loaded = api ?: return
        api = null
        val runningJob = job
        job = null
        runBlocking { runningJob?.cancelAndJoin() }
        while (true) {
            val cmd = commands.tryReceive().getOrNull() ?: break
            when (cmd) {
                is HostCommand.RegisterPage -> cmd.reply.complete("宿主已停止")
                is HostCommand.UnregisterPage -> cmd.reply.complete("宿主已停止")
                is HostCommand.SelectPage -> cmd.reply.complete("宿主已停止")
                is HostCommand.ClipboardGet -> cmd.reply.complete("")
                is HostCommand.ClipboardSet -> cmd.reply.complete("宿主已停止")
                is HostCommand.OpenUrl -> cmd.reply.complete("宿主已停止")
                is HostCommand.SubmitFrame -> Unit
            }
        }
        runCatching { loaded.stop() }.onFailure { Log.warn("停止桌面窗口失败：${it.message}") }
        loaded.close()
        pages.clear()
        selectedKey = null
        Log.info("Keel XR 桌面宿主已停止")
    }

    private suspend fun pump(api: KeelDesktopApi) {
        try {
            while (currentCoroutineContext().isActive) {
                while (true) {
                    val event = api.pollEvent() ?: break
                    handleNativeEvent(api, event)
                }
                drainCommands(api)
                if (dirty) composeAndSubmit(api)
                delay(16L)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.warn("桌面事件循环异常：${t.message}")
        }
    }

    private fun handleNativeEvent(api: KeelDesktopApi, event: KeelDesktopApi.Event) {
        when (event.type) {
            KEEL_XR_DESKTOP_EVENT_RESIZE -> {
                windowWidthDp = event.widthDp.coerceAtLeast(1f)
                windowHeightDp = event.heightDp.coerceAtLeast(1f)
                dirty = true
                selectedPage()?.let { page ->
                    sendInput(
                        page,
                        DesktopInputEvent(
                            pageKey = page.declaration.key,
                            type = DesktopInputType.RESIZE,
                            widthDp = contentWidthDp(),
                            heightDp = contentHeightDp(),
                        ),
                    )
                }
            }
            KEEL_XR_DESKTOP_EVENT_POINTER_MOVE -> {
                val point = contentPoint(event.x, event.y) ?: return
                val page = selectedPage() ?: return
                sendInput(
                    page,
                    DesktopInputEvent(
                        pageKey = page.declaration.key,
                        type = DesktopInputType.POINTER_MOVE,
                        x = point.first,
                        y = point.second,
                        button = event.button,
                        widthDp = contentWidthDp(),
                        heightDp = contentHeightDp(),
                    ),
                )
            }
            KEEL_XR_DESKTOP_EVENT_POINTER_DOWN -> {
                val px = event.x * windowWidthDp
                val py = event.y * windowHeightDp
                if (px < DesktopShellCompositor.SIDEBAR_WIDTH_DP) {
                    val sorted = sortedPages()
                    val index = DesktopShellCompositor.hitNavIndex(
                        px,
                        py,
                        windowWidthDp,
                        windowHeightDp,
                        sorted.size,
                    )
                    if (index in sorted.indices) switchPage(sorted[index].declaration.key)
                    return
                }
                val point = contentPoint(event.x, event.y) ?: return
                val page = selectedPage() ?: return
                sendInput(
                    page,
                    DesktopInputEvent(
                        pageKey = page.declaration.key,
                        type = DesktopInputType.POINTER_DOWN,
                        x = point.first,
                        y = point.second,
                        button = event.button,
                        widthDp = contentWidthDp(),
                        heightDp = contentHeightDp(),
                    ),
                )
            }
            KEEL_XR_DESKTOP_EVENT_POINTER_UP -> {
                val point = contentPoint(event.x, event.y) ?: return
                val page = selectedPage() ?: return
                sendInput(
                    page,
                    DesktopInputEvent(
                        pageKey = page.declaration.key,
                        type = DesktopInputType.POINTER_UP,
                        x = point.first,
                        y = point.second,
                        button = event.button,
                        widthDp = contentWidthDp(),
                        heightDp = contentHeightDp(),
                    ),
                )
            }
            KEEL_XR_DESKTOP_EVENT_WHEEL -> {
                val point = contentPoint(event.x, event.y) ?: return
                val page = selectedPage() ?: return
                sendInput(
                    page,
                    DesktopInputEvent(
                        pageKey = page.declaration.key,
                        type = DesktopInputType.WHEEL,
                        x = point.first,
                        y = point.second,
                        wheelDelta = event.wheel,
                        widthDp = contentWidthDp(),
                        heightDp = contentHeightDp(),
                    ),
                )
            }
            KEEL_XR_DESKTOP_EVENT_KEY_CHAR -> forwardKey(DesktopInputType.KEY_CHAR, event.codepoint)
            KEEL_XR_DESKTOP_EVENT_KEY_BACKSPACE -> forwardKey(DesktopInputType.KEY_BACKSPACE)
            KEEL_XR_DESKTOP_EVENT_KEY_ENTER -> forwardKey(DesktopInputType.KEY_ENTER)
            KEEL_XR_DESKTOP_EVENT_KEY_ESC -> forwardKey(DesktopInputType.KEY_ESCAPE)
            KEEL_XR_DESKTOP_EVENT_KEY_DELETE -> forwardKey(DesktopInputType.KEY_DELETE)
            KEEL_XR_DESKTOP_EVENT_KEY_LEFT -> forwardKey(DesktopInputType.KEY_LEFT)
            KEEL_XR_DESKTOP_EVENT_KEY_RIGHT -> forwardKey(DesktopInputType.KEY_RIGHT)
            KEEL_XR_DESKTOP_EVENT_KEY_UP -> forwardKey(DesktopInputType.KEY_UP)
            KEEL_XR_DESKTOP_EVENT_KEY_DOWN -> forwardKey(DesktopInputType.KEY_DOWN)
            KEEL_XR_DESKTOP_EVENT_KEY_HOME -> forwardKey(DesktopInputType.KEY_HOME)
            KEEL_XR_DESKTOP_EVENT_KEY_END -> forwardKey(DesktopInputType.KEY_END)
            KEEL_XR_DESKTOP_EVENT_FILE_DROP -> {
                val page = selectedPage() ?: return
                sendInput(
                    page,
                    DesktopInputEvent(
                        pageKey = page.declaration.key,
                        type = DesktopInputType.FILE_DROP,
                        files = event.files,
                        widthDp = contentWidthDp(),
                        heightDp = contentHeightDp(),
                    ),
                )
            }
            KEEL_XR_DESKTOP_EVENT_FOCUS -> forwardKey(DesktopInputType.FOCUS)
            KEEL_XR_DESKTOP_EVENT_BLUR -> forwardKey(DesktopInputType.BLUR)
            KEEL_XR_DESKTOP_EVENT_CLOSE -> {
                val page = selectedPage()
                if (page != null) sendPageEvent(page, DesktopPageEventType.CLOSED)
                api.hide()
                if (!closeLogged) {
                    closeLogged = true
                    Log.info("桌面窗口已关闭（隐藏窗口并保留页面状态）")
                }
            }
        }
    }

    private fun forwardKey(type: DesktopInputType, codepoint: Int = 0) {
        val page = selectedPage() ?: return
        sendInput(
            page,
            DesktopInputEvent(
                pageKey = page.declaration.key,
                type = type,
                codepoint = codepoint,
                widthDp = contentWidthDp(),
                heightDp = contentHeightDp(),
            ),
        )
    }

    private fun drainCommands(api: KeelDesktopApi) {
        while (true) {
            val cmd = commands.tryReceive().getOrNull() ?: break
            when (cmd) {
                is HostCommand.RegisterPage -> cmd.reply.complete(handleRegisterPage(cmd.declaration))
                is HostCommand.UnregisterPage -> cmd.reply.complete(handleUnregisterPage(cmd.key))
                is HostCommand.SelectPage -> cmd.reply.complete(handleSelectPage(cmd.key))
                is HostCommand.ClipboardGet -> {
                    val text = api.clipboardGet()
                    if (text == null) Log.warn("读取剪贴板失败：${api.lastError()}")
                    cmd.reply.complete(text.orEmpty())
                }
                is HostCommand.ClipboardSet -> {
                    val rc = api.clipboardSet(cmd.text)
                    cmd.reply.complete(if (rc == 0) "" else "写入剪贴板失败：${api.lastError()}")
                }
                is HostCommand.OpenUrl -> {
                    val rc = api.openUrl(cmd.url)
                    cmd.reply.complete(if (rc == 0) "" else "打开链接失败：${api.lastError()}")
                }
                is HostCommand.SubmitFrame -> handleSubmitFrame(cmd.source, cmd.payload)
            }
        }
    }

    private fun handleRegisterPage(declaration: DesktopPageDeclaration): String {
        val key = declaration.key.trim()
        when {
            key.isEmpty() -> return "页面 key 不能为空"
            declaration.ownerPluginId.isBlank() -> return "页面需填写 ownerPluginId"
            declaration.ownerPluginId == DesktopHostProtocol.HOST_PLUGIN_ID -> return "页面 ownerPluginId 不能是宿主自身"
        }
        val normalized = declaration.copy(key = key)
        val existing = pages[key]
        if (existing != null && existing.owner != normalized.ownerPluginId) {
            return "页面已存在：$key"
        }
        if (existing != null) {
            existing.declaration = normalized
        } else {
            pages[key] = PageState(normalized, normalized.ownerPluginId)
        }
        if (selectedKey == null || pages[selectedKey] == null) {
            switchPage(sortedPages().firstOrNull()?.declaration?.key)
        } else {
            dirty = true
        }
        return ""
    }

    private fun handleUnregisterPage(rawKey: String): String {
        val key = rawKey.trim()
        val removed = pages.remove(key) ?: return "未找到页面：$key"
        if (selectedKey == key) {
            selectedKey = null
            val next = sortedPages().firstOrNull()?.declaration?.key
            if (next != null) switchPage(next) else dirty = true
        } else {
            dirty = true
        }
        Log.info("桌面页面已注销 key=${removed.declaration.key} owner=${removed.owner}")
        return ""
    }

    private fun handleSelectPage(rawKey: String): String {
        val key = rawKey.trim()
        if (key.isEmpty() || pages[key] == null) return "未找到页面：$key"
        switchPage(key)
        return ""
    }

    private fun switchPage(newKey: String?) {
        if (newKey == selectedKey) return
        val previous = selectedPage()
        selectedKey = newKey
        if (previous != null) sendPageEvent(previous, DesktopPageEventType.HIDDEN)
        val next = selectedPage()
        if (next != null) {
            sendInput(
                next,
                DesktopInputEvent(
                    pageKey = next.declaration.key,
                    type = DesktopInputType.RESIZE,
                    widthDp = contentWidthDp(),
                    heightDp = contentHeightDp(),
                ),
            )
            sendPageEvent(next, DesktopPageEventType.SELECTED)
        }
        dirty = true
    }

    private fun handleSubmitFrame(source: String, payload: WindowFramePayload) {
        val page = pages[payload.key]
        if (page == null || page.owner != source) {
            Log.warn("忽略未授权/未知桌面页面内容帧 key=${payload.key} source=$source")
            return
        }
        if (page.hasFrame && payload.revision < page.frameRevision) return
        val decoded = DisplayListCodec.decode(payload.displayList)
        if (decoded == null) {
            Log.warn("桌面页面内容帧 KXDL 解码失败 key=${payload.key} bytes=${payload.displayList.size}")
            return
        }
        page.content = decoded
        page.frameRevision = payload.revision
        page.hasFrame = true
        page.acceptedFrameCount += 1
        if (payload.key == selectedKey) dirty = true
    }

    private fun composeAndSubmit(api: KeelDesktopApi) {
        val declarations = sortedPages().map { it.declaration }
        val contents = pages.mapValues { it.value.content }
        val composed = DesktopShellCompositor.compose(
            theme = theme,
            widthDp = windowWidthDp,
            heightDp = windowHeightDp,
            declarations = declarations,
            selectedKey = selectedKey,
            contents = contents,
        )
        val bytes = DisplayListCodec.encode(composed)
        composedRevision += 1
        val rc = api.submitFrame(bytes, composedRevision)
        if (rc != 0) Log.warn("提交桌面帧失败：$rc（${api.lastError()}）")
        dirty = false
    }

    private fun sortedPages(): List<PageState> =
        pages.values.sortedWith(compareBy({ it.declaration.order }, { it.declaration.key }))

    private fun selectedPage(): PageState? = selectedKey?.let { pages[it] }

    private fun contentWidthDp(): Float = DesktopShellCompositor.contentWidth(windowWidthDp)

    private fun contentHeightDp(): Float = windowHeightDp.coerceAtLeast(1f)

    /** 窗口归一化坐标 → 内容区归一化坐标；落在左侧导航栏或窗口外返回 null。 */
    private fun contentPoint(nx: Float, ny: Float): Pair<Float, Float>? {
        val width = windowWidthDp
        val height = windowHeightDp
        if (width <= 0f || height <= 0f) return null
        val px = nx * width
        val py = ny * height
        val contentW = contentWidthDp()
        if (contentW <= 1f || px < DesktopShellCompositor.SIDEBAR_WIDTH_DP) return null
        val cx = ((px - DesktopShellCompositor.SIDEBAR_WIDTH_DP) / contentW).coerceIn(0f, 1f)
        val cy = (py / height).coerceIn(0f, 1f)
        return cx to cy
    }

    private fun sendInput(page: PageState, event: DesktopInputEvent) {
        postToPlugin(
            page.owner,
            DesktopHostProtocol.CHANNEL_DESKTOP_INPUT,
            DesktopHostProtocol.encodeDesktopInputEvent(event),
        )
    }

    private fun sendPageEvent(page: PageState, type: DesktopPageEventType) {
        val event = DesktopPageEvent(
            type = type,
            pageKey = page.declaration.key,
            widthDp = contentWidthDp(),
            heightDp = contentHeightDp(),
        )
        postToPlugin(
            page.owner,
            DesktopHostProtocol.CHANNEL_DESKTOP_PAGE_EVENT,
            DesktopHostProtocol.encodeDesktopPageEvent(event),
        )
    }

    private fun postToPlugin(target: String, channel: String, payload: ByteArray) {
        if (target.isEmpty()) return
        val messenger = context?.server?.messenger ?: return
        runCatching { messenger.post(Message(target = target, channel = channel, payload = payload)) }
            .onFailure { Log.warn("投递 $channel 到 $target 失败：${it.message}") }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun envString(name: String, fallback: String): String =
        getenv(name)?.toKString()?.trim().takeUnless { it.isNullOrEmpty() } ?: fallback

    private fun envInt(name: String, fallback: Int): Int =
        envString(name, "").toIntOrNull() ?: fallback

    private fun envFlag(name: String, default: Boolean): Boolean {
        val raw = envString(name, "").lowercase()
        if (raw.isEmpty()) return default
        return raw !in listOf("0", "false", "off", "no")
    }
}
