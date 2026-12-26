package tvremote.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A list of streams like Stremio's: add-on names on the left, then rows of which only a few are on screen. */
class FakeStreams(private val streams: List<Stream>, private val rows: Int = 2) : CubeScreen {
    var opened: String? = null
    var reads = 0
    var loadedAfter = 0
    var stuck = false
    private var inList = false
    private var at = 0
    private var top = 0

    override fun readScreen(): List<ScreenItem> {
        val title = ScreenItem("Dune: Part Two (2024)", 60, 80, 700, 140, false)
        if (reads++ < loadedAfter) return listOf(title)
        val filters = listOf(ScreenItem("Comet | ElfHosted | RD", 60, 300, 500, 340, false), ScreenItem("", 50, 290, 510, 350, !inList))
        return listOf(title) + filters + streams.drop(top).take(rows).flatMapIndexed { row, stream ->
            val y = 200 + row * 400
            listOf(
                ScreenItem(stream.name, 820, y, 1700, y + 40, false),
                ScreenItem(stream.text, 820, y + 50, 1700, y + 300, false),
            ) + if (inList && top + row == at) listOf(ScreenItem("", 800, y - 20, 1800, y + 320, true)) else emptyList()
        }
    }

    override fun move(direction: Direction, times: Int) {
        if (stuck) return
        if (!inList) {
            if (direction == Direction.RIGHT) inList = true
            return
        }
        when (direction) {
            Direction.DOWN -> at = (at + times).coerceAtMost(streams.lastIndex)
            Direction.UP -> at = (at - times).coerceAtLeast(0)
            Direction.LEFT -> inList = false
            Direction.RIGHT -> Unit
        }
        top = top.coerceIn((at - rows + 1).coerceAtLeast(0), at)
    }

    override fun openHighlighted() {
        opened = if (inList) streams[at].text else "not a stream"
    }
}

class StreamsTest {
    private val junk = Stream("[RD⚡] Comet 2160p", "📄 NCOP #01.mkv\n📹 hevc • DV • HDR | 🔊 Atmos\n⭐ BluRay REMUX | 🏷 SGF\n💾 3.1 GB")
    private val large = Stream("[RD⚡] Comet 2160p", "📄 Dune.Part.Two.2024.Eng.Fre.Ger.2160p.BluRay.Hybrid.mkv\n💾 78.4 GB")
    private val waiting = Stream("[RD⬇️] Comet 2160p", "📄 Dune.Part.Two.2024.2160p.WEB.mkv\n💾 20 GB")
    private val medium = Stream("[RD+] Torrentio\n4k", "Dune Part Two (2024) 2160p\n👤 89 💾 25.3 GB ⚙️ X")
    private val small = Stream("[RD+] Torrentio\n1080p", "Dune.Part.Two.2024.1080p.WEB.x265.mkv\n👤 12 💾 2,4 GB")
    private val wrong = Stream("[RD+] Torrentio\n1080p", "Dune.2021.1080p.mkv\n💾 9 GB")
    private val all = listOf(junk, large, waiting, medium, small, wrong)

    private fun picker(screen: CubeScreen, title: String = "Dune: Part Two", season: Int? = null, episode: Int? = null) = StreamPicker(screen, title, season, episode) {}

    @Test
    fun readsLabels() {
        assertEquals(listOf(3.1, 78.4, 20.0, 25.3, 2.4, 9.0), all.map { it.gigabytes })
        assertEquals(listOf(2160, 2160, 2160, 2160, 1080, 1080), all.map { it.lines })
        assertEquals(listOf(true, true, false, true, true, true), all.map { it.isReady })
        assertEquals(listOf(false, true, true, true, true, null), all.map { it.fits("Dune: Part Two", null, null) })
        assertEquals("4K, 25.3 GB, ready to play", medium.summary)
        assertTrue(large.isEnglish)
        assertFalse(Stream.isStream("Paul Atreides unites with the Fremen") || Stream.isStream("TorrentsDB RD"))
    }

    @Test
    fun checksEpisodes() {
        fun fits(file: String) = Stream("", file).fits("The Office", 3, 4)
        assertEquals(true, fits("The.Office.US.S03E04.1080p.mkv"))
        assertEquals(true, fits("the office 3x04 720p.avi"))
        assertEquals(false, fits("The.Office.US.S03E05.1080p.mkv"))
        assertNull(fits("The.Office.US.Season.3.1080p 30 GB"), "it doesn't say which episode")
        assertNull(fits("Grief.Counseling.S03E04.mkv"), "it doesn't say which show")
    }

    @Test
    fun scrollsThroughTheListAndOpensTheRightOne() {
        for (wanted in listOf(large, medium, small)) {
            val screen = FakeStreams(all).apply { loadedAfter = 3 }
            val picker = picker(screen)
            assertEquals(all, picker.read())
            assertTrue(picker.open(wanted))
            assertEquals(wanted.text, screen.opened)
        }
    }

    @Test
    fun choosesWhatFitsTheComplaint() {
        val picker = picker(FakeStreams(all)).apply { read() }
        assertEquals(large, picker.choose(StreamWish.ANY, emptySet(), null))
        assertEquals(medium, picker.choose(StreamWish.ANY, setOf(large.text), large))
        assertEquals(small, picker.choose(StreamWish.ANY, emptySet(), small.copy(text = "1080p")))
        assertEquals(medium, picker.choose(StreamWish.SMALLER, setOf(large.text), large))
        assertEquals(small, picker.choose(StreamWish.SMALLER, setOf(large.text, medium.text), medium))
        assertNull(picker.choose(StreamWish.SMALLER, emptySet(), small))
        assertEquals(large, picker.choose(StreamWish.SHARPER, emptySet(), small))
        assertEquals(large, picker.choose(StreamWish.ENGLISH, emptySet(), null))
        assertEquals(waiting, picker.choose(StreamWish.ANY, setOf(large.text, medium.text, small.text), null), "waiting is better than nothing")
        assertEquals(listOf(wrong), picker.options(setOf(large.text, medium.text, small.text, waiting.text)))
    }

    @Test
    fun neverPressesOkOnSomethingElse() {
        val screen = FakeStreams(all).apply { stuck = true }
        val picker = picker(screen)
        val seen = picker.read()
        assertEquals(listOf(junk, large), seen)
        assertFalse(picker.open(assertNotNull(picker.find(large.text))))
        assertNull(screen.opened)
        val empty = FakeStreams(all).apply { loadedAfter = 1000 }
        assertEquals(emptyList(), picker(empty).read())
    }

    @Test
    fun looksOnceBeforePressingOk() {
        val screen = FakeStreams(listOf(large, waiting, junk))
        val picker = StreamPicker(screen, "Dune: Part Two", null, null) {}
        picker.read()
        val before = screen.reads
        assertTrue(picker.open(large))
        assertEquals(large.text, screen.opened)
        assertEquals(1, screen.reads - before)
    }

    @Test
    fun neverPressesOkWhenTheListMoved() {
        val screen = FakeStreams(listOf(large, waiting, junk))
        val picker = StreamPicker(screen, "Dune: Part Two", null, null) {}
        picker.read()
        // Something else moved the highlight after the last look.
        screen.move(Direction.UP, 1)
        assertTrue(picker.open(large))
        assertEquals(large.text, screen.opened)
        screen.stuck = true
        assertTrue(!picker.open(junk))
        assertEquals(large.text, screen.opened)
    }
}
