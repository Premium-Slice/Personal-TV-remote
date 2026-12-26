package tvremote.core

import java.text.Normalizer

/**
 * Keeps the box on the TV matching what is typed on the phone. The phone's keyboard can change
 * whole words, so each update removes what no longer matches and types the rest.
 */
class TextSync(private val buttons: CubeButtons, private val apps: CubeApps) {
    private var onTv = ""

    fun update(typed: String) {
        val wanted = plain(typed)
        val same = wanted.commonPrefixWith(onTv).length
        while (onTv.length > same) {
            val count = minOf(onTv.length - same, CubeShell.MAX_DELETES)
            apps.deleteLetters(count)
            onTv = onTv.dropLast(count)
        }
        val added = wanted.drop(same)
        if (added.isEmpty()) return
        // One letter at a time is quicker for a few letters, and one command is quicker for many.
        if (added.length <= FEW_LETTERS) buttons.type(added) else apps.type(added)
        onTv = wanted
    }

    /** Empties the box, including text that was there before. */
    fun clear() {
        apps.clearText()
        onTv = ""
    }

    companion object {
        private const val FEW_LETTERS = 5
        private val ACCENTS = Regex("""\p{M}+""")

        /** The Cube only takes plain characters, so accents and curly quotes are simplified. */
        internal fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(ACCENTS, "")
            .replace('\u2018', '\'').replace('\u2019', '\'').replace('\u201C', '"').replace('\u201D', '"')
            .filter { it in ' '..'~' }
    }
}
