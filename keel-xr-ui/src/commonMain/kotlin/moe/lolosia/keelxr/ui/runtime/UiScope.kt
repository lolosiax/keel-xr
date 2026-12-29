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
        key: String = "",
        maxLines: Int = 0,
        overflow: TextOverflow = TextOverflow.Clip,
        textAlign: TextAlign = TextAlign.Left,
        lineHeight: Float = 0f,
        monospace: Boolean = false,
        tooltip: String = "",
        onClick: (() -> Unit)? = null,
    ) {
        val resolvedKey = if (key.isEmpty() && (onClick != null || tooltip.isNotEmpty())) {
            (if (onClick != null) "link:" else "tip:") + text.take(24)
        } else {
            key
        }
        children += UiNode.Text(
            text = text,
            modifier = modifier,
            color = color,
            fontSize = fontSize,
            weight = weight,
            singleLine = singleLine,
            key = resolvedKey,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            lineHeight = lineHeight,
            monospace = monospace,
            tooltip = tooltip,
            onClick = onClick,
        )
    }

    /** 行内可点击链接文本：强调色 + 悬停下划线，键盘 Enter 可激活。 */
    fun link(
        text: String,
        key: String,
        modifier: Modifier = Modifier(),
        fontSize: Float? = null,
        onClick: (() -> Unit)? = null,
    ) {
        text(
            text = text,
            modifier = modifier,
            fontSize = fontSize,
            key = key,
            onClick = onClick,
        )
    }

    fun icon(
        name: String,
        modifier: Modifier = Modifier(),
        color: UiColor? = null,
        size: Float? = null,
        key: String = "",
    ) {
        children += UiNode.Icon(name, modifier, color, size, key)
    }

    /** 图片节点：来源统一由 keel-image 解码；未指定宽高时按固有尺寸（上限 256dp）布局。 */
    fun image(
        source: UiImageSource,
        modifier: Modifier = Modifier(),
        contentScale: ImageFit = ImageFit.Cover,
        cornerRadius: Float = 0f,
        opacity: Float = 1f,
        placeholderBackground: UiColor? = null,
        placeholderIcon: String = "image",
        key: String = "",
    ) {
        children += UiNode.Image(
            source = source,
            modifier = modifier,
            contentScale = contentScale,
            cornerRadius = cornerRadius,
            opacity = opacity,
            placeholderBackground = placeholderBackground,
            placeholderIcon = placeholderIcon,
            key = key,
        )
    }

    /** Base64 图片便捷入口（允许换行；contentScale/圆角等参数同 [image]）。 */
    fun imageBase64(
        base64: String,
        modifier: Modifier = Modifier(),
        contentScale: ImageFit = ImageFit.Cover,
        cornerRadius: Float = 0f,
        opacity: Float = 1f,
        placeholderBackground: UiColor? = null,
        placeholderIcon: String = "image",
        key: String = "",
    ) {
        image(
            source = UiImageSource.Base64(base64),
            modifier = modifier,
            contentScale = contentScale,
            cornerRadius = cornerRadius,
            opacity = opacity,
            placeholderBackground = placeholderBackground,
            placeholderIcon = placeholderIcon,
            key = key,
        )
    }

    fun imageBytes(
        bytes: ByteArray,
        modifier: Modifier = Modifier(),
        contentScale: ImageFit = ImageFit.Cover,
        cornerRadius: Float = 0f,
        opacity: Float = 1f,
        placeholderBackground: UiColor? = null,
        placeholderIcon: String = "image",
        key: String = "",
    ) {
        image(
            source = UiImageSource.Bytes(bytes),
            modifier = modifier,
            contentScale = contentScale,
            cornerRadius = cornerRadius,
            opacity = opacity,
            placeholderBackground = placeholderBackground,
            placeholderIcon = placeholderIcon,
            key = key,
        )
    }

    fun imageDataUri(
        uri: String,
        modifier: Modifier = Modifier(),
        contentScale: ImageFit = ImageFit.Cover,
        cornerRadius: Float = 0f,
        opacity: Float = 1f,
        placeholderBackground: UiColor? = null,
        placeholderIcon: String = "image",
        key: String = "",
    ) {
        image(
            source = UiImageSource.DataUri(uri),
            modifier = modifier,
            contentScale = contentScale,
            cornerRadius = cornerRadius,
            opacity = opacity,
            placeholderBackground = placeholderBackground,
            placeholderIcon = placeholderIcon,
            key = key,
        )
    }

    fun button(
        id: String,
        label: String,
        modifier: Modifier = Modifier(),
        kind: ButtonKind = ButtonKind.Primary,
        enabled: Boolean = true,
        leadingGlyph: String = "",
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.Button(id, label, modifier, kind, enabled, onClick, leadingGlyph)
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
        label: String = "",
        password: Boolean = false,
        errorText: String = "",
        maxLength: Int = 0,
        multiline: Boolean = false,
        keyboardType: KeyboardType = KeyboardType.Text,
        numericOnly: Boolean = false,
        showPassword: Boolean = false,
        showPasswordToggle: Boolean = true,
        onChange: ((String) -> Unit)? = null,
        onSubmit: ((String) -> Unit)? = null,
    ) {
        children += UiNode.TextField(
            id = id,
            value = value,
            placeholder = placeholder,
            modifier = modifier,
            enabled = enabled,
            onChange = onChange,
            onSubmit = onSubmit,
            label = label,
            password = password,
            errorText = errorText,
            maxLength = maxLength,
            multiline = multiline,
            keyboardType = keyboardType,
            numericOnly = numericOnly,
            showPassword = showPassword,
            showPasswordToggle = showPasswordToggle,
        )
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

    fun progress(
        value: Float,
        modifier: Modifier = Modifier(),
        label: String = "",
        tone: UiTone = UiTone.Accent,
        indeterminate: Boolean = false,
        key: String = "",
    ) {
        children += UiNode.Progress(
            value = value,
            modifier = modifier,
            key = key,
            label = label,
            tone = tone,
            indeterminate = indeterminate,
        )
    }

    fun spinner(
        modifier: Modifier = Modifier(),
        tone: UiTone = UiTone.Accent,
        label: String = "",
        size: Float? = null,
        key: String = "",
    ) {
        children += UiNode.Spinner(modifier = modifier, key = key, tone = tone, label = label, size = size)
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
        leadingGlyph: String = "",
        trailingGlyph: String = "",
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ) {
        children += UiNode.ListItem(
            id = id,
            title = title,
            subtitle = subtitle,
            trailing = trailing,
            selected = selected,
            modifier = modifier,
            onClick = onClick,
            leadingGlyph = leadingGlyph,
            trailingGlyph = trailingGlyph,
            enabled = enabled,
        )
    }

    fun tabs(
        id: String,
        items: List<ChoiceItem>,
        selected: String,
        modifier: Modifier = Modifier(),
        even: Boolean = true,
        enabled: Boolean = true,
        onSelect: ((String) -> Unit)? = null,
    ) {
        children += UiNode.Tabs(id, items, selected, modifier, even, enabled, onSelect)
    }

    fun segmentedControl(
        id: String,
        options: List<ChoiceItem>,
        selected: String,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onSelect: ((String) -> Unit)? = null,
    ) {
        children += UiNode.SegmentedControl(id, options, selected, modifier, enabled, onSelect)
    }

    fun navigationRail(
        id: String,
        items: List<ChoiceItem>,
        selected: String,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onSelect: ((String) -> Unit)? = null,
    ) {
        children += UiNode.NavigationRail(id, items, selected, modifier, enabled, onSelect)
    }

    /** [navigationRail] 的语义别名，供桌面主面板使用。 */
    fun sideNav(
        id: String,
        items: List<ChoiceItem>,
        selected: String,
        modifier: Modifier = Modifier(),
        enabled: Boolean = true,
        onSelect: ((String) -> Unit)? = null,
    ) {
        navigationRail(id, items, selected, modifier, enabled, onSelect)
    }

    fun rating(
        id: String,
        value: Int,
        modifier: Modifier = Modifier(),
        max: Int = 5,
        readOnly: Boolean = true,
        enabled: Boolean = true,
        onChange: ((Int) -> Unit)? = null,
    ) {
        children += UiNode.Rating(id, value, modifier, max, readOnly, enabled, onChange)
    }

    fun snackbar(
        message: String,
        modifier: Modifier = Modifier(),
        tone: UiTone = UiTone.Neutral,
        actionText: String = "",
        key: String = "",
        onAction: (() -> Unit)? = null,
    ) {
        children += UiNode.Snackbar(message, modifier, key, tone, actionText, onAction)
    }

    fun alertDialog(
        id: String,
        title: String,
        message: String,
        modifier: Modifier = Modifier(),
        confirmText: String = "确认",
        cancelText: String = "取消",
        showCancel: Boolean = true,
        tone: UiTone = UiTone.Accent,
        dismissOnScrim: Boolean = false,
        onConfirm: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
    ) {
        children += UiNode.AlertDialog(
            id = id,
            title = title,
            message = message,
            modifier = modifier,
            confirmText = confirmText,
            cancelText = cancelText,
            showCancel = showCancel,
            tone = tone,
            dismissOnScrim = dismissOnScrim,
            onConfirm = onConfirm,
            onCancel = onCancel,
        )
    }

    fun dropdown(
        id: String,
        value: String,
        options: List<ChoiceItem>,
        modifier: Modifier = Modifier(),
        label: String = "",
        placeholder: String = "",
        selected: String = "",
        enabled: Boolean = true,
        errorText: String = "",
        onSelect: ((String) -> Unit)? = null,
    ) {
        children += UiNode.Dropdown(
            id = id,
            value = value,
            modifier = modifier,
            label = label,
            placeholder = placeholder,
            options = options,
            selected = selected,
            enabled = enabled,
            errorText = errorText,
            onSelect = onSelect,
        )
    }

    fun table(
        id: String,
        columns: List<UiNode.Table.Column>,
        rows: List<List<String>>,
        modifier: Modifier = Modifier(),
        emptyText: String = "",
    ) {
        children += UiNode.Table(
            id = id,
            columns = columns,
            rows = rows,
            modifier = modifier,
            emptyText = emptyText,
        )
    }

    fun datePicker(
        id: String,
        value: String,
        modifier: Modifier = Modifier(),
        label: String = "",
        placeholder: String = "YYYY-MM-DD",
        enabled: Boolean = true,
        onChange: ((String) -> Unit)? = null,
    ) {
        children += UiNode.DatePicker(
            id = id,
            value = value,
            modifier = modifier,
            label = label,
            placeholder = placeholder,
            enabled = enabled,
            onChange = onChange,
        )
    }

    fun column(
        modifier: Modifier = Modifier(),
        spacing: Float = 0f,
        horizontalAlignment: HorizontalAlignment = HorizontalAlignment.Start,
        key: String = "",
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Column(
            modifier = modifier,
            children = scope.children,
            spacing = spacing,
            key = key,
            horizontalAlignment = horizontalAlignment,
        )
    }

    fun row(
        modifier: Modifier = Modifier(),
        spacing: Float = 0f,
        verticalCenter: Boolean = false,
        horizontalArrangement: HorizontalArrangement = HorizontalArrangement.Start,
        key: String = "",
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Row(
            modifier = modifier,
            children = scope.children,
            spacing = spacing,
            verticalCenter = verticalCenter,
            key = key,
            horizontalArrangement = horizontalArrangement,
        )
    }

    fun box(
        modifier: Modifier = Modifier(),
        contentAlignment: ContentAlignment = ContentAlignment.TopStart,
        key: String = "",
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Box(modifier, scope.children, key = key, contentAlignment = contentAlignment)
    }

    fun flowRow(
        modifier: Modifier = Modifier(),
        spacing: Float = 8f,
        runSpacing: Float = 8f,
        key: String = "",
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.FlowRow(modifier, scope.children, spacing, runSpacing, key)
    }

    fun scroll(modifier: Modifier = Modifier(), key: String = "root", content: UiScope.() -> Unit) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Scroll(modifier, scope.children, key)
    }

    fun card(
        modifier: Modifier = Modifier(),
        spacing: Float = 12f,
        horizontalAlignment: HorizontalAlignment = HorizontalAlignment.Start,
        key: String = "",
        content: UiScope.() -> Unit,
    ) {
        val scope = UiScope()
        scope.content()
        children += UiNode.Card(
            modifier = modifier,
            children = scope.children,
            spacing = spacing,
            key = key,
            horizontalAlignment = horizontalAlignment,
        )
    }
}
