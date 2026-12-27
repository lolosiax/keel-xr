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
    ) : UiNode

    data class Row(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        val spacing: Float = 0f,
        val verticalCenter: Boolean = false,
        override val key: String = "",
    ) : UiNode

    data class Box(
        override val modifier: Modifier = Modifier(),
        val children: List<UiNode>,
        override val key: String = "",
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
    ) : UiNode

    data class Button(
        val id: String,
        val label: String,
        override val modifier: Modifier = Modifier(),
        val kind: ButtonKind = ButtonKind.Primary,
        val enabled: Boolean = true,
        val onClick: (() -> Unit)? = null,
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
    ) : UiNode

    data class ListItem(
        val id: String,
        val title: String,
        val subtitle: String = "",
        val trailing: String = "",
        val selected: Boolean = false,
        override val modifier: Modifier = Modifier(),
        val onClick: (() -> Unit)? = null,
    ) : UiNode {
        override val key: String get() = id
    }

    data class Progress(
        val value: Float,
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
    ) : UiNode

    data class Divider(
        override val modifier: Modifier = Modifier(),
        override val key: String = "",
    ) : UiNode
}
