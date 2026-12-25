package app.parley.data

import android.telephony.PhoneNumberUtils

private const val ISRAEL = "IL"

/**
 * One way to write a number, so that one person is one party. [home] is the country whose people write their numbers without a
 * country code: see [homeCountry]. Until it is known, numbers are read as in Israel, where Parley began.
 *
 * At home in Israel, +972 52-123 4567 becomes 0521234567 and other numbers keep their country code. Everywhere else every
 * number gets its country code, so 07911 123456 becomes +447911123456. What is not a valid number stays as it was written.
 */
internal class PhoneNumbers(home: String?) {
    private val home = home ?: ISRAEL
    private val isIsrael = this.home == ISRAEL

    /** Null when [raw] is not a number. */
    fun normalize(raw: String?): String? {
        val compact = compact(raw ?: return null)
        if (!isNumber(compact)) return null
        val number = if (compact.startsWith("00")) "+" + compact.drop(2) else compact
        return when {
            isIsrael && number.startsWith("+972") -> "0" + number.drop(4).removePrefix("0")
            // Written without the +. The length tells it from a local number that happens to begin with 972.
            isIsrael && number.startsWith("972") && number.length in 11..12 -> "0" + number.drop(3)
            number.startsWith("+") || !isIsrael -> withCountry(number, home) ?: number
            else -> number
        }
    }

    /**
     * What a number already in the library is written as now. It may have been stored before [home] was known, when +972 52…
     * became 052…, so one that looks Israeli can be from here or from there. When it is valid here too, only a number that
     * [isInContacts] decides, and without one it stays as it is: two people must never become one on a guess.
     */
    fun renew(stored: String, isInContacts: (String) -> Boolean = { false }): String {
        if (isIsrael || !ISRAELI.matches(stored)) return normalize(stored) ?: stored
        val here = withCountry(stored, home)
        val inIsrael = "+972" + stored.drop(1)
        if (here == null) return inIsrael
        return listOf(here, inIsrael).singleOrNull(isInContacts) ?: stored
    }

    companion object {
        private const val PUNCTUATION = "-()./"
        private const val SHORTEST = 7
        private const val ENOUGH = 3

        /** By its shape, as Android does not know every number that is in use: that it calls one invalid proves nothing. */
        private val ISRAELI = Regex("0([23489]\\d{7}|[57]\\d{8})")

        /** [raw] as a person's name, or null when it is empty or only a number: that is no name at all. */
        fun nameOrNull(raw: String?): String? {
            val name = raw?.filterNot(::isInvisible)?.trim()
            return name?.takeUnless { it.isEmpty() || isNumber(compact(it)) }
        }

        /**
         * The country people here write numbers for: that of the SIM card ([simCountry]), if most of the [numbers] without a country
         * code are valid there. A card bought on a journey does not pass, because the numbers at hand are still those from home.
         * Null when that is not clear.
         */
        fun homeCountry(simCountry: String?, numbers: Collection<String>): String? {
            val sim = simCountry?.uppercase()?.takeIf { it.length == 2 } ?: return null
            val local = numbers.map(::compact).filter { n -> n.length >= SHORTEST && n.all { it in '0'..'9' } && !n.startsWith("00") }.distinct()
            val israeli = local.count(ISRAELI::matches)
            val here = if (sim == ISRAEL) israeli else local.count { withCountry(it, sim) != null }
            if (here < ENOUGH || here * 2 <= local.size) return null
            return sim.takeIf { sim == ISRAEL || here > israeli }
        }

        /** As +447911123456, or null when it is not a valid number. Short numbers such as 100 and *2700 are none. */
        private fun withCountry(number: String, country: String): String? =
            if (number.length < SHORTEST || number.removePrefix("+").any { it !in '0'..'9' }) null
            else PhoneNumberUtils.formatNumberToE164(number, country)

        private fun isNumber(compact: String) =
            compact.any { it in '0'..'9' } && compact.withIndex().all { (i, c) -> c in '0'..'9' || c in "*#" || (c == '+' && i == 0) }

        private fun compact(raw: String) = raw.filterNot { it.isWhitespace() || it in PUNCTUATION || isInvisible(it) }

        /** Messengers wrap numbers and names in direction marks, which would make equal ones differ. */
        private fun isInvisible(c: Char) = c.category == CharCategory.FORMAT
    }
}

/** Remembers [PhoneNumbers.homeCountry]: once known it stays, so that a journey does not change how numbers are read. */
internal interface HomeCountry {
    suspend fun get(): String?
    suspend fun set(country: String)
}
