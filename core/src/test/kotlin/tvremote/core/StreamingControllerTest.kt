package tvremote.core

import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StreamingControllerTest {
    private val log = mutableListOf<String>()
    private var time = 0L
    private var front = "launcher"
    private var playback: Playback? = null
    private val plays = mutableMapOf<String, Playback?>()
    private var listing: Listing? = null
    private var offline = false
    private var abroad = listOf<Source>()
    private val asked = mutableListOf<Pair<Action.WatchTitle, String?>>()
    private var vpn = VpnState.ON
    private val large = Stream("[RD⚡] Comet", "Dune.Part.Two.2024.2160p.mkv\n💾 60 GB")
    private val small = Stream("[RD⚡] Comet", "Dune.Part.Two.2024.1080p.mkv\n💾 5 GB")
    private var streams = FakeStreams(listOf(large, small))

    private inline fun <reified T> idle(): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        if (method.returnType == Boolean::class.java) true else null
    } as T

    private val apps = object : CubeApps by idle<CubeApps>() {
        override fun openLink(source: Source) {
            log += source.link.substringAfterLast('/')
            front = source.place.app
            playback = plays[source.link]
        }
        override fun openTitle(title: Title, season: Int?, episode: Int?) { log += "stremio ${title.id} $season $episode"; front = CubeShell.STREMIO }
        override fun searchStremio(title: String) { log += "search $title"; front = CubeShell.STREMIO }
        override fun nowPlaying() = NowPlaying(front, playback)
        override fun appInFront() = front
        override fun vpnState() = vpn
        override fun installedApps() = emptySet<String>()
    }
    private val controller = Controller(
        hub = object : Hub { override fun send(code: TvCode) = Unit },
        buttons = idle<CubeButtons>(),
        apps = apps,
        findTitle = { wanted ->
            when (wanted.title) {
                "Dune: Part Two" -> Title("tt15239678", Kind.MOVIE, "Dune: Part Two", "2024")
                "The Office" -> Title("tt0386676", Kind.SERIES, "The Office", "2005")
                else -> null
            }
        },
        videos = idle<Videos>(),
        streaming = object : Streaming {
            override fun find(wanted: Action.WatchTitle, episodeName: String?): Listing? {
                asked += wanted to episodeName
                if (offline) throw IOException("no internet")
                return listing
            }
            override fun elsewhere(listing: Listing, place: Place) = abroad.asSequence()
        },
        screen = object : CubeScreen {
            override fun readScreen() = streams.readScreen()
            override fun move(direction: Direction, times: Int) = streams.move(direction, times)
            override fun openHighlighted() = streams.openHighlighted()
        },
        guide = idle<CubeGuide>(),
        pause = { time += it },
        now = { time },
    )

    private fun hbo(id: String, title: String, second: Int = 60) =
        Source(Place.HBO_MAX, "https://play.hbomax.com/video/watch/$id").also { plays[it.link] = Playback(title, second) }

    private val asl = hbo("asl", "The Sorting Hat (with ASL), Harry Potter (with ASL)", 367)
    private val regular = hbo("regular", "The Sorting Hat, Harry Potter", 221)
    private val potter = Listing("ts1", "Harry Potter", Kind.SERIES, 2026, 1, 2, listOf(asl))
    private val prime = Source(Place.PRIME_VIDEO, "https://app.primevideo.com/detail?gti=amzn1.dv.gti.1")

    @Test
    fun opensTheFirstServiceAndOffersTheOthers() {
        listing = Listing("tm1", "Dune: Part Two", Kind.MOVIE, 2024, null, null, listOf(hbo("dune", "Dune: Part Two"), prime))
        val outcome = assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("dune 2")))
        assertEquals("Playing Dune: Part Two on HBO Max", outcome.message)
        assertEquals(listOf("Watch on Prime Video", "Watch on Stremio"), outcome.choices.map { it.label })
        assertEquals(Action.WatchTitle("dune 2", Kind.MOVIE, 2024, place = Place.STREMIO), outcome.choices.last().action)
        assertIs<Outcome.Sent>(controller.perform(outcome.choices.first().action))
        assertEquals(listOf("dune", "detail?gti=amzn1.dv.gti.1"), log)
        front = "launcher"
        val named = assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("dune 2", place = Place.NETFLIX)))
        assertTrue(named.message.startsWith("I didn't find it on Netflix. Playing"), named.message)
    }

    @Test
    fun staysInTheServiceThatIsOpen() {
        listing = Listing("tm1", "Dune: Part Two", Kind.MOVIE, 2024, null, null, listOf(hbo("dune", "Dune: Part Two"), prime))
        front = Place.PRIME_VIDEO.app
        assertTrue("Prime Video" in assertIs<Outcome.Sent>(controller.perform(Action.WatchTitle("dune 2"))).message)
        front = CubeShell.STREMIO
        assertTrue("HBO Max" in assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("dune 2"))).message)
    }

    @Test
    fun usesStremioForTheRest() {
        assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("The Office", season = 3, episode = 4)))
        assertEquals(listOf("stremio tt0386676 3 4"), log)
        offline = true
        val outcome = assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("The Office")))
        assertTrue(outcome.message.startsWith("I couldn't check your streaming services."))
        asked.clear()
        vpn = VpnState.OFF
        assertIs<Outcome.VpnNotOn>(controller.perform(Action.WatchTitle("The Office", place = Place.STREMIO)))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun prefersTheRegularVersion() {
        listing = potter
        abroad = listOf(asl, regular)
        val outcome = assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("Harry Potter", Kind.SERIES, 2026, 1, 2)))
        assertEquals("Playing Harry Potter, season 1 episode 2 on HBO Max", outcome.message)
        assertEquals(listOf("asl", "regular"), log)
        abroad = emptyList()
        assertTrue("only found the version (with ASL)" in assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("Harry Potter"))).message)
    }

    @Test
    fun changesVersionsOfSomethingStartedByHand() {
        front = Place.HBO_MAX.app
        playback = plays[asl.link]
        listing = potter
        abroad = listOf(regular)
        val outcome = assertIs<Outcome.Confirmed>(controller.perform(Action.OtherVersion(without = "ASL")))
        assertEquals("Playing another version of Harry Potter, season 1 episode 2. You were at 6:07", outcome.message)
        assertEquals("Harry Potter" to "The Sorting Hat", asked.single().let { it.first.title to it.second })
        abroad = emptyList()
        listing = potter.copy(sources = emptyList())
        assertIs<Outcome.Failed>(controller.perform(Action.OtherVersion(without = "Harry")))
        front = "com.other"
        assertIs<Outcome.Failed>(controller.perform(Action.OtherVersion()))
    }

    @Test
    fun remembersNetflixOnlyWhileItCanBeTrue() {
        val original = Source(Place.NETFLIX, "https://www.netflix.com/watch/1?source=30")
        val edition = Source(Place.NETFLIX, "https://www.netflix.com/watch/2?source=30")
        plays[original.link] = Playback("", 100)
        plays[edition.link] = Playback("", 0)
        listing = Listing("ts2", "Stranger Things", Kind.SERIES, 2016, 1, 2, listOf(original, edition))
        assertIs<Outcome.Confirmed>(controller.perform(Action.WatchTitle("Stranger Things", season = 1, episode = 2)))
        time += 600_000
        playback = Playback("", 690)
        assertTrue("Probably Stranger Things, season 1 episode 2" in assertIs<Outcome.Told>(controller.perform(Action.WhatsPlaying)).message)
        playback = Playback("", 20)
        assertTrue("can't tell" in assertIs<Outcome.Told>(controller.perform(Action.WhatsPlaying)).message)
        assertIs<Outcome.Told>(controller.perform(Action.OtherVersion()))
        assertEquals(1, log.size, "nothing opens while it isn't sure")
        playback = Playback("", 700)
        assertIs<Outcome.Sent>(controller.perform(Action.OtherVersion()))
        assertEquals("2?source=30", log.last())
    }

    @Test
    fun tellsWhatIsPlaying() {
        front = Place.HBO_MAX.app
        playback = Playback("The Sorting Hat, Harry Potter", 367)
        assertEquals("The Sorting Hat, Harry Potter\nHBO Max, at 6:07", assertIs<Outcome.Told>(controller.perform(Action.WhatsPlaying)).message)
        playback = null
        assertTrue("nothing is playing" in assertIs<Outcome.Told>(controller.perform(Action.WhatsPlaying)).message)
        front = "com.unknown"
        assertIs<Outcome.Told>(controller.perform(Action.WhatsPlaying))
    }

    @Test
    fun findsNewStreamsWithoutRepeating() {
        front = CubeShell.STREMIO
        playback = Playback("Dune: Part Two", 293)
        val first = assertIs<Outcome.Sent>(controller.perform(Action.NewStream()))
        assertTrue(first.message.startsWith("Starting another stream: 4K, 60.0 GB, ready to play"))
        assertEquals(listOf(Choice("1080p, 5.0 GB, ready to play", Action.PickStream(small.text))), first.choices)
        assertEquals(large.text, streams.opened)
        assertEquals(listOf("stremio tt15239678 null null"), log)
        streams = FakeStreams(listOf(large, small))
        assertIs<Outcome.Sent>(controller.perform(Action.NewStream(StreamWish.SMALLER)))
        assertEquals(small.text, streams.opened)
        streams = FakeStreams(listOf(large, small))
        assertTrue("didn't find another" in assertIs<Outcome.Told>(controller.perform(Action.NewStream())).message)
        front = Place.NETFLIX.app
        assertIs<Outcome.Failed>(controller.perform(Action.NewStream()))
    }

    @Test
    fun picksAStreamWhileOnlyThePageIsOpen() {
        controller.perform(Action.WatchTitle("Dune: Part Two", place = Place.STREMIO))
        assertIs<Outcome.Sent>(controller.perform(Action.NewStream()))
        assertEquals(large.text, streams.opened)
    }

    @Test
    fun opensTheListAgainForAnotherChoice() {
        front = CubeShell.STREMIO
        playback = Playback("Dune: Part Two", 293)
        val other = Stream("[RD⚡] X", "Dune.Part.Two.720p.mkv 2 GB")
        streams = FakeStreams(listOf(large, small, other))
        val outcome = assertIs<Outcome.Sent>(controller.perform(Action.NewStream()))
        streams = FakeStreams(listOf(large, small, other))
        val second = assertIs<Outcome.Sent>(controller.perform(outcome.choices.last().action))
        assertEquals(other.text, streams.opened)
        assertEquals(2, log.count { it.startsWith("stremio") })
        assertEquals(listOf(Action.PickStream(small.text)), second.choices.map { it.action })
        streams = FakeStreams(listOf(large))
        assertIs<Outcome.Told>(controller.perform(second.choices.single().action))
        assertEquals(null, streams.opened, "a stream that is gone is not replaced by another")
    }

    @Test
    fun guessesWhenLabelsAreUnclear() {
        front = CubeShell.STREMIO
        playback = Playback("Dune: Part Two", 293)
        val unclear = Stream("[RD⚡] X", "D2.2160p.mkv 40 GB")
        streams = FakeStreams(listOf(Stream("[RD⚡] X", "NCOP #01.mkv 1 GB"), unclear))
        assertTrue("best guess" in assertIs<Outcome.Sent>(controller.perform(Action.NewStream())).message)
        assertEquals(unclear.text, streams.opened)
        streams = FakeStreams(listOf(large))
        controller.perform(Action.NewStream())
        streams = FakeStreams(listOf(large.copy(text = large.text + " "), large))
        val outcome = assertIs<Outcome.Told>(controller.perform(Action.NewStream(StreamWish.SMALLER)))
        assertEquals(1, outcome.choices.size)
        assertEquals(null, streams.opened)
    }

    @Test
    fun asksForTheEpisodeWhenStremioDoesNotSay() {
        controller.perform(Action.WatchTitle("The Office", season = 3, episode = 4))
        playback = Playback("The Office", 60)
        time += 60 * 60_000
        assertIs<Outcome.Told>(controller.perform(Action.NewStream()))
        playback = Playback("The Office - S03E06 - Diwali", 60)
        streams = FakeStreams(listOf(Stream("[RD+] T", "The.Office.S03E06.720p.mkv 1 GB")))
        assertIs<Outcome.Sent>(controller.perform(Action.NewStream()))
        assertEquals("stremio tt0386676 3 6", log.last())
    }
}
