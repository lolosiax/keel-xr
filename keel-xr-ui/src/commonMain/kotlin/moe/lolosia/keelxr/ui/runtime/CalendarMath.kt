package moe.lolosia.keelxr.ui.runtime

/** 月历所需的公历日期计算；只处理 `YYYY-MM-DD` 文本，不依赖平台日期 API。 */
internal object CalendarMath {

    data class Date(val year: Int, val month: Int, val day: Int)

    fun parse(value: String): Date? {
        val parts = value.trim().split('-')
        if (parts.size != 3) return null
        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null
        if (year !in 1900..2200 || month !in 1..12 || day !in 1..daysInMonth(year, month)) return null
        return Date(year, month, day)
    }

    fun format(year: Int, month: Int, day: Int): String {
        val m = month.toString().padStart(2, '0')
        val d = day.toString().padStart(2, '0')
        return "$year-$m-$d"
    }

    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        else -> if (isLeap(year)) 29 else 28
    }

    fun isLeap(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    /** 当月 1 日是周几：周一 = 0，周日 = 6。 */
    fun weekdayOfFirst(year: Int, month: Int): Int {
        val days = daysFromCivil(year, month, 1)
        return (((days + 3) % 7 + 7) % 7).toInt()
    }

    fun shift(year: Int, month: Int, delta: Int): Date {
        val total = year * 12 + (month - 1) + delta
        val nextYear = total / 12
        val nextMonth = total % 12 + 1
        return Date(nextYear, nextMonth, 1)
    }

    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        var y = year.toLong()
        if (month <= 2) y -= 1
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }
}
