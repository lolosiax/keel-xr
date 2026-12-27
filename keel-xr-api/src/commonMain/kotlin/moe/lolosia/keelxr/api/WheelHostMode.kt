package moe.lolosia.keelxr.api

import kotlinx.serialization.Serializable

/** 轮盘接入模式（设计文档 §10.2）：系统渲染默认轮盘，或由插件自行渲染并消费事件流。 */
@Serializable
enum class WheelHostMode {
    /** 默认：keel-xr 渲染系统主题轮盘，插件只按方向扇区注册槽位并接收选择事件。 */
    SYSTEM_SLOTS,
    /** 外部宿主：关闭系统默认轮盘 UI，系统仍捕获轮盘键与 X 键并推送 [WheelEvent]。 */
    EXTERNAL,
}
