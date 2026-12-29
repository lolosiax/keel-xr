package moe.lolosia.keelxr.ui.ime

/**
 * Unicode 符号大全分类；第一项“常用”为默认页，其余为手机输入法常见分类。
 * 每个分类最多取 32 个符号，按 8 列 4 行在键盘区域排布。
 */
enum class SymbolCategory(val title: String, private val rawSymbols: String) {
    COMMON(
        "常用",
        "， 。 ！ ？ 、 ； ： “ ” ‘ ’ （ ） 【 】 《 》 … — ～ · @ # % & * + - / = _ |",
    ),
    EMOTION(
        "表情",
        "☺ ☻ ☹ ☼ ☀ ☁ ☂ ☃ ♠ ♣ ♥ ♦ ♪ ♫ ♬ ♭ ♮ ♯ ★ ☆ ✦ ✧ ❀ ✿ ❁ ❂ ❄ ❅ ❆ ✨ ⚡ ☮",
    ),
    PUNCTUATION(
        "标点",
        "， 。 、 ； ： ？ ！ … — ～ · 「 」 『 』 （ ） 【 】 《 》 〈 〉 〔 〕 “ ” ‘ ’ ＂ ＇ 〃",
    ),
    MATH(
        "数学",
        "＋ － × ÷ ＝ ≠ ≈ ≤ ≥ ± ∞ ∑ ∏ √ ∫ ∮ ∠ ⊥ ∥ ∽ ∈ ∉ ⊂ ⊃ ∪ ∩ ∧ ∨ ¬ ° ′ ″",
    ),
    ARROWS(
        "箭头",
        "← ↑ → ↓ ↔ ↕ ↖ ↗ ↘ ↙ ⇐ ⇑ ⇒ ⇓ ⇔ ⇕ ↺ ↻ ⟵ ⟶ ⟷ ⟸ ⟹ ⟺ ⟼ ⇄ ⇅ ⇆ ⇇ ⇈ ⇉ ⇊",
    ),
    CURRENCY(
        "货币",
        "¥ $ € £ ₽ ₹ ₩ ₫ ₴ ₦ ₱ ฿ ₺ ₼ ₾ ₿ ¢ ¤ ₠ ₡ ₢ ₣ ₤ ₥ ₧ ₨ ₪ ₭ ₮ ₯ ₰ ₲",
    ),
    SHAPES(
        "图形",
        "■ □ ▲ △ ▼ ▽ ◆ ◇ ○ ● ◎ ◉ ★ ☆ ✓ ✔ ✕ ✖ ✗ ✘ ✙ ✚ ✛ ✜ ✝ ✞ ✟ ✠ ✡ ✢ ✣ ✤",
    ),
    OTHER(
        "其他",
        "© ® ™ § ¶ † ‡ • ‰ ‱ ※ ℃ ℉ № ℡ ℅ ㎎ ㎏ ㎜ ㎝ ㎞ ㎡ ㏄ ① ② ③ ④ ⑤ ⑥ ⑦ ⑧ ⑨",
    );

    val symbols: List<String> = rawSymbols.trim().split(' ').filter { it.isNotEmpty() }.take(32)
}
