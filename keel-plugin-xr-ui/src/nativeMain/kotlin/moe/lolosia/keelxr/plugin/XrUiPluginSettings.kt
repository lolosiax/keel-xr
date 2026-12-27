package moe.lolosia.keelxr.plugin

import kotlinx.serialization.Serializable

/** 插件配置（`config/plugins/keel-xr-ui.yaml`）中的全局设置与各窗口状态。 */
@Serializable
data class XrUiPluginSettings(
    val showTitleInReadOnly: Boolean? = null,
    val autoExpandToolbar: Boolean? = null,
    val wheelVisible: Boolean? = null,
    val systemOperateSlot: Boolean? = null,
    val windows: Map<String, XrUiWindowSettings> = emptyMap(),
)
