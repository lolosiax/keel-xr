package moe.lolosia.keelxr.ui.ime

/** Windows 11 OSK 风格的 Android 式键盘布局：字母页与数字/符号页。 */
object VirtualKeyboardLayout {

    fun rows(page: VirtualKeyboardPage, shifted: Boolean): List<List<VirtualKey>> = when (page) {
        VirtualKeyboardPage.LETTERS -> listOf(
            letterRow("qwertyuiop", shifted, "letter.r1"),
            letterRow("asdfghjkl", shifted, "letter.r2"),
            listOf(shiftKey()) +
                letterRow("zxcvbnm", shifted, "letter.r3") +
                listOf(backspaceKey()),
            bottomRow(switchLabel = "?123"),
        )
        VirtualKeyboardPage.SYMBOLS -> listOf(
            symbolRow("1234567890", "sym.r1"),
            symbolRow("-_=+()/:;'", "sym.r2"),
            symbolRow("!@#$%&*?\"", "sym.r3") + listOf(backspaceKey()),
            bottomRow(switchLabel = "ABC"),
        )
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

    private fun symbolRow(chars: String, prefix: String): List<VirtualKey> =
        chars.mapIndexed { index, ch ->
            VirtualKey(
                id = "vk.$prefix.$index",
                label = ch.toString(),
                action = VirtualKeyboardAction.CHARACTER,
                text = ch.toString(),
                weight = 1f,
            )
        }

    private fun shiftKey(): VirtualKey =
        VirtualKey("vk.shift", "Shift", VirtualKeyboardAction.SHIFT, weight = 1.5f)

    private fun backspaceKey(): VirtualKey =
        VirtualKey("vk.backspace", "退格", VirtualKeyboardAction.BACKSPACE, weight = 1.5f)

    private fun enterKey(): VirtualKey =
        VirtualKey("vk.enter", "回车", VirtualKeyboardAction.ENTER, weight = 1.5f)

    private fun spaceKey(): VirtualKey =
        VirtualKey("vk.space", "空格", VirtualKeyboardAction.SPACE, text = " ", weight = 4.2f)

    private fun commaKey(): VirtualKey =
        VirtualKey("vk.comma", "，", VirtualKeyboardAction.CHARACTER, text = "，", weight = 1f)

    private fun periodKey(): VirtualKey =
        VirtualKey("vk.period", "。", VirtualKeyboardAction.CHARACTER, text = "。", weight = 1f)

    private fun switchPageKey(label: String): VirtualKey =
        VirtualKey(id = "vk.page", label = label, action = VirtualKeyboardAction.SWITCH_PAGE, weight = 1.4f)

    private fun bottomRow(switchLabel: String): List<VirtualKey> = listOf(
        switchPageKey(switchLabel),
        commaKey(),
        spaceKey(),
        periodKey(),
        enterKey(),
    )
}
