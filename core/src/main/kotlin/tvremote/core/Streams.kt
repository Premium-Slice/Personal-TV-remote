package tvremote.core

import java.io.IOException
import kotlin.math.abs

/** Something with a text on the Cube's screen. The highlight often has no text of its own. */
data class ScreenItem(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val highlighted: Boolean) {
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2

    fun covers(other: ScreenItem) = other.x in left..right && other.y in top..bottom
}

interface CubeScreen {
    /** What is on screen. Many apps show nothing here, or only while they are paused. */
    fun readScreen(): List<ScreenItem>
    fun move(direction: Direction, times: Int = 1)
    fun openHighlighted()
}

enum class Direction { UP, DOWN, LEFT, RIGHT }

/** What the person wants from another stream. */
enum class StreamWish { ANY, SMALLER, SHARPER, ENGLISH }

/** A stream in Stremio's list, as its add-on describes it. */
data class Stream(val name: String, val text: String) {
    private val all = "$name\n$text"
    val gigabytes: Double? = SIZE.find(text)?.destructured?.let { (amount, unit) ->
        amount.replace(',', '.').toDouble() / if (unit.uppercase().startsWith("M")) 1000 else 1
    }

    /** The number of lines in the picture, such as 1080. */
    val lines: Int? = if (FOUR_K.containsMatchIn(all)) 2160 else LINES.find(all)?.groupValues?.get(1)?.toInt()

    /** A stream that is already on the person's download service starts at once. */
    val isReady = READY.containsMatchIn(name) && !WAITING.containsMatchIn(name)
    val isEnglish = ENGLISH.containsMatchIn(text)
    val summary = listOfNotNull(
        when {
            lines == 2160 -> "4K"
            lines != null -> "${lines}p"
            else -> null
        },
        gigabytes?.let { if (it >= 1) "%.1f GB".format(it) else "%.0f MB".format(it * 1000) },
        if (isReady) "ready to play" else null,
    ).joinToString(", ").ifEmpty { text.lineSequence().first().take(40) }

    /** True if the file is for this title, false if it is for something else, and null if its name doesn't say. */
    fun fits(title: String, season: Int?, episode: Int?): Boolean? {
        if (EXTRA.containsMatchIn(text)) return false
        val numbers = EPISODE.findAll(text).map { match -> match.groupValues.drop(1).filter(String::isNotEmpty).map(String::toInt) }.toList()
        if (episode != null && numbers.isNotEmpty() && listOf(season ?: 1, episode) !in numbers) return false
        if (plain(title) !in plain(text)) return null
        return if (episode != null && numbers.isEmpty()) null else true
    }

    companion object {
        private val SIZE = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*([GM])i?B\b""", RegexOption.IGNORE_CASE)
        private val FOUR_K = Regex("""\b(2160p?|4k|uhd)\b""", RegexOption.IGNORE_CASE)
        private val LINES = Regex("""\b(1440|1080|720|576|480)[pi]?\b""", RegexOption.IGNORE_CASE)
        private val FILE = Regex("""\.(mkv|mp4|avi|m2ts|ts|m4v|webm)\b""", RegexOption.IGNORE_CASE)
        private val READY = Regex("""⚡|\b[A-Z]{2}\+""")
        private val WAITING = Regex("""⏳|⬇|\bdownload\b""", RegexOption.IGNORE_CASE)
        private val EXTRA = Regex("""\b(NCOP|NCED|creditless|sample|trailer|teaser|featurettes?|extras?|bonus|behind the scenes)\b""", RegexOption.IGNORE_CASE)
        private val EPISODE = Regex("""\bS(\d{1,2})[ ._-]?E(\d{1,3})\b|\b(\d{1,2})x(\d{1,3})\b""", RegexOption.IGNORE_CASE)
        private val ENGLISH = Regex("""\b(eng|english|multi|dual)\b|🇬🇧|🇺🇸""", RegexOption.IGNORE_CASE)

        fun isStream(text: String) = SIZE.containsMatchIn(text) || FILE.containsMatchIn(text) || "💾" in text

        private fun plain(text: String) = text.lowercase().replace("&", "and").filter(Char::isLetterOrDigit)
    }
}

/** Reads Stremio's list of streams for one title, chooses from it, and selects a stream. */
class StreamPicker(
    private val screen: CubeScreen,
    val title: String,
    val season: Int?,
    val episode: Int?,
    private val pause: (Long) -> Unit,
) {
    /** In the order of the list, as far as it was read. */
    private var streams = emptyList<Stream>()

    /** What the last look showed, until the highlight moves. */
    private var seen: View? = null

    /** Reads the first few pages, or only as far as the stream with the text [until]. */
    fun read(until: String? = null): List<Stream> {
        streams = emptyList()
        for (attempt in 1..LOAD_CHECKS) {
            pause(1000)
            if (look().streams.isNotEmpty()) break
            if (attempt == LOAD_CHECKS) return emptyList()
        }
        // The add-ons answer one after another, and the first ones move down.
        pause(SETTLE_MILLIS)
        streams = emptyList()
        var view = enter() ?: return streams
        for (page in 2..PAGES) {
            if (until != null && find(until) != null) break
            val known = streams.size
            move(Direction.DOWN, maxOf(view.streams.size, 1))
            view = look()
            if (streams.size == known) break
        }
        return streams
    }

    /** The best stream that isn't in [tried], or null if none is surely right. */
    fun choose(wish: StreamWish, tried: Set<String>, last: Stream?): Stream? {
        val right = streams.filter { it.text !in tried && it.fits(title, season, episode) == true }
        val pool = right.filter { it.isReady }.ifEmpty { right }
        return when (wish) {
            StreamWish.ANY -> pool.firstOrNull { last != null && it.lines == last.lines } ?: pool.firstOrNull()
            StreamWish.SMALLER -> {
                val most = (last?.gigabytes ?: pool.mapNotNull { it.gigabytes }.maxOrNull() ?: return null) * SMALLER
                pool.filter { it.gigabytes != null && it.gigabytes <= most }.maxByOrNull { it.gigabytes!! }
            }
            StreamWish.SHARPER -> pool.filter { last?.lines == null || (it.lines ?: 0) >= last.lines }
                .maxWithOrNull(compareBy({ it.lines ?: 0 }, { it.gigabytes ?: 0.0 }))
            StreamWish.ENGLISH -> pool.firstOrNull { it.isEnglish }
        }
    }

    /** The most likely streams, for the person to choose from. */
    fun options(tried: Set<String>) = streams
        .filter { it.text !in tried && it.fits(title, season, episode) != false }
        .sortedWith(compareByDescending<Stream> { it.fits(title, season, episode) == true }.thenByDescending { it.isReady })
        .distinctBy { it.summary }
        .take(OPTIONS)

    fun find(text: String) = streams.firstOrNull { it.text == text }

    /** Highlights the stream and opens it. It never presses OK on anything else. */
    fun open(stream: Stream): Boolean {
        // The last page that was read says where the highlight is, but only a fresh look may lead to OK.
        var known = seen?.takeIf { it.current != null && it.current != stream }
        repeat(MOVES) {
            val view = known ?: look()
            known = null
            if (view.current == stream) {
                screen.openHighlighted()
                return true
            }
            val from = streams.indexOf(view.current)
            if (from < 0) {
                if (enter() == null) return false
            } else {
                val rows = streams.indexOf(stream) - from
                move(if (rows > 0) Direction.DOWN else Direction.UP, abs(rows))
            }
        }
        return false
    }

    private class View(val streams: List<Stream>, val places: List<ScreenItem>, val highlight: ScreenItem?, val current: Stream?)

    /** The highlight starts beside the list, so this moves it onto the nearest stream. */
    private fun enter(): View? {
        repeat(MOVES) {
            val view = look()
            if (view.current != null) return view
            val from = view.highlight
            val to = view.places.minByOrNull { if (from == null) it.top else abs(it.y - from.y) } ?: return null
            val direction = when {
                from == null -> Direction.RIGHT
                to.left >= from.right -> Direction.RIGHT
                to.right <= from.left -> Direction.LEFT
                to.y > from.y -> Direction.DOWN
                else -> Direction.UP
            }
            move(direction)
        }
        return null
    }

    private fun move(direction: Direction, times: Int = 1) {
        seen = null
        screen.move(direction, times)
        pause(MOVE_MILLIS)
    }

    private fun look(): View {
        val items = screen.readScreen()
        // A highlight that covers most of the screen doesn't say where it is.
        val highlight = items.firstOrNull { it.highlighted && (it.right - it.left).toLong() * (it.bottom - it.top) < LARGEST }
        var name = ""
        val found = mutableListOf<Pair<Stream, ScreenItem>>()
        for (item in items) {
            if (item.text.isBlank()) continue
            if (Stream.isStream(item.text)) found += Stream(name, item.text) to item else name = item.text
        }
        val visible = found.map { it.first }
        streams = (streams + visible).distinctBy { it.text }
        val current = highlight?.let { box -> found.firstOrNull { box.covers(it.second) } }?.first
        return View(visible, found.map { it.second }, highlight, streams.firstOrNull { it.text == current?.text }).also { seen = it }
    }

    private companion object {
        const val LOAD_CHECKS = 10
        const val SETTLE_MILLIS = 2000L

        /** Short, because reading the screen already waits until nothing moves on it. */
        const val MOVE_MILLIS = 100L
        const val PAGES = 6
        const val MOVES = 6
        const val OPTIONS = 3
        const val SMALLER = 0.6
        const val LARGEST = 700_000L
    }
}
