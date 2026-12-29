package moe.lolosia.keelxr.ui.ime

/**
 * 虚拟键盘布局（当前以微软传统五排布局为准）：
 * - 中英文页：数字行 + QWERTY 三排 + 底部功能排（锁定/解锁、符号、输入法、语言等）；
 * - 符号页：顶部候选条改为 Unicode 符号分类，键区 8 列 4 行符号网格 + 底部功能排；
 * - 数字页：输入框 affinity 为数字时的 4×4 大键数字键盘，含 Tab/退格/回车。
 */
object VirtualKeyboardLayout {

    private const val SYMBOL_COLUMNS = 8
    private const val NUMBER_COLUMNS = 4

    fun rows(state: VirtualKeyboardState): List<VirtualKeyboardRow> = when (state.page) {
        VirtualKeyboardPage.LETTERS -> when (state.variant) {
            VirtualKeyboardVariant.TRADITIONAL -> traditionalLetterRows(state)
            VirtualKeyboardVariant.TABLET -> tabletLetterRows(state)
            VirtualKeyboardVariant.ANDROID -> androidLetterRows(state)
        }
        VirtualKeyboardPage.SYMBOLS -> symbolCatalogRows(state)
        VirtualKeyboardPage.NUMBER -> numberRows(state)
    }

    /** Android 普通 UI 风格：四排 10 列 QWERTY + 手机底排，无独立数字行。 */
    private fun androidLetterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val shifted = state.shifted || state.capsLocked
        return listOf(
            VirtualKeyboardRow(keys = letterRow("qwertyuiop", shifted, "letter.r1")),
            VirtualKeyboardRow(
                keys = letterRow("asdfghjkl", shifted, "letter.r2"),
                leadingInset = 0.5f,
                trailingInset = 0.5f,
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    VirtualKey("vk.shift.left", "", VirtualKeyboardAction.SHIFT, weight = 1.5f, icon = VirtualKeyIcon.SHIFT),
                    *letterRow("zxcvbnm", shifted, "letter.r3").toTypedArray(),
                    backspaceKey(weight = 1.5f),
                ),
            ),
            VirtualKeyboardRow(keys = androidBottomRow(state)),
        )
    }

    private fun androidBottomRow(state: VirtualKeyboardState): List<VirtualKey> {
        val symbolPage = state.page == VirtualKeyboardPage.SYMBOLS
        val chinese = state.language == VirtualKeyboardLanguage.CHINESE
        val comma = if (chinese) "，" else ","
        val period = if (chinese) "。" else "."
        val spaceWeight = if (symbolPage) 1.6f else 2.8f
        return buildList {
            add(androidSymbolKey(state, weight = 1.2f))
            if (symbolPage) add(lockKey(state, weight = 1.2f))
            add(
                functionKey(
                    id = "vk.android.123",
                    label = if (state.page == VirtualKeyboardPage.NUMBER) "ABC" else "123",
                    action = VirtualKeyboardAction.NUMBER_PAGE,
                    weight = 1.2f,
                ),
            )
            add(characterKey("vk.android.comma", comma, weight = 1f))
            add(VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = spaceWeight))
            add(characterKey("vk.android.period", period, weight = 1f))
            add(
                VirtualKey(
                    id = "vk.language",
                    label = state.language.switchLabel,
                    action = VirtualKeyboardAction.SWITCH_LANGUAGE,
                    weight = 1.4f,
                ),
            )
            add(
                VirtualKey(
                    id = "vk.enter",
                    label = "",
                    action = VirtualKeyboardAction.ENTER,
                    weight = 1.4f,
                    icon = VirtualKeyIcon.ENTER,
                ),
            )
        }
    }

    private fun androidNumberBottomRow(state: VirtualKeyboardState): VirtualKeyboardRow = VirtualKeyboardRow(
        listOf(
            androidSymbolKey(state, weight = 1.2f),
            functionKey("vk.android.123", "ABC", VirtualKeyboardAction.NUMBER_PAGE, weight = 1.2f),
            VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = 5.1f),
            VirtualKey(
                id = "vk.enter",
                label = "",
                action = VirtualKeyboardAction.ENTER,
                weight = 2.5f,
                icon = VirtualKeyIcon.ENTER,
            ),
        ),
    )

    private fun androidSymbolKey(state: VirtualKeyboardState, weight: Float): VirtualKey = VirtualKey(
        id = "vk.symbols",
        label = "符",
        action = VirtualKeyboardAction.SYMBOLS,
        weight = weight,
        hint = if (state.page == VirtualKeyboardPage.SYMBOLS) "返回" else "",
        hintCorner = true,
    )

    private fun characterKey(id: String, text: String, weight: Float): VirtualKey = VirtualKey(
        id = id,
        label = text,
        action = VirtualKeyboardAction.CHARACTER,
        text = text,
        weight = weight,
    )

    private fun traditionalLetterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        // CapsLock 只影响字母大小写，不改变数字/符号键的上档符号；Shift 同时影响两者。
        val shifted = state.shifted || state.capsLocked
        val symbolShifted = state.shifted
        return listOf(
            // 数字行在微软传统布局中高度约为主键的 0.70（OpenCV 测量 73 / 106 px）
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.esc", "Esc", VirtualKeyboardAction.ESCAPE, weight = 1f),
                    dualKey("vk.digit.`", "`", "~", symbolShifted),
                    dualKey("vk.digit.1", "1", "!", symbolShifted),
                    dualKey("vk.digit.2", "2", "@", symbolShifted),
                    dualKey("vk.digit.3", "3", "#", symbolShifted),
                    dualKey("vk.digit.4", "4", "$", symbolShifted),
                    dualKey("vk.digit.5", "5", "%", symbolShifted),
                    dualKey("vk.digit.6", "6", "^", symbolShifted),
                    dualKey("vk.digit.7", "7", "&", symbolShifted),
                    dualKey("vk.digit.8", "8", "*", symbolShifted),
                    dualKey("vk.digit.9", "9", "(", symbolShifted),
                    dualKey("vk.digit.0", "0", ")", symbolShifted),
                    dualKey("vk.digit.-", "-", "_", symbolShifted),
                    dualKey("vk.digit.=", "=", "+", symbolShifted),
                    backspaceKey(weight = 1.5f),
                ),
                heightScale = 0.70f,
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.tab", "Tab", VirtualKeyboardAction.TAB, weight = 1.5f),
                    *letterRow("qwertyuiop", shifted, "letter.r1").toTypedArray(),
                    dualKey("vk.sym.[", "[", "{", symbolShifted),
                    dualKey("vk.sym.]", "]", "}", symbolShifted),
                    dualKey("vk.sym.\\", "\\", "|", symbolShifted),
                    functionKey("vk.delete", "Del", VirtualKeyboardAction.DELETE, weight = 1f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.caps", "Caps", VirtualKeyboardAction.CAPS_LOCK, weight = 2f),
                    *letterRow("asdfghjkl", shifted, "letter.r2").toTypedArray(),
                    dualKey("vk.sym.;", ";", ":", symbolShifted),
                    dualKey("vk.sym.'", "'", "\"", symbolShifted),
                    functionKey("vk.enter", "回车", VirtualKeyboardAction.ENTER, weight = 2.5f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    shiftKey("vk.shift.left", weight = 2.5f),
                    *letterRow("zxcvbnm", shifted, "letter.r3").toTypedArray(),
                    dualKey("vk.sym.,", ",", "<", symbolShifted),
                    dualKey("vk.sym..", ".", ">", symbolShifted),
                    dualKey("vk.sym./", "/", "?", symbolShifted),
                    arrowKey("vk.arrow.up", VirtualKeyboardAction.MOVE_UP, VirtualKeyIcon.ARROW_UP),
                    shiftKey("vk.shift.right", weight = 2f),
                ),
            ),
            VirtualKeyboardRow(keys = traditionalBottomRow(state)),
        )
    }

    private fun tabletLetterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val shifted = state.shifted || state.capsLocked
        val symbolShifted = state.shifted
        return listOf(
            VirtualKeyboardRow(
                keys = listOf(
                    *tabletLetterRow("qwertyuiop", shifted, "letter.r1", "1234567890").toTypedArray(),
                    backspaceKey(weight = 1.6f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    *letterRow("asdfghjkl", shifted, "letter.r2").toTypedArray(),
                    VirtualKey(
                        id = "vk.sym.quote",
                        label = "\"",
                        action = VirtualKeyboardAction.CHARACTER,
                        text = "\"",
                        weight = 1f,
                    ),
                    VirtualKey(
                        id = "vk.enter",
                        label = "",
                        action = VirtualKeyboardAction.ENTER,
                        weight = 1.1f,
                        icon = VirtualKeyIcon.ENTER,
                    ),
                ),
                leadingInset = 0.5f,
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    shiftKey("vk.shift.left", weight = 0.8f, icon = VirtualKeyIcon.SHIFT),
                    *letterRow("zxcvbnm", shifted, "letter.r3").toTypedArray(),
                    dualKey("vk.sym.,", ",", "<", symbolShifted),
                    dualKey("vk.sym..", ".", ">", symbolShifted),
                    dualKey("vk.sym.?", "?", "/", symbolShifted),
                    shiftKey("vk.shift.right", weight = 0.8f, icon = VirtualKeyIcon.SHIFT),
                ),
            ),
            VirtualKeyboardRow(keys = tabletBottomRow(state)),
        )
    }

    private fun symbolCatalogRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val category = SymbolCategory.entries[state.symbolCategory.coerceIn(0, SymbolCategory.entries.lastIndex)]
        val weight = VirtualKeyboardMetrics.rowWeight(state.variant) / SYMBOL_COLUMNS
        val keys = category.symbols.mapIndexed { index, symbol ->
            VirtualKey(
                id = "vk.symbol_catalog.${category.name.lowercase()}.$index",
                label = symbol,
                action = VirtualKeyboardAction.CHARACTER,
                text = symbol,
                weight = weight,
            )
        }
        val bottom = if (state.variant == VirtualKeyboardVariant.ANDROID) {
            androidBottomRow(state)
        } else {
            traditionalBottomRow(state)
        }
        return keys.chunked(SYMBOL_COLUMNS).map { VirtualKeyboardRow(it) } + VirtualKeyboardRow(bottom)
    }

    private fun numberRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val weight = VirtualKeyboardMetrics.rowWeight(state.variant) / NUMBER_COLUMNS
        fun digitKey(digit: String, id: String = "vk.number.$digit"): VirtualKey = VirtualKey(
            id = id,
            label = digit,
            action = VirtualKeyboardAction.CHARACTER,
            text = digit,
            weight = weight,
        )
        return listOf(
            VirtualKeyboardRow(
                listOf(
                    digitKey("7"),
                    digitKey("8"),
                    digitKey("9"),
                    backspaceKey(weight = weight),
                ),
            ),
            VirtualKeyboardRow(
                listOf(
                    digitKey("4"),
                    digitKey("5"),
                    digitKey("6"),
                    functionKey("vk.tab", "Tab", VirtualKeyboardAction.TAB, weight = weight),
                ),
            ),
            VirtualKeyboardRow(
                listOf(
                    digitKey("1"),
                    digitKey("2"),
                    digitKey("3"),
                    functionKey("vk.enter", "回车", VirtualKeyboardAction.ENTER, weight = weight),
                ),
            ),
            VirtualKeyboardRow(
                listOf(
                    digitKey(".", "vk.number.dot"),
                    digitKey("0"),
                    digitKey("-", "vk.number.minus"),
                    functionKey("vk.delete", "Del", VirtualKeyboardAction.DELETE, weight = weight),
                ),
            ),
        ) + if (state.variant == VirtualKeyboardVariant.ANDROID) listOf(androidNumberBottomRow(state)) else emptyList()
    }

    private fun traditionalBottomRow(state: VirtualKeyboardState): List<VirtualKey> {
        val symbolPage = state.page == VirtualKeyboardPage.SYMBOLS
        // 符号键固定左下角；锁定/解锁只在符号页出现并排在符号键右侧，空出的权重由空格补足。
        // VR 模式底排：左 Alt 右侧插入输入法键，最右下角改为“窗口控件”显示/隐藏切换键。
        val spaceWeight = if (symbolPage) 5.5f else 6.5f
        return buildList {
            add(symbolKey(state, weight = 1f))
            if (symbolPage) add(lockKey(state, weight = 1f))
            add(functionKey("vk.alt.left", "Alt", VirtualKeyboardAction.MODIFIER, weight = 1f))
            add(inputMethodKey(state, weight = 1f))
            add(languageKey(state, weight = 1f))
            add(VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = spaceWeight))
            add(functionKey("vk.alt.right", "Alt", VirtualKeyboardAction.MODIFIER, weight = 1f))
            add(arrowKey("vk.arrow.left", VirtualKeyboardAction.MOVE_LEFT, VirtualKeyIcon.ARROW_LEFT, weight = 1f))
            add(arrowKey("vk.arrow.down", VirtualKeyboardAction.MOVE_DOWN, VirtualKeyIcon.ARROW_DOWN, weight = 1f))
            add(arrowKey("vk.arrow.right", VirtualKeyboardAction.MOVE_RIGHT, VirtualKeyIcon.ARROW_RIGHT, weight = 1f))
            add(windowChromeKey(state, weight = 1f))
        }
    }

    private fun tabletBottomRow(state: VirtualKeyboardState): List<VirtualKey> {
        val symbolPage = state.page == VirtualKeyboardPage.SYMBOLS
        val spaceWeight = if (symbolPage) 5.2f else 6.1f
        return buildList {
            add(symbolKey(state, weight = 0.9f))
            if (symbolPage) add(lockKey(state, weight = 0.9f))
            add(languageKey(state, weight = 1f))
            add(VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = spaceWeight))
            add(arrowKey("vk.arrow.left", VirtualKeyboardAction.MOVE_LEFT, VirtualKeyIcon.ARROW_LEFT, weight = 0.9f))
            add(arrowKey("vk.arrow.down", VirtualKeyboardAction.MOVE_DOWN, VirtualKeyIcon.ARROW_DOWN, weight = 0.8f))
            add(arrowKey("vk.arrow.right", VirtualKeyboardAction.MOVE_RIGHT, VirtualKeyIcon.ARROW_RIGHT, weight = 0.9f))
            add(inputMethodKey(state, weight = 1f))
        }
    }

    private fun letterRow(chars: String, shifted: Boolean, prefix: String): List<VirtualKey> =
        chars.map { ch ->
            val lower = ch.lowercaseChar()
            val text = if (shifted) lower.uppercaseChar().toString() else lower.toString()
            VirtualKey(
                id = "vk.$prefix.$lower",
                label = text,
                action = VirtualKeyboardAction.CHARACTER,
                text = text,
                weight = 1f,
            )
        }

    private fun tabletLetterRow(chars: String, shifted: Boolean, prefix: String, hints: String): List<VirtualKey> =
        chars.mapIndexed { index, ch ->
            val lower = ch.lowercaseChar()
            val text = if (shifted) lower.uppercaseChar().toString() else lower.toString()
            VirtualKey(
                id = "vk.$prefix.$lower",
                label = text,
                action = VirtualKeyboardAction.CHARACTER,
                text = text,
                weight = 1f,
                hint = hints.getOrNull(index)?.toString().orEmpty(),
                hintCorner = true,
            )
        }

    private fun dualKey(
        id: String,
        normal: String,
        shiftedChar: String,
        shifted: Boolean,
        weight: Float = 1f,
    ): VirtualKey {
        val primary = if (shifted) shiftedChar else normal
        val hint = if (shifted) normal else shiftedChar
        return VirtualKey(
            id = id,
            label = primary,
            action = VirtualKeyboardAction.CHARACTER,
            text = primary,
            weight = weight,
            hint = hint,
        )
    }

    private fun shiftKey(
        id: String,
        weight: Float,
        icon: VirtualKeyIcon = VirtualKeyIcon.NONE,
    ): VirtualKey = VirtualKey(
        id = id,
        label = if (icon == VirtualKeyIcon.NONE) "Shift" else "",
        action = VirtualKeyboardAction.SHIFT,
        weight = weight,
        hint = "中/英",
        hintCorner = true,
        icon = icon,
    )

    private fun backspaceKey(weight: Float): VirtualKey =
        VirtualKey("vk.backspace", "", VirtualKeyboardAction.BACKSPACE, weight = weight, icon = VirtualKeyIcon.BACKSPACE)

    private fun arrowKey(
        id: String,
        action: VirtualKeyboardAction,
        icon: VirtualKeyIcon,
        weight: Float = 1f,
    ): VirtualKey = VirtualKey(id = id, label = "", action = action, weight = weight, icon = icon)

    private fun functionKey(
        id: String,
        label: String,
        action: VirtualKeyboardAction,
        weight: Float = 1f,
        hint: String = "",
        hintCorner: Boolean = false,
    ): VirtualKey = VirtualKey(
        id = id,
        label = label,
        action = action,
        weight = weight,
        hint = hint,
        hintCorner = hintCorner,
    )

    private fun lockKey(state: VirtualKeyboardState, weight: Float): VirtualKey = VirtualKey(
        id = "vk.symbol_lock",
        label = if (state.symbolLocked) "解锁" else "锁定",
        action = VirtualKeyboardAction.TOGGLE_SYMBOL_LOCK,
        weight = weight,
        hint = "符号页",
        hintCorner = true,
    )

    private fun symbolKey(state: VirtualKeyboardState, weight: Float): VirtualKey = VirtualKey(
        id = "vk.symbols",
        label = "符号",
        action = VirtualKeyboardAction.SYMBOLS,
        weight = weight,
        hint = if (state.page == VirtualKeyboardPage.SYMBOLS) "返回" else "",
        hintCorner = true,
    )

    private fun inputMethodKey(state: VirtualKeyboardState, weight: Float): VirtualKey {
        val label = state.inputMethodLabel.ifBlank { "输入法" }
        return VirtualKey(
            id = "vk.input_method",
            label = label,
            action = VirtualKeyboardAction.SWITCH_INPUT_METHOD,
            weight = weight,
            hint = if (label == "输入法") "IME" else "输入法",
            hintCorner = true,
        )
    }

    private fun languageKey(state: VirtualKeyboardState, weight: Float): VirtualKey = VirtualKey(
        id = "vk.language",
        label = state.language.switchLabel,
        action = VirtualKeyboardAction.SWITCH_LANGUAGE,
        weight = weight,
        hint = "语言",
        hintCorner = true,
    )

    private fun windowChromeKey(state: VirtualKeyboardState, weight: Float): VirtualKey = VirtualKey(
        id = "vk.window_chrome",
        label = "窗口控件",
        action = VirtualKeyboardAction.TOGGLE_WINDOW_CHROME,
        weight = weight,
        hint = if (state.windowChromeVisible) "隐藏" else "显示",
        hintCorner = true,
    )
}
