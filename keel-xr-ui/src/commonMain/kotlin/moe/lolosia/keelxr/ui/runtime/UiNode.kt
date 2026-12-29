package moe.lolosia.keelxr.ui.runtime

import moe.lolosia.keelxr.ui.graphics.UiColor

/** 声明式节点树；布局与绘制完全由节点数据决定，所有状态由 [UiRuntime] 持有。 */
sealed interface UiNode {
    val modifier: Modifier
    val key: String

    data class Column(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        val spacing: Float = 0f,
        override val key: String = "",
        val horizontalAlignment: HorizontalAlignment = HorizontalAlignment.Start,
    ) : UiNode

    data class Row(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        val spacing: Float = 0f,
        val verticalCenter: Boolean = false,
        override val key: String = "",
        val horizontalArrangement: HorizontalArrangement = HorizontalArrangement.Start,
    ) : UiNode

    data class Box(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        override val key: String = "",
        val contentAlignment: ContentAlignment = ContentAlignment.TopStart,
    ) : UiNode

    data class FlowRow(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        val spacing: Float = 8f,
        val runSpacing: Float = 8f,
        override val key: String = "",
    ) : UiNode

    data class Scroll(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        override val key: String = "",
    ) : UiNode

    data class Spacer(
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
    ) : UiNode

    data class Text(
        val text: String,
        override val modifier: Modifier = Modifier(),
        val color: UiColor? = null,
        val fontSize: Float? = null,
        val weight: Int = 400,
        val singleLine: Boolean = false,
        override val key: String = "",
        val maxLines: Int = 0,
        val overflow: TextOverflow = TextOverflow.Clip,
        val textAlign: TextAlign = TextAlign.Left,
        val lineHeight: Float = 0f,
        val monospace: Boolean = false,
        val tooltip: String = "",
        val onClick: (() -> Unit)? = null,
    ) : UiNode

    data class Button(
        val id: String,
        val label: String,
        override val modifier: Modifier = Modifier(),
        val kind: ButtonKind = ButtonKind.Primary,
        val enabled: Boolean = true,
        val onClick: (() -> Unit)? = null,
        val leadingGlyph: String = "",
    ) : UiNode {
        override val key: String get() = id
    }

    data class IconButton(
        val id: String,
        val glyph: String,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onClick: (() -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class TextField(
        val id: String,
        val value: String,
        val placeholder: String = "",
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onChange: ((String) -> Unit)? = null,
        val onSubmit: ((String) -> Unit)? = null,
        val label: String = "",
        val password: Boolean = false,
        val errorText: String = "",
        val maxLength: Int = 0,
        val multiline: Boolean = false,
        val keyboardType: KeyboardType = KeyboardType.Text,
        val numericOnly: Boolean = false,
        val showPassword: Boolean = false,
        val showPasswordToggle: Boolean = true,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Checkbox(
        val id: String,
        val label: String,
        val checked: Boolean,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onChange: ((Boolean) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Switch(
        val id: String,
        val label: String,
        val checked: Boolean,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onChange: ((Boolean) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Slider(
        val id: String,
        val value: Float,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onChange: ((Float) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Chip(
        val id: String,
        val label: String,
        val selected: Boolean = false,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onClick: (() -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Badge(
        val label: String,
        override val modifier: Modifier = Modifier(),
        val tone: UiTone = UiTone.Neutral,
        override val key: String = "",
    ) : UiNode

    data class Card(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        val spacing: Float = 12f,
        override val key: String = "",
        val horizontalAlignment: HorizontalAlignment = HorizontalAlignment.Start,
    ) : UiNode

    data class ListItem(
        val id: String,
        val title: String,
        val subtitle: String = "",
        val trailing: String = "",
        val selected: Boolean = false,
        override val modifier: Modifier = Modifier(),
        val onClick: (() -> Unit)? = null,
        val leadingGlyph: String = "",
        val trailingGlyph: String = "",
        val enabled: Boolean = true,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Progress(
        val value: Float,
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
        val label: String = "",
        val tone: UiTone = UiTone.Accent,
        val indeterminate: Boolean = false,
    ) : UiNode

    data class Divider(
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
    ) : UiNode

    data class Icon(
        val name: String,
        override val modifier: Modifier = Modifier(),
        val color: UiColor? = null,
        val size: Float? = null,
        override val key: String = "",
    ) : UiNode

    data class Image(
        val source: UiImageSource,
        override val modifier: Modifier = Modifier(),
        val contentScale: ImageFit = ImageFit.Cover,
        val cornerRadius: Float = 0f,
        val opacity: Float = 1f,
        val placeholderBackground: UiColor? = null,
        val placeholderIcon: String = "image",
        override val key: String = "",
    ) : UiNode

    data class Tabs(
        val id: String,
        val items: List<ChoiceItem>,
        val selected: String,
        override val modifier: Modifier = Modifier(),
        val even: Boolean = true,
        val enabled: Boolean = true,
        val onSelect: ((String) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class SegmentedControl(
        val id: String,
        val options: List<ChoiceItem>,
        val selected: String,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onSelect: ((String) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class NavigationRail(
        val id: String,
        val items: List<ChoiceItem>,
        val selected: String,
        override val modifier: Modifier = Modifier(),
        val enabled: Boolean = true,
        val onSelect: ((String) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Rating(
        val id: String,
        val value: Int,
        override val modifier: Modifier = Modifier(),
        val max: Int = 5,
        val readOnly: Boolean = true,
        val enabled: Boolean = true,
        val onChange: ((Int) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Spinner(
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
        val tone: UiTone = UiTone.Accent,
        val label: String = "",
        val size: Float? = null,
    ) : UiNode

    data class Snackbar(
        val message: String,
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
        val tone: UiTone = UiTone.Neutral,
        val actionText: String = "",
        val onAction: (() -> Unit)? = null,
    ) : UiNode

    data class AlertDialog(
        val id: String,
        val title: String,
        val message: String,
        override val modifier: Modifier = Modifier(),
        val confirmText: String = "确认",
        val cancelText: String = "取消",
        val showCancel: Boolean = true,
        val tone: UiTone = UiTone.Accent,
        val dismissOnScrim: Boolean = false,
        val onConfirm: (() -> Unit)? = null,
        val onCancel: (() -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    /**
     * 下拉选择框：关闭时按输入框样式显示 [value]；点击后由运行时在覆盖层展示可滚动的选项列表。
     * [selected] 仅用于高亮当前项，点击选项回调 [onSelect] 传入选项 id。
     */
    data class Dropdown(
        val id: String,
        val value: String,
        override val modifier: Modifier = Modifier(),
        val label: String = "",
        val placeholder: String = "",
        val options: List<ChoiceItem> = emptyList(),
        val selected: String = "",
        val enabled: Boolean = true,
        val errorText: String = "",
        val onSelect: ((String) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    /** 只读数据表格：列按权重分配宽度，单元格文本按列宽截断；用于用量明细等只读表。 */
    data class Table(
        val id: String,
        val columns: List<Column>,
        val rows: List<List<String>>,
        override val modifier: Modifier = Modifier(),
        val emptyText: String = "",
    ) : UiNode {
        override val key: String get() = id

        data class Column(
            val label: String,
            val weight: Float = 1f,
            val align: TextAlign = TextAlign.Left,
        )
    }

    /** 日期选择框：值为 `YYYY-MM-DD` 或空串；点击后在覆盖层显示月历并回调 [onChange]。 */
    data class DatePicker(
        val id: String,
        val value: String,
        override val modifier: Modifier = Modifier(),
        val label: String = "",
        val placeholder: String = "YYYY-MM-DD",
        val enabled: Boolean = true,
        val onChange: ((String) -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }
}
