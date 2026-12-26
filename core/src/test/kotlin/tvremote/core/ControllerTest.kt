package tvremote.core

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ControllerTest {
    private val log = mutableListOf<String>()
    private var hubDown = false
    private var cubeAsleep = false
    private var vpn = mutableListOf(VpnState.ON)
    private var time = 0L
    private val pauses = mutableListOf<Long>()
    private var results: List<Video>? = null
    private var channel: VideoChannel? = null
    private var playback: Playback? = null
    private var front: String? = CubeShell.STREMIO

    private var rows = listOf<String>()
    private var row = -2
    private var reads = 0
    private var onRead = {}
    private var logged: Int? = null
    private val searches = mutableListOf<String?>()
    private val saved = mutableListOf<Map<String, Int>>()
    private val cubeChannels = CubeChannels(onLearn = { saved += it })

    /** Shows six rows with the highlight on the first, or the top of the guide before a row is reached. */
    private val guide = object : CubeGuide {
        override fun goHome() { log += "home" }
        override fun readGuide(): GuideView {
            reads++
            onRead()
            return if (row < 0) GuideView(rows.take(5), null) else GuideView(rows.drop(row).take(6), 0)
        }
        override fun moveInGuide(rows: Int) { row = (row + rows).coerceIn(-2, this@ControllerTest.rows.lastIndex) }
        override fun openHighlighted() { log += "ok ${rows[row]}" }
        override fun lastChannelNumber() = logged
        override fun openCubeChannel(number: Int) { log += "cube $number" }
    }

    private val controller = Controller(
        hub = object : Hub {
            override fun send(code: TvCode) {
                if (hubDown) throw IOException("no hub")
                log += code.name
            }
        },
        buttons = object : CubeButtons {
            override fun press(button: CubeButton) {
                log += button.name
                if (button == CubeButton.LIVE) row = -2
                if (cubeAsleep) throw IOException("timeout")
            }
            override fun playPause() { log += "playPause" }
            override fun skip(forward: Boolean) { log += "skip $forward" }
            override fun appNames() = mapOf("com.new.app" to "New Thing: Free TV", "com.gone" to "Gone")
            override fun wake(): Boolean = true.also { log += "netWake" }
            override fun type(text: String) { log += "type $text" }
        },
        apps = object : CubeApps {
            override fun openStremio() { log += "openStremio" }
            override fun searchStremio(title: String) { log += "search $title" }
            override fun openSmartTube() { log += "openSmartTube" }
            override fun searchSmartTube(query: String) { log += "videos $query" }
            override fun playVideo(query: String) { log += "play $query" }
            override fun openVideo(id: String, start: Int?) { log += "video $id $start" }
            override fun playback() = playback
            override fun nowPlaying() = front?.let { NowPlaying(it, playback) }
            override fun openLink(source: Source) { log += "link ${source.link}" }
            override fun openVideoChannel(path: String) { log += "channel $path" }
            override fun type(text: String) = Unit
            override fun deleteLetters(count: Int) = Unit
            override fun clearText() = Unit
            override fun openTitle(title: Title, season: Int?, episode: Int?) { log += "title ${title.id} $season $episode" }
            override fun openIpvanish() { log += "openIpvanish" }
            override fun openApp(id: String) { log += "app $id" }
            override fun openMirroring() { log += "mirroring" }
            override fun installedApps() = setOf("com.new.app", "com.netflix.ninja", CubeShell.STREMIO, "com.unnamed")
            override fun vpnState() = if (vpn.size > 1) vpn.removeFirst() else vpn.first()
            override fun appInFront() = front
            override fun sleep() { log += "sleep" }
            override fun wake() { log += "wake" }
        },
        findTitle = { wanted ->
            when (wanted.title) {
                "offline" -> throw IOException("no internet")
                "The Office" -> Title("tt0386676", Kind.SERIES, "The Office", "2005")
                else -> null
            }
        },
        videos = object : Videos {
            override fun hasChannel(handle: String) = handle == "MrBeast"
            override fun findChannel(name: String) = channel
            override fun search(query: String) = results?.also { log += "find $query" }
            override fun liveStreams(query: String) = results
            override fun moment(video: Video, what: String) = if (what == "where it rains") 65 else null
        },
        streaming = object : Streaming {
            override fun find(wanted: Action.WatchTitle, episodeName: String?): Listing? = null
            override fun elsewhere(listing: Listing, place: Place) = emptySequence<Source>()
        },
        screen = object : CubeScreen {
            override fun readScreen() = emptyList<ScreenItem>()
            override fun move(direction: Direction, times: Int) = Unit
            override fun openHighlighted() = Unit
        },
        guide = guide,
        cubeChannels = cubeChannels,
        onSearch = { searches += it },
        pause = { pauses += it },
        now = { time },
    )

    @Test
    fun powerUsesSeparateCodesAndReturnsToTheCube() {
        assertIs<Outcome.Sent>(controller.perform(Action.PowerOn))
        assertIs<Outcome.Sent>(controller.perform(Action.PowerOff))
        assertEquals(listOf("POWER_ON", "netWake", "wake", "HDMI_1", "POWER_OFF", "sleep"), log)
    }

    @Test
    fun powerOffStillReachesTheCubeWhenTheHubIsDown() {
        hubDown = true
        val outcome = assertIs<Outcome.Failed>(controller.perform(Action.PowerOff))
        assertTrue("TV: no hub" in outcome.message)
        assertEquals(listOf("sleep"), log)
    }

    @Test
    fun stremioWaitsForTheVpn() {
        vpn = mutableListOf(VpnState.OFF)
        assertEquals(Outcome.VpnNotOn(VpnState.OFF), controller.perform(Action.WatchStremio))
        assertTrue("openStremio" !in log)
        vpn = mutableListOf(VpnState.ON)
        assertIs<Outcome.Confirmed>(controller.perform(Action.WatchStremio))
        assertTrue("openStremio" in log)
    }

    @Test
    fun unknownVpnIsNotTreatedAsOn() {
        vpn = mutableListOf(VpnState.UNKNOWN)
        assertIs<Outcome.VpnNotOn>(controller.perform(Action.SearchStremio("x")))
        assertTrue(log.none { it.startsWith("search") })
    }

    @Test
    fun vpnMayReconnectAfterWaking() {
        vpn = mutableListOf(VpnState.OFF, VpnState.OFF, VpnState.ON)
        assertIs<Outcome.Confirmed>(controller.perform(Action.WatchStremio))
    }

    @Test
    fun stremioIsOnlyConfirmedWhenOnScreen() {
        front = "com.amazon.tv.launcher"
        assertIs<Outcome.Failed>(controller.perform(Action.WatchStremio))
    }

    @Test
    fun aFailedPressIsNotRepeated() {
        cubeAsleep = true
        assertIs<Outcome.Failed>(controller.perform(Action.Press(Button.VOLUME_DOWN, 5)))
        assertEquals(listOf("VOLUME_DOWN", "netWake"), log)
    }

    @Test
    fun everyButtonHasSomewhereToGo() {
        Button.entries.forEach { assertIs<Outcome.Sent>(controller.perform(Action.Press(it)), it.name) }
        assertEquals(Button.entries.size, log.size)
    }

    @Test
    fun aChannelSwitchesToLiveTvAndTypesTheNumber() {
        controller.perform(Action.WatchChannel("39-3"))
        assertEquals(listOf("POWER_ON", "LIVE_TV", "DIGIT_3", "DIGIT_9", "DASH", "DIGIT_3", "OK"), log)
        assertEquals(listOf(1200L, 7000L), pauses.take(2))
    }

    @Test
    fun opensTitlesOrSearchesForThem() {
        controller.perform(Action.WatchTitle("The Office", season = 2, episode = 3))
        assertTrue("title tt0386676 2 3" in log)
        for (title in listOf("teh ofice", "offline")) {
            controller.perform(Action.WatchTitle(title))
            assertTrue("search $title" in log)
        }
    }

    @Test
    fun theNumberPadDoesNotSwitchTheInput() {
        controller.perform(Action.EnterChannel("10-2"))
        assertEquals(listOf("DIGIT_1", "DIGIT_0", "DASH", "DIGIT_2", "OK"), log)
    }

    @Test
    fun eachSourceSwitchesTheInput() {
        controller.perform(Action.WatchHdmi3)
        assertEquals(listOf("POWER_ON", "HDMI_3"), log)
    }

    @Test
    fun opensVideosAndChannels() {
        controller.perform(Action.PlayVideo("chocolate rain"))
        controller.perform(Action.OpenVideoChannel("MrBeast", "MrBeast"))
        controller.perform(Action.OpenVideoChannel("Nobody", "nobody99"))
        assertEquals(listOf("play chocolate rain", "channel @MrBeast", "videos Nobody"), log.filter { ' ' in it })
        log.clear()
        controller.perform(Action.OpenVideoChannel("Nobody"))
        channel = VideoChannel("UC123", "Wolfey VGC")
        controller.perform(Action.OpenVideoChannel("wolfe vgc", "guess"))
        assertEquals(listOf("videos Nobody", "channel channel/UC123"), log.filter { ' ' in it })
    }

    @Test
    fun movesAroundInTheVideoThatIsPlaying() {
        val rain = Video("EwTZ2xpQwpA", "Chocolate Rain", "TayZonday")
        assertIs<Outcome.Failed>(controller.perform(Action.GoToTime(60)))
        playback = Playback("Chocolate Rain, TayZonday • 1M views", 100)
        assertTrue("key" in assertIs<Outcome.Failed>(controller.perform(Action.GoToTime(60))).message)

        // Something started with SmartTube itself is found by its title.
        results = listOf(Video("aaaaaaaaaaa", "Chocolate Rain", "Someone Else"), rain)
        time = 60_000
        controller.perform(Action.GoToTime(60))
        controller.perform(Action.SkipTime(-300))
        controller.perform(Action.FindMoment("where it rains"))
        assertEquals(listOf("find Chocolate Rain, TayZonday", "video ${rain.id} 60", "video ${rain.id} 1", "video ${rain.id} 63"), log)
        assertIs<Outcome.Failed>(controller.perform(Action.FindMoment("where it snows")))

        // The next video must not be mistaken for the one that was opened.
        log.clear()
        results = listOf(Video("bbbbbbbbbbb", "Mama Economy", "TayZonday"))
        playback = Playback("Mama Economy, TayZonday • 1M views", 5)
        controller.perform(Action.GoToTime(3700))
        assertEquals("video bbbbbbbbbbb 3700", log.last())

        // A video that was just asked for wins over what SmartTube still describes.
        results = listOf(rain)
        controller.perform(Action.PlayVideo("chocolate rain", 30))
        assertEquals("video ${rain.id} 30", log.last())
        controller.perform(Action.GoToTime(0))
        assertEquals("video ${rain.id} 1", log.last())
        playback = Playback("TayZonday", 5)
        time += 60_000
        results = emptyList()
        controller.perform(Action.GoToTime(9))
        assertEquals("video ${rain.id} 9", log.last())
    }

    @Test
    fun appsComeBackFromLiveTv() {
        controller.perform(Action.SearchSmartTube("cats"))
        assertEquals(listOf("POWER_ON", "HDMI_1", "netWake", "wake", "videos cats"), log)
    }

    @Test
    fun liveStreamsMustComeFromTheRightChannel() {
        results = listOf(Video("aaaaaaaaaaa", "NBC News LIVE", "Stranger"), Video("bbbbbbbbbbb", "Live", "NBC News"))
        controller.perform(Action.WatchLiveStream("nbc news"))
        assertEquals("video bbbbbbbbbbb null", log.last())
        results = null
        controller.perform(Action.WatchLiveStream("nbc news"))
        assertEquals("videos nbc news live", log.last())
    }

    @Test
    fun startsAndStopsMirroring() {
        assertIs<Outcome.Sent>(controller.perform(Action.MirrorPhone))
        assertEquals(listOf("POWER_ON", "HDMI_1", "netWake", "wake", "mirroring"), log)
        assertIs<Outcome.Sent>(controller.perform(Action.StopMirroring))
        assertEquals("HOME", log.last())
    }

    @Test
    fun opensAppsByName() {
        front = "com.netflix.ninja"
        assertEquals(Outcome.Confirmed("Netflix is open"), controller.perform(Action.OpenApp("netflix")))
        assertEquals("app com.netflix.ninja", log.last())
        assertIs<Outcome.Sent>(controller.perform(Action.OpenApp("prime video")))
        assertEquals("app com.amazon.firebat", log.last())
        assertIs<Outcome.Sent>(controller.perform(Action.OpenApp("new thing")), "the list is read again for an unknown app")
        assertEquals("app com.new.app", log.last())
        assertIs<Outcome.Failed>(controller.perform(Action.OpenApp("gone")), "it isn't installed anymore")
        vpn = mutableListOf(VpnState.OFF)
        assertIs<Outcome.VpnNotOn>(controller.perform(Action.OpenApp("stremio")))
    }

    @Test
    fun knownCubeChannelsOpenDirectly() {
        assertIs<Outcome.Sent>(controller.perform(Action.WatchCubeChannel("nbc")))
        assertEquals(listOf("POWER_ON", "HDMI_1", "netWake", "wake", "home", "cube 7381"), log)
        assertEquals(0, reads)
        assertIs<Outcome.Failed>(controller.perform(Action.WatchCubeChannel("nope")))
    }

    @Test
    fun findsCubeChannelsWhereverTheyMoved() {
        val names = cubeChannels.all.map { it.name }
        for (place in listOf(0, 1, 30, 52, 75, 300, 415)) {
            rows = (names - "Yahoo Finance Live").toMutableList().apply { add(place, "Yahoo Finance Live") }
            log.clear()
            reads = 0
            assertIs<Outcome.Sent>(controller.perform(Action.WatchCubeChannel("Yahoo Finance")), "row $place")
            assertEquals("ok Yahoo Finance Live", log.last(), "row $place")
            assertTrue(reads < 110, "row $place took $reads reads")
        }
        assertEquals(listOf("Yahoo Finance Live", null), searches.take(2))
        rows = names - "Yahoo Finance Live"
        assertIs<Outcome.Failed>(controller.perform(Action.WatchCubeChannel("Yahoo Finance")))
    }

    @Test
    fun remembersTheNumberOfAChannelItFound() {
        rows = cubeChannels.all.map { it.name }
        logged = 7381
        controller.perform(Action.WatchCubeChannel("Court TV"))
        assertEquals(emptyList(), saved, "7381 is NBC's number")
        logged = 6400
        controller.perform(Action.WatchCubeChannel("Court TV"))
        assertEquals(listOf(mapOf("Court TV" to 6400)), saved)
        controller.perform(Action.WatchCubeChannel("Court TV"))
        assertEquals("cube 6400", log.last())
        logged = 6500
        controller.perform(Action.WrongCubeChannel)
        assertEquals("ok Court TV", log.last())
        assertEquals(mapOf("Court TV" to 6500), saved.last())
    }

    @Test
    fun aGuideSearchCanBeCancelled() {
        rows = listOf("a", "b", "c", "d")
        onRead = { if (reads == 3) controller.cancelSearch() }
        assertEquals(Outcome.Cancelled, controller.perform(Action.WatchCubeChannel("Court TV")))
        assertEquals(3, reads)
        assertEquals(listOf("Court TV", null), searches)
        assertTrue(log.none { it.startsWith("ok") })
    }
}
