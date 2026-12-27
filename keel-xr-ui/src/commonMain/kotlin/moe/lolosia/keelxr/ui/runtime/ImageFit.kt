package moe.lolosia.keelxr.ui.runtime

/** 图片在布局盒内的缩放方式，对应 Compose ContentScale 语义。 */
enum class ImageFit {
    /** 等比放大铺满盒子并居中裁剪（ContentScale.Crop）。 */
    Cover,

    /** 等比完整放入盒子并居中留白（ContentScale.Fit）。 */
    Contain,

    /** 拉伸填满盒子（ContentScale.FillBounds）。 */
    Fill,
}
