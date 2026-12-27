package moe.lolosia.keelxr.ui.runtime

import moe.lolosia.keelxr.ui.graphics.UiColor

/** Compose 风格 DSL 入口；构建结果是一棵不可变 [UiNode] 树。 */
class UiScope {
    val children: MutableList<UiNode> = mutableListOf()

    fun text(
        text: String,
        modifier: Modifier = Modifier(),
        color: UiColor? = null,
        fontSize: Float? = null,
        weight: Int = 400,
        singleLine: Boolean = false,
    ) {
        children += UiNode.Text(text, modifier, color, fontSize, weight, singleLine)
    }

    fun button(
        id: String,
        label: String,
        modifier: Modifier = Modifier(),
        kind: ButtonKind = ButtonKind.Primary,
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.Button(id, label, modifier, kind, enabled, onClick)
    }

    fun iconButton(
        id: String,
        glyph: String,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.IconButton(id, glyph, modifier, enabled, onClick)
    }

    fun textField(
        id: String,
        value: String,
        placeholder: String = "",
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onChange: ((String) -> Unit)? = null,
        onSubmit: ((String) -> Unit)? = null,
    ) {
        children += UiNode.TextField(id, value, placeholder, modifier, enabled, onChange, onSubmit)
    }

    fun checkbox(
        id: String,
        label: String,
        checked: Boolean,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onChange: ((Boolean) -> Unit)? = null,
    ) {
        children += UiNode.Checkbox(id, label, checked, modifier, enabled, onChange)
    }

    fun switch(
        id: String,
        label: String,
        checked: Boolean,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onChange: ((Boolean) -> Unit)? = null,
    ) {
        children += UiNode.Switch(id, label, checked, modifier, enabled, onChange)
    }

    fun slider(
        id: String,
        value: Float,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onChange: ((Float) -> Unit)? = null,
    ) {
        children += UiNode.Slider(id, value, modifier, enabled, onChange)
    }

    fun chip(
        id: String,
        label: String,
        selected: Boolean = false,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.Chip(id, label, selected, modifier, enabled, onClick)
    }

    fun badge(label: String, modifier: Modifier = Modifier(), tone: UiTone = UiTone.Neutral) {
        children += UiNode.Badge(label, modifier, tone)
    }

    fun progress(value: Float, modifier: Modifier = Modifier()) {
        children += UiNode.Progress(value, modifier)
    }

    fun divider(modifier: Modifier = Modifier()) {
        children += UiNode.Divider(modifier)
    }

    fun spacer(modifier: Modifier = Modifier()) {
        children += UiNode.Spacer(modifier)
    }

    fun listItem(
        id: String,
        title: String,
        subtitle: String = "",
        trailing: String = "",
        selected: Boolean = false,
        modifier: Modifier = Modifier(),
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.ListItem(id, title, subtitle, trailing, selected, modifier, onClick)
    }

    fun column(modifier: Modifier = Modifier(), spacing: Float = 0f, content: UiScope.() -> Unit) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Column(modifier, scope.children, spacing)
    }

    fun row(
        modifier: Modifier = Modifier(),
        spacing: Float = 0f,
        verticalCenter: Boolean = false,
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Row(modifier, scope.children, spacing, verticalCenter)
    }

    fun box(modifier: Modifier = Modifier(), content: UiScope.() -> Unit) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Box(modifier, scope.children)
    }

    fun flowRow(
        modifier: Modifier = Modifier(),
        spacing: Float = 8f,
        runSpacing: Float = 8f,
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.FlowRow(modifier, scope.children, spacing, runSpacing)
    }

    fun scroll(modifier: Modifier = Modifier(), key: String = "root", content: UiScope.() -> Unit) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Scroll(modifier, scope.children, key)
    }

    fun card(modifier: Modifier = Modifier(), spacing: Float = 12f, content: UiScope.() -> Unit) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Card(modifier, scope.children, spacing)
    }
}
