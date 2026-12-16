package io.github.archydre.colophon.core.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.regex.Pattern

/**
 * Small helpers that reproduce Python semantics the heuristics were tuned with
 * (the engine started life as a Python program): Unicode-aware regexes, banker's rounding,
 * `str.isupper()`, `Counter.most_common`, `statistics.median` and so on.
 */
object Py {
    /** Android's regex engine (ICU) is already Unicode-aware for \w, \s, \b and \d; the JVM's is not. */
    private val isAndroid: Boolean =
        System.getProperty("java.vm.name").orEmpty().contains("Dalvik", ignoreCase = true) ||
            System.getProperty("java.vendor").orEmpty().contains("Android", ignoreCase = true)

    fun flags(ignoreCase: Boolean = false, dotAll: Boolean = false, multiline: Boolean = false): Int {
        var f = 0
        if (!isAndroid) f = f or Pattern.UNICODE_CHARACTER_CLASS
        if (ignoreCase) f = f or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        if (dotAll) f = f or Pattern.DOTALL
        if (multiline) f = f or Pattern.MULTILINE
        return f
    }
}

/** Compiles a regex with Python-like Unicode semantics. */
fun rx(pattern: String, ignoreCase: Boolean = false, dotAll: Boolean = false, multiline: Boolean = false): Regex =
    Pattern.compile(pattern, Py.flags(ignoreCase, dotAll, multiline)).toRegex()

/** Python's `re.match`: anchored at the start, not at the end. */
fun Regex.pyMatch(s: CharSequence): MatchResult? = matchAt(s, 0)

/** Python's `re.fullmatch`. */
fun Regex.pyFull(s: CharSequence): MatchResult? = matchEntire(s)

/** Python's `re.search`. */
fun Regex.pySearch(s: CharSequence): MatchResult? = find(s)

fun Regex.matches0(s: CharSequence): Boolean = pyMatch(s) != null

/** Group by number, or null when the group did not take part in the match (Python's None). */
fun MatchResult.g(i: Int): String? = groups[i]?.value

fun MatchResult.g(name: String): String? = (groups as? MatchNamedGroupCollection)?.get(name)?.value

/** Python's `round(x)` (half to even). */
fun pyRound(x: Double): Double = Math.rint(x)

/** Python's `round(x, n)`: correctly rounded from the exact binary value, half to even. */
fun pyRound(x: Double, n: Int): Double =
    if (x.isNaN() || x.isInfinite()) x else BigDecimal(x).setScale(n, RoundingMode.HALF_EVEN).toDouble()

private val WS = rx("\\s+")

/** Python's `str.split()` with no arguments. */
fun String.pySplit(): List<String> = WS.split(this.trim()).filter { it.isNotEmpty() }

/** Python's `str.strip()` (Unicode whitespace). */
fun String.pyStrip(): String = pyLstrip().pyRstrip()
fun String.pyLstrip(): String { var i = 0; while (i < length && isPyWhitespace(this[i])) i++; return substring(i) }
fun String.pyRstrip(): String { var j = length; while (j > 0 && isPyWhitespace(this[j - 1])) j--; return substring(0, j) }
fun String.pyStrip(chars: String): String = trim { it in chars }
fun String.pyRstrip(chars: String): String = trimEnd { it in chars }
fun String.pyLstrip(chars: String): String = trimStart { it in chars }

fun isPyWhitespace(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\u000c' ||
        c == '\u001c' || c == '\u001d' || c == '\u001e' || c == '\u001f' || c == '\u0085' ||
        Character.isSpaceChar(c)

/** `str.isspace()`-free blank test: Python's `not s.strip()`. */
fun String.isBlankPy(): Boolean = all { isPyWhitespace(it) }

/** Python's `str.isupper()`: at least one cased character and no lowercase ones. */
fun String.isUpperPy(): Boolean {
    var cased = false
    for (c in this) {
        if (Character.isLowerCase(c) || Character.isTitleCase(c)) return false
        if (Character.isUpperCase(c)) cased = true
    }
    return cased
}

fun String.isDigitPy(): Boolean = isNotEmpty() && all { Character.isDigit(it) }

/** Python's `str.capitalize()`. */
fun String.pyCapitalize(): String =
    if (isEmpty()) this else substring(0, 1).uppercase() + substring(1).lowercase()

fun Char.isUpperPy(): Boolean = Character.isUpperCase(this)

fun String.endsWithAny(vararg s: String): Boolean = s.any { endsWith(it) }
fun String.startsWithAny(vararg s: String): Boolean = s.any { startsWith(it) }
fun String.endsWithAnyChar(chars: String): Boolean = isNotEmpty() && last() in chars

/** `statistics.median`. */
fun median(xs: List<Double>): Double {
    require(xs.isNotEmpty())
    val s = xs.sorted()
    val n = s.size
    return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
}

/** Insertion-ordered counter with Python's `most_common` tie-breaking (first seen wins). */
class Counter<K> : Iterable<Map.Entry<K, Int>> {
    private val m = LinkedHashMap<K, Int>()
    operator fun get(k: K): Int = m[k] ?: 0
    operator fun set(k: K, v: Int) { m[k] = v }
    fun add(k: K, n: Int = 1) { m[k] = (m[k] ?: 0) + n }
    fun mostCommon(): K? {
        var best: K? = null
        var bestN = Int.MIN_VALUE
        for ((k, v) in m) if (v > bestN) { best = k; bestN = v }
        return best
    }
    fun mostCommonEntry(): Pair<K, Int>? = mostCommon()?.let { it to m[it]!! }
    val size: Int get() = m.size
    fun isEmpty() = m.isEmpty()
    fun clear() = m.clear()
    fun keys(): Set<K> = m.keys
    override fun iterator(): Iterator<Map.Entry<K, Int>> = m.entries.iterator()
}

fun <K> counterOf(items: Iterable<K>): Counter<K> = Counter<K>().also { c -> items.forEach { c.add(it) } }

/** Escapes `&`, `<` and `>` (Python's `html.escape(s, quote=False)`). */
fun escapeHtml(s: String): String = buildString(s.length) {
    for (c in s) when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        else -> append(c)
    }
}

/** Python's `html.escape(s)` (quotes too). */
fun escapeAttr(s: String): String = escapeHtml(s).replace("\"", "&quot;").replace("'", "&#x27;")

/** Python's `html.unescape`. */
fun unescapeHtml(s: String): String =
    if ('&' !in s) s else org.jsoup.parser.Parser.unescapeEntities(s, false)

private val TAGS = Regex("<[^>]+>")
fun stripTags(h: String): String = TAGS.replace(h, "")
