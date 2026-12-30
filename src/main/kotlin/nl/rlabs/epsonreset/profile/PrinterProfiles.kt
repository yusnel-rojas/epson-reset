package nl.rlabs.epsonreset.profile

/**
 * Which [PrinterProfile] a printer gets.
 *
 * Adding a deviation is two steps: write a subclass of [PrinterProfile] (or of another profile, to
 * inherit a line's or a series' behaviour), and add one [Rule] to [RULES]. The most specific rule
 * that matches wins — a model over a series over a line — and a printer nothing matches gets
 * [generic].
 */
object PrinterProfiles {

    /** The behaviour of every printer without a profile of its own. */
    val generic = PrinterProfile()

    /** How much of the range a rule covers. Declared most specific first; that order is the precedence. */
    enum class Scope { MODEL, SERIES, LINE }

    class Rule private constructor(
        val scope: Scope,
        private val matches: (String) -> Boolean,
        private val create: () -> PrinterProfile,
    ) {
        /** One instance per rule: a profile holds no per-printer state, so it can be shared. */
        val profile: PrinterProfile by lazy(create)

        fun matches(names: List<String>): Boolean = names.any(matches)

        companion object {
            /** One exact model, e.g. `ET-2825`. */
            fun model(name: String, create: () -> PrinterProfile): Rule {
                val wanted = normalise(name)
                return Rule(Scope.MODEL, { it == wanted }, create)
            }

            /**
             * A series, e.g. `TS5300` for everything a "TS5300 series" printer calls itself, or
             * `ET-2820` for ET-2820 through ET-2829. A series covers the names that extend it and
             * the names that differ from it only in the final digit — the same two shapes
             * [nl.rlabs.epsonreset.db.ModelClass.members] uses to expand a family name.
             */
            fun series(name: String, create: () -> PrinterProfile): Rule {
                val wanted = normalise(name)
                val stem = wanted.dropLast(1)
                val numbered = wanted.takeLast(2).all(Char::isDigit)
                return Rule(
                    Scope.SERIES,
                    { it.startsWith(wanted) || (numbered && it.length == wanted.length && it.startsWith(stem)) },
                    create,
                )
            }

            /** A whole product line, by pattern, e.g. `Regex("^ET-")`. Matched against the normalised name. */
            fun line(pattern: Regex, create: () -> PrinterProfile): Rule =
                Rule(Scope.LINE, { pattern.containsMatchIn(it) }, create)
        }
    }

    /**
     * The registered deviations. Empty: every printer is generic until one is shown not to be.
     *
     * ```
     * Rule.model("ET-2825") { Et2825() },
     * Rule.series("TS5300") { Ts5300Series() },
     * Rule.line(Regex("^ET-")) { EcoTank() },
     * ```
     */
    private val RULES: List<Rule> = emptyList()

    /**
     * The profile for a printer known by any of [names] — the database model, and what the printer
     * calls itself. Either may be missing, and they may disagree (a unit and its family name), so
     * every name is tried at each scope before a wider scope is considered.
     */
    fun resolve(vararg names: String?): PrinterProfile = resolve(names.toList(), RULES)

    /** The same against an explicit rule list, which is how tests register a profile. */
    internal fun resolve(names: List<String?>, rules: List<Rule>): PrinterProfile {
        val known = names.filterNotNull().map(::normalise).filter { it.isNotEmpty() }
        if (known.isEmpty()) return generic

        for (scope in Scope.entries) {
            rules.firstOrNull { it.scope == scope && it.matches(known) }?.let { return it.profile }
        }
        return generic
    }

    /** Upper case, without the maker's name or a trailing "series" — `EPSON ET-2820 Series` is `ET-2820`. */
    internal fun normalise(name: String): String = name.uppercase()
        .replace(MAKER, "")
        .replace(SERIES_WORD, "")
        .trim()

    private val MAKER = Regex("""^\s*(CANON|EPSON)\s+""")
    private val SERIES_WORD = Regex("""\s+SERIES\s*$""")
}
