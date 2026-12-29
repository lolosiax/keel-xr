package moe.lolosia.keelxr.plugin

import kotlinx.serialization.Serializable

/** 插件配置（`config/plugins/keel-xr-ui.yaml`）中的全局设置与各窗口状态。 */
@Serializable
data class XrUiPluginSettings(
    /** 下游显式配置 OpenVR 运行时：`vr`（SteamVR）/`mock`（ovr-mock）/空或 `auto`（优先 mock，再 SteamVR）；环境变量 KEEL_XR_RUNTIME 优先。 */
    val runtime: String = "",
    val showTitleInReadOnly: Boolean? = null,
    val autoExpandToolbar: Boolean? = null,
    val wheelVisible: Boolean? = null,
    val systemOperateSlot: Boolean? = null,
    /** 全局系统主题配色 id（空串恢复默认蓝白云母）；缺省表示未保存，不覆盖环境变量。 */
    val themeId: String? = null,
    val windows: Map<String, XrUiWindowSettings> = emptyMap(),
)
