package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/**
 * 桌面主面板页面声明：插件向桌面宿主（manifest id = [DesktopHostProtocol.HOST_PLUGIN_ID]）
 * 登记一个可导航的整页内容；页面内容由拥有者经 [DesktopHostProtocol.CHANNEL_DESKTOP_FRAME] 提交。
 */
@Serializable
data class DesktopPageDeclaration(
    val key: String,
    val title: String = "",
    /** 图标标识；宿主内置图标表未命中时回退为标题/图标首字符。 */
    val iconId: String = "",
    /** 左侧导航排序（升序，同序按 key 字典序）。 */
    val order: Int = 0,
    /** 拥有者插件 manifest id；页面帧与事件均按该 id 归属与投递。 */
    val ownerPluginId: String = "",
    /** 页面期望的内容区逻辑尺寸；0 表示跟随宿主内容区。 */
    val widthDp: Float = 0f,
    val heightDp: Float = 0f,
)
