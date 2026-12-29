package moe.lolosia.keelxr.ui.ime

/**
 * 微软 Windows 11 OSK 风格的两套虚拟键盘布局：
 * - 传统：五排密排，带数字行、功能键与方向键，标准键为方形；
 * - 平板：四排触屏布局，键更宽更高、圆角更大，数字作为字母键角标，&123 切换符号页。
 * 行权重和统一为传统 15.5、平板 11.6，几何层按截图测量比例换算为标准键宽与间隙。
 */
object VirtualKeyboardLayout {

    fun rows(state: VirtualKeyboardState): List<VirtualKeyboardRow> = when (state.page) {
        VirtualKeyboardPage.LETTERS -> letterRows(state)
        VirtualKeyboardPage.SYMBOLS -> symbolRows(state)
    }

    private fun letterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> = when (state.variant) {
        VirtualKeyboardVariant.TRADITIONAL -> traditionalLetterRows(state)
        VirtualKeyboardVariant.TABLET -> tabletLetterRows(state)
    }

    private fun symbolRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> = when (state.variant) {
        VirtualKeyboardVariant.TRADITIONAL -> traditionalSymbolRows(state)
        VirtualKeyboardVariant.TABLET -> tabletSymbolRows(state)
    }

    private fun traditionalLetterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val shifted = state.shifted
        return listOf(
            // 数字行在微软传统布局中高度约为主键的 0.70（OpenCV 测量 73 / 106 px）
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.esc", "Esc", VirtualKeyboardAction.ESCAPE, weight = 1f),
                    dualKey("vk.digit.`", "`", "~", shifted),
                    dualKey("vk.digit.1", "1", "!", shifted),
                    dualKey("vk.digit.2", "2", "@", shifted),
                    dualKey("vk.digit.3", "3", "#", shifted),
                    dualKey("vk.digit.4", "4", "$", shifted),
                    dualKey("vk.digit.5", "5", "%", shifted),
                    dualKey("vk.digit.6", "6", "^", shifted),
                    dualKey("vk.digit.7", "7", "&", shifted),
                    dualKey("vk.digit.8", "8", "*", shifted),
                    dualKey("vk.digit.9", "9", "(", shifted),
                    dualKey("vk.digit.0", "0", ")", shifted),
                    dualKey("vk.digit.-", "-", "_", shifted),
                    dualKey("vk.digit.=", "=", "+", shifted),
                    backspaceKey(weight = 1.5f),
                ),
                heightScale = 0.70f,
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.tab", "Tab", VirtualKeyboardAction.TAB, weight = 1.5f),
                    *letterRow("qwertyuiop", shifted, "letter.r1").toTypedArray(),
                    dualKey("vk.sym.[", "[", "{", shifted),
                    dualKey("vk.sym.]", "]", "}", shifted),
                    dualKey("vk.sym.\\", "\\", "|", shifted),
                    functionKey("vk.delete", "Del", VirtualKeyboardAction.DELETE, weight = 1f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.caps", "Caps", VirtualKeyboardAction.CAPS_LOCK, weight = 2f),
                    *letterRow("asdfghjkl", shifted, "letter.r2").toTypedArray(),
                    dualKey("vk.sym.;", ";", ":", shifted),
                    dualKey("vk.sym.'", "'", "\"", shifted),
                    functionKey("vk.enter", "回车", VirtualKeyboardAction.ENTER, weight = 2.5f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    shiftKey("vk.shift.left", weight = 2.5f),
                    *letterRow("zxcvbnm", shifted, "letter.r3").toTypedArray(),
                    dualKey("vk.sym.,", ",", "<", shifted),
                    dualKey("vk.sym..", ".", ">", shifted),
                    dualKey("vk.sym./", "/", "?", shifted),
                    arrowKey("vk.arrow.up", VirtualKeyboardAction.MOVE_UP, VirtualKeyIcon.ARROW_UP),
                    shiftKey("vk.shift.right", weight = 2f),
                ),
            ),
            VirtualKeyboardRow(keys = traditionalBottomRow(state, pageLabel = "Fn", pageHint = "符号")),
        )
    }

    private fun tabletLetterRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val shifted = state.shifted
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
                    dualKey("vk.sym.,", ",", "<", shifted),
                    dualKey("vk.sym..", ".", ">", shifted),
                    dualKey("vk.sym.?", "?", "/", shifted),
                    shiftKey("vk.shift.right", weight = 0.8f, icon = VirtualKeyIcon.SHIFT),
                ),
            ),
            VirtualKeyboardRow(keys = tabletBottomRow(state, pageLabel = "&123", pageHint = "")),
        )
    }

    private fun traditionalSymbolRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> {
        val shifted = state.shifted
        return listOf(
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.esc", "Esc", VirtualKeyboardAction.ESCAPE, weight = 1f),
                    dualKey("vk.digit.`", "`", "~", shifted),
                    dualKey("vk.digit.1", "1", "!", shifted),
                    dualKey("vk.digit.2", "2", "@", shifted),
                    dualKey("vk.digit.3", "3", "#", shifted),
                    dualKey("vk.digit.4", "4", "$", shifted),
                    dualKey("vk.digit.5", "5", "%", shifted),
                    dualKey("vk.digit.6", "6", "^", shifted),
                    dualKey("vk.digit.7", "7", "&", shifted),
                    dualKey("vk.digit.8", "8", "*", shifted),
                    dualKey("vk.digit.9", "9", "(", shifted),
                    dualKey("vk.digit.0", "0", ")", shifted),
                    dualKey("vk.digit.-", "-", "_", shifted),
                    dualKey("vk.digit.=", "=", "+", shifted),
                    backspaceKey(weight = 1.5f),
                ),
                heightScale = 0.70f,
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.tab", "Tab", VirtualKeyboardAction.TAB, weight = 1.5f),
                    *symbolKeys("!@#$%^&*()_+/", "symbol.r1").toTypedArray(),
                    functionKey("vk.delete", "Del", VirtualKeyboardAction.DELETE, weight = 1f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    functionKey("vk.symbol.return", "ABC", VirtualKeyboardAction.SWITCH_PAGE, weight = 2f),
                    *symbolKeys(";:\"'<>.,?[]", "symbol.r2").toTypedArray(),
                    functionKey("vk.enter", "回车", VirtualKeyboardAction.ENTER, weight = 2.5f),
                ),
            ),
            VirtualKeyboardRow(
                keys = listOf(
                    shiftKey("vk.shift.left", weight = 2.5f),
                    *symbolKeys("{}|~`^+-=*", "symbol.r3").toTypedArray(),
                    arrowKey("vk.arrow.up", VirtualKeyboardAction.MOVE_UP, VirtualKeyIcon.ARROW_UP),
                    shiftKey("vk.shift.right", weight = 2f),
                ),
            ),
            VirtualKeyboardRow(keys = traditionalBottomRow(state, pageLabel = "ABC", pageHint = "")),
        )
    }

    private fun tabletSymbolRows(state: VirtualKeyboardState): List<VirtualKeyboardRow> = listOf(
        VirtualKeyboardRow(
            keys = listOf(
                *symbolKeys("1234567890", "symbol.num").toTypedArray(),
                backspaceKey(weight = 1.6f),
            ),
        ),
        VirtualKeyboardRow(
            keys = listOf(
                *symbolKeys("!@#$%^&*(", "symbol.r1").toTypedArray(),
                singleSymbolKey("vk.symbol.)", ")"),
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
                functionKey("vk.symbol.return", "ABC", VirtualKeyboardAction.SWITCH_PAGE, weight = 0.8f),
                *symbolKeys("-=_+[]{}", "symbol.r2").toTypedArray(),
                singleSymbolKey("vk.symbol.|", "|"),
                singleSymbolKey("vk.symbol.\\", "\\"),
                functionKey("vk.delete", "Del", VirtualKeyboardAction.DELETE, weight = 0.8f),
            ),
        ),
        VirtualKeyboardRow(keys = tabletBottomRow(state, pageLabel = "ABC", pageHint = "")),
    )

    private fun traditionalBottomRow(
        state: VirtualKeyboardState,
        pageLabel: String,
        pageHint: String,
    ): List<VirtualKey> = listOf(
        functionKey("vk.ctrl.left", "Ctrl", VirtualKeyboardAction.MODIFIER, weight = 1f),
        functionKey("vk.page", pageLabel, VirtualKeyboardAction.SWITCH_PAGE, weight = 1f, hint = pageHint, hintCorner = true),
        inputMethodKey(state, weight = 1f),
        functionKey("vk.alt.left", "Alt", VirtualKeyboardAction.MODIFIER, weight = 1f),
        VirtualKey("vk.voice", "", VirtualKeyboardAction.VOICE, weight = 1f, icon = VirtualKeyIcon.MIC),
        VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = 4.5f),
        functionKey("vk.alt.right", "Alt", VirtualKeyboardAction.MODIFIER, weight = 1f),
        functionKey("vk.ctrl.right", "Ctrl", VirtualKeyboardAction.MODIFIER, weight = 1f),
        arrowKey("vk.arrow.left", VirtualKeyboardAction.MOVE_LEFT, VirtualKeyIcon.ARROW_LEFT),
        arrowKey("vk.arrow.down", VirtualKeyboardAction.MOVE_DOWN, VirtualKeyIcon.ARROW_DOWN),
        arrowKey("vk.arrow.right", VirtualKeyboardAction.MOVE_RIGHT, VirtualKeyIcon.ARROW_RIGHT),
        languageKey(state, weight = 1f),
    )

    private fun tabletBottomRow(
        state: VirtualKeyboardState,
        pageLabel: String,
        pageHint: String,
    ): List<VirtualKey> = listOf(
        functionKey("vk.page", pageLabel, VirtualKeyboardAction.SWITCH_PAGE, weight = 0.95f, hint = pageHint, hintCorner = true),
        functionKey("vk.ctrl.left", "Ctrl", VirtualKeyboardAction.MODIFIER, weight = 0.9f),
        VirtualKey("vk.voice", "", VirtualKeyboardAction.VOICE, weight = 0.85f, icon = VirtualKeyIcon.MIC),
        languageKey(state, weight = 1f),
        inputMethodKey(state, weight = 1f),
        VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = 5.2f),
        arrowKey("vk.arrow.left", VirtualKeyboardAction.MOVE_LEFT, VirtualKeyIcon.ARROW_LEFT, weight = 0.85f),
        arrowKey("vk.arrow.right", VirtualKeyboardAction.MOVE_RIGHT, VirtualKeyIcon.ARROW_RIGHT, weight = 0.85f),
    )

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

    private fun symbolKeys(chars: String, prefix: String): List<VirtualKey> =
        chars.mapIndexed { index, ch -> singleSymbolKey("vk.$prefix.$index", ch.toString()) }

    private fun singleSymbolKey(id: String, ch: String): VirtualKey =
        VirtualKey(id = id, label = ch, action = VirtualKeyboardAction.CHARACTER, text = ch, weight = 1f)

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
}
