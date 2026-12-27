package moe.lolosia.keelxr.ui.runtime

import kotlin.math.max
import kotlin.math.min
import moe.lolosia.keelxr.ui.theme.VrcTheme

/** AlertDialog 的几何与文本排版计算；布局引擎与绘制器共用，保证卡片/按钮/命中槽一致。 */
object AlertDialogLayout {

    data class Geometry(
        val cardX: Float,
        val cardY: Float,
        val cardWidth: Float,
        val cardHeight: Float,
        val contentX: Float,
        val contentWidth: Float,
        val titleTop: Float,
        val titleLines: List<String>,
        val titleFontSize: Float,
        val titleLineHeight: Float,
        val messageTop: Float,
        val messageLines: List<String>,
        val messageFontSize: Float,
        val messageLineHeight: Float,
        val confirm: LayoutSlot,
        val cancel: LayoutSlot?,
        val scrim: LayoutSlot,
    )

    fun compute(node: UiNode.AlertDialog, boxWidth: Float, boxHeight: Float, theme: VrcTheme): Geometry {
        val style = theme.style
        val cardW = min(style.dialogWidth, max(220f, boxWidth - 48f))
        val titleFont = style.fontSizeTitle
        val titleLH = titleFont * 1.45f
        val bodyFont = style.fontSizeBody
        val bodyLH = bodyFont * 1.45f
        val contentW = max(0f, cardW - 48f)
        val titleLines = UiTextMetrics.wrapLines(node.title, titleFont, style.weightSemiBold, contentW)
        val messageLines = if (node.message.isEmpty()) emptyList() else UiTextMetrics.wrapLines(node.message, bodyFont, style.weightRegular, contentW)
        val titleH = titleLines.size * titleLH
        val messageH = messageLines.size * bodyLH
        val buttonH = style.dialogButtonHeight
        val cardH = 24f + titleH + (if (messageLines.isNotEmpty()) 10f + messageH else 0f) + 20f + buttonH + 24f
        val cardX = max(0f, (boxWidth - cardW) / 2f)
        val cardY = max(0f, (boxHeight - cardH) / 2f)
        val confirmW = UiTextMetrics.lineWidth(node.confirmText, style.fontSizeLabel, style.weightMedium) + 36f
        val cancelW = if (node.showCancel) UiTextMetrics.lineWidth(node.cancelText, style.fontSizeLabel, style.weightMedium) + 36f else 0f
        val buttonGap = 12f
        val buttonY = cardY + cardH - 24f - buttonH
        val confirmX = cardX + cardW - 24f - confirmW
        val confirm = LayoutSlot(UiInteraction.dialogConfirmSlotId(node), confirmX, buttonY, confirmW, buttonH)
        val cancel = if (node.showCancel) {
            LayoutSlot(UiInteraction.dialogCancelSlotId(node), confirmX - buttonGap - cancelW, buttonY, cancelW, buttonH)
        } else {
            null
        }
        val scrim = LayoutSlot(UiInteraction.dialogScrimSlotId(node), 0f, 0f, boxWidth, boxHeight)
        return Geometry(
            cardX = cardX,
            cardY = cardY,
            cardWidth = cardW,
            cardHeight = cardH,
            contentX = cardX + 24f,
            contentWidth = contentW,
            titleTop = cardY + 24f,
            titleLines = titleLines,
            titleFontSize = titleFont,
            titleLineHeight = titleLH,
            messageTop = cardY + 24f + titleH + 10f,
            messageLines = messageLines,
            messageFontSize = bodyFont,
            messageLineHeight = bodyLH,
            confirm = confirm,
            cancel = cancel,
            scrim = scrim,
        )
    }
}
