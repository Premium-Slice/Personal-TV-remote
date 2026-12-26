package tvremote.core

import java.text.Normalizer

/** Live TV channels by name, from lines such as "FOX 10-1" or "FOX / KSAZ 10-1". */
class Channels(text: String = "") {
    val numbers: Map<String, String> = text.lines().mapNotNull { LINE.find(it.trim()) }.associate { match ->
        val (name, main, sub) = match.destructured
        name to listOf(main, sub).filter(String::isNotEmpty).joinToString("-")
    }

    private val byName = numbers.flatMap { (names, number) -> names.split('/').map { plain(it) to number } }.toMap()

    fun find(name: String): String? = byName[plain(name)] ?: byName[plain(name.trim().replace(EXTRA, ""))]

    companion object {
        /** The list that comes with the app. */
        val builtIn: String by lazy {
            Channels::class.java.getResourceAsStream("/tvremote/core/channels.txt")!!.use { it.readBytes().decodeToString().trim() }
        }

        private val LINE = Regex("""^(\S.*?)[\s:=,]+(\d{1,4})(?:[-.](\d{1,3}))?$""")
        internal val EXTRA = Regex("""^(?:live|local)\s+|(\s+(on|channel|tv|live))+$""", RegexOption.IGNORE_CASE)
        private val UNSPOKEN = Regex("""\bthe\b|[^a-z0-9]""")

        internal fun plain(name: String) = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD)
            .replace("+", "plus").replace("&", "and").replace(UNSPOKEN, "")
    }
}
