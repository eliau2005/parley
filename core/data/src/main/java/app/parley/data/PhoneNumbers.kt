package app.parley.data

internal object PhoneNumbers {
    private const val PUNCTUATION = "-()./"

    /**
     * One way to write a number, so one person is one party: +972 52-123 4567 becomes 0521234567, and a foreign number
     * keeps its +. Null when [raw] is not a number.
     */
    fun normalize(raw: String?): String? {
        val compact = compact(raw ?: return null)
        if (!isNumber(compact)) return null
        val number = if (compact.startsWith("00")) "+" + compact.drop(2) else compact
        return when {
            number.startsWith("+972") -> "0" + number.drop(4).removePrefix("0")
            // Written without the +. The length tells it from a local number that happens to begin with 972.
            number.startsWith("972") && number.length in 11..12 -> "0" + number.drop(3)
            else -> number
        }
    }

    /** [raw] as a person's name, or null when it is empty or only a number: that is no name at all. */
    fun nameOrNull(raw: String?): String? {
        val name = raw?.filterNot(::isInvisible)?.trim()
        return name?.takeUnless { it.isEmpty() || isNumber(compact(it)) }
    }

    private fun isNumber(compact: String) =
        compact.any { it in '0'..'9' } && compact.withIndex().all { (i, c) -> c in '0'..'9' || c in "*#" || (c == '+' && i == 0) }

    private fun compact(raw: String) = raw.filterNot { it.isWhitespace() || it in PUNCTUATION || isInvisible(it) }

    /** Messengers wrap numbers and names in direction marks, which would make equal ones differ. */
    private fun isInvisible(c: Char) = c.category == CharCategory.FORMAT
}
