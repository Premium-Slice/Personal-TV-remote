package tvremote.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhrasesTest {
    private fun check(expected: Action?, vararg inputs: String) =
        inputs.forEach { assertEquals(expected, Phrases.parse(it), it) }

    @Test
    fun power() {
        check(Action.PowerOff, "Turn everything off", "turn off the TV", "Please turn the TV off.", "power off", "Goodnight")
        check(Action.PowerOn, "Turn on the TV", "power on", "Turn everything on", "can you turn on the tv?")
    }

    @Test
    fun volume() {
        check(Action.Press(Button.VOLUME_UP, 5), "volume up 5", "Turn the volume up by five", "turn up the volume 5")
        check(Action.Press(Button.VOLUME_DOWN, 3), "volume down", "turn it down", "quieter")
        check(Action.Press(Button.VOLUME_UP, 20), "volume up 100")
        check(Action.Press(Button.VOLUME_UP, 1), "volume up 0")
        check(null, "volume up lots")
    }

    @Test
    fun search() {
        check(Action.SearchStremio("interstellar"), "Search for Interstellar", "find interstellar on Stremio")
        check(Action.WatchTitle("interstellar"), "play interstellar")
        check(Action.WatchTitle("interstellar", place = Place.STREMIO), "please watch Interstellar on stremio")
        check(Action.WatchTitle("the good place"), "watch The Good Place")
        check(Action.WatchTitle("home alone"), "play Home Alone")
        check(Action.WatchTitle("the office", Kind.SERIES, season = 2, episode = 3), "watch the office season 2 episode 3")
        check(Action.WatchTitle("the office", Kind.SERIES, season = 2), "watch the office, season 2")
    }

    @Test
    fun appsAndPlayback() {
        check(Action.WatchStremio, "Watch Stremio", "open stremio")
        check(Action.OpenIpvanish, "open IPVanish", "VPN")
        check(Action.PlayPause, "pause", "play", "Resume")
        check(Action.Press(Button.FIRE_TV_HOME), "go home", "home")
        check(Action.Press(Button.MUTE), "mute", "mute the tv")
    }

    @Test
    fun unknown() {
        check(null, "", "   ", "what's the weather", "rm -rf /", "search", "find")
        assertNull(Phrases.parse("something funny with a dog"))
    }

    @Test
    fun liveTv() {
        check(Action.WatchLiveTv, "live TV", "go to live tv", "Watch live TV")
        check(Action.WatchChannel("30"), "go to live TV channel 30", "channel 30", "switch to channel 30", "watch channel 30")
        check(Action.WatchChannel("39-3"), "channel 39-3", "channel 39.3", "Channel 39 dash 3", "go to channel 39 3")
        check(Action.WatchChannel("1110"), "channel 1110", "go to channel 1110")
        check(Action.Press(Button.CHANNEL_UP), "channel up", "next channel")
        check(Action.WatchFireTv, "fire tv", "switch to fire tv")
        check(Action.WatchHdmi3, "HDMI 3", "switch to hdmi 3", "go to HDMI 3")
        check(Action.Press(Button.FIRE_TV_LIVE), "live channels", "Prime live channels")
    }

    @Test
    fun videos() {
        check(Action.OpenSmartTube, "youtube", "open SmartTube", "open YouTube")
        check(Action.SearchSmartTube("how to fix a sink"), "search youtube for how to fix a sink", "find how to fix a sink on YouTube")
        check(Action.OpenVideoChannel("mrbeast"), "go to MrBeast's channel on YouTube", "open the mrbeast youtube channel")
        check(Action.PlayVideo("chocolate rain"), "go to chocolate rain video on YouTube", "play Chocolate Rain on youtube")
    }

    @Test
    fun momentsInAVideo() {
        check(Action.GoToTime(60), "go 1 minutes into the video", "go to 1 minute", "skip to 1:00", "jump to the 1 minute mark", "go to one minute in")
        check(Action.GoToTime(3723), "go to 1:02:03", "go to 1 hour, 2 minutes and 3 seconds")
        check(Action.GoToTime(90), "go to 90 seconds", "go to 1 min 30 sec")
        check(Action.SkipTime(300), "skip ahead 5 minutes", "skip 5 minutes", "fast forward 5 minutes")
        check(Action.SkipTime(-30), "go back 30 seconds", "rewind 30 seconds")
        check(Action.Skip(false), "rewind", "go back 10 seconds")
        check(Action.Press(Button.BACK), "go back")
        check(
            Action.FindMoment("where he talks about cats and dogs"),
            "go to the part where he talks about cats and dogs", "skip to where he talks about cats and dogs",
        )
        assertEquals(listOf(Action.GoToTime(90)), Phrases.parseAll("go to 1 minute and 30 seconds"))
        assertEquals(1, Phrases.parseAll("go to the part where he talks about cats and dogs").size)
    }

    @Test
    fun severalSteps() {
        assertEquals(
            listOf(Action.WatchTitle("the office"), Action.Press(Button.VOLUME_DOWN, 3)),
            Phrases.parseAll("watch the office and turn down the volume"),
        )
        assertEquals(
            listOf(Action.PowerOn, Action.WatchLiveTv, Action.Press(Button.VOLUME_UP, 5)),
            Phrases.parseAll("Turn on the TV, go to live TV and then volume up 5"),
        )
        assertEquals(listOf(Action.WatchTitle("tom and jerry")), Phrases.parseAll("watch Tom and Jerry"))
        assertEquals(
            listOf(Action.WatchTitle("tom and jerry"), Action.Press(Button.MUTE)),
            Phrases.parseAll("watch Tom and Jerry and mute"),
        )
        assertEquals(emptyList(), Phrases.parseAll("hello and goodbye"))
    }

    @Test
    fun channelsByName() {
        val channels = Channels("FOX 31-1\nCBS: 4.1\nThe CW = 2\n\nnot a channel\nIon 59-1")
        assertEquals(mapOf("FOX" to "31-1", "CBS" to "4-1", "The CW" to "2", "Ion" to "59-1"), channels.numbers)
        assertEquals(Action.WatchChannel("31-1"), Phrases.parse("Watch fox", channels))
        assertEquals(Action.WatchChannel("4-1"), Phrases.parse("go to the CBS channel", channels))
        assertEquals(Action.WatchChannel("2"), Phrases.parse("put on the CW", channels))
        val builtIn = Channels(java.io.File("src/main/resources/tvremote/core/channels.txt").readText())
        assertEquals(496, builtIn.numbers.size)
        for ((name, number) in listOf(
            "FOX" to "10-2", "fox live tv" to "10-2", "fox on live tv" to "10-2", "live fox" to "10-2", "channel fox" to null, "nbc 12" to "12-1", "metv" to "40-1", "MeTV plus" to "40-2", "oan" to "31-6", "cbs news" to "1110", "ion" to "51-1", "heartland channel" to "1580", "baywatch" to null, "mrbeast channel" to null, "dateline 24/7" to "1840", "mtv" to "1930", "nfl" to "2310", "40 y 20" to null,
            "3tv weather" to "3-5", "movies" to null, "heartland" to null, "unimas" to "33-2",
        )) assertEquals(number, builtIn.find(name), name)
        assertEquals(Action.WatchTitle("fox and the hound"), Phrases.parse("watch fox and the hound", channels))
    }

    @Test
    fun cubeChannelsNeedTheCubeToBeNamed() {
        val tv = Channels("NBC 12-1")
        val cube = CubeChannels()
        fun parse(text: String) = Phrases.parse(text, tv, cube)
        val nbc = Action.WatchCubeChannel("NBC Phoenix News (12News)")
        assertEquals(Action.WatchChannel("12-1"), parse("Go to NBC"))
        assertEquals(nbc, parse("Go to NBC on the firestick"))
        assertEquals(nbc, parse("watch nbc on fire tv"))
        assertEquals(nbc, parse("nbc through amazon prime video"))
        assertEquals(Action.WatchCubeChannel("Court TV"), parse("go to court tv on the cube"))
        assertEquals(Action.WatchTitle("batman"), parse("watch batman on the firestick"))
        assertEquals(Action.WatchFireTv, parse("fire tv"))
        assertEquals(Action.WrongCubeChannel, parse("that's the wrong channel"))
    }

    @Test
    fun tellsLocalNationalAndStreamedApart() {
        val tv = Channels("NBC 12-1\nNBC News NOW / National NBC / NBC Headlines 1114")
        val cube = CubeChannels()
        fun parse(text: String) = Phrases.parse(text, tv, cube)
        assertEquals(Action.WatchChannel("12-1"), parse("watch local nbc"))
        assertEquals(Action.WatchChannel("1114"), parse("NBC headlines"))
        assertEquals(Action.WatchChannel("1114"), parse("watch national NBC"))
        assertEquals(Action.WatchCubeChannel("NBC News Now"), parse("watch national nbc on the firestick"))
        assertEquals(Action.WatchCubeChannel("NBC Phoenix News (12News)"), parse("watch local nbc on the firestick"))
        assertEquals(Action.WatchLiveStream("nbc"), parse("watch NBC live youtube"))
        assertEquals(Action.WatchLiveStream("nbc"), parse("watch nbc on youtube live"))
        assertEquals(Action.PlayVideo("queen live"), parse("watch queen live on youtube"))
    }

    @Test
    fun opensAppsThatAreOnTheCube() {
        val cube = CubeChannels()
        fun parse(text: String) = Phrases.parse(text, Channels("NBC 12-1"), cube)
        assertEquals(Action.OpenApp("Prime Video"), parse("prime video"))
        assertEquals(Action.OpenApp("Prime Video"), parse("Open Prime Video on the firestick"))
        assertEquals(Action.OpenApp("Netflix"), parse("go to netflix"))
        assertEquals(Action.OpenApp("Pluto TV"), parse("launch the pluto app"))
        assertEquals(Action.OpenApp("YouTube"), parse("open the official youtube app"))
        assertEquals(Action.OpenSmartTube, parse("youtube"))
        assertEquals(Action.WatchStremio, parse("open stremio"))
        assertEquals(Action.WatchCubeChannel("NBC Phoenix News (12News)"), parse("nbc on prime video"))
        assertEquals(Action.WatchTitle("hulu"), parse("watch hulu"), "it isn't installed")
    }

    @Test
    fun musicPlaysOnYouTube() {
        assertEquals(Action.PlayVideo("popular music mix"), Phrases.parse("play some music"))
        assertEquals(Action.PlayVideo("jazz music"), Phrases.parse("Play some jazz music"))
        assertEquals(Action.PlayVideo("chocolate rain by tay zonday"), Phrases.parse("play chocolate rain by tay zonday"))
        assertEquals(Action.PlayVideo("drake"), Phrases.parse("listen to drake"))
        assertEquals(Action.OpenApp("Amazon Music"), Phrases.parse("open amazon music"))
        assertEquals(Action.WatchTitle("the sound of music"), Phrases.parse("watch the sound of music"))
        assertEquals(Action.OpenApp("Netflix"), Phrases.parse("play netflix"))
    }

    @Test
    fun readsAppNamesFromTheCube() {
        val answer = """[{"name":"Hulu for Fire TV","appId":"com.hulu.plus","iconArtSmallUri":"x"},{"apps":[{"name":"Xbox","appId":"gamepass.fire.tv"}]}]"""
        assertEquals(mapOf("com.hulu.plus" to "Hulu for Fire TV", "gamepass.fire.tv" to "Xbox"), AppList.parse(answer))
        assertEquals(emptyMap(), AppList.parse("oops"))
    }

    @Test
    fun mirrorsThePhone() {
        for (text in listOf("Show my phone on the screen", "show my phone on the TV", "mirror my phone", "cast my screen to the tv", "screen mirroring",
            "put my phone's screen on the firestick", "share my screen", "start mirroring", "open smart view")) {
            assertEquals(Action.MirrorPhone, Phrases.parse(text), text)
        }
        for (text in listOf("stop mirroring", "disconnect", "Disconnect my phone", "stop showing my phone on the tv", "disconnect my phone from the TV",
            "stop screen mirroring", "stop sharing my screen", "turn off smart view")) {
            assertEquals(Action.StopMirroring, Phrases.parse(text), text)
        }
        assertEquals(Action.PlayPause, Phrases.parse("stop"))
        assertEquals(Action.PowerOff, Phrases.parse("turn off the tv"))
        assertEquals(Action.WatchTitle("mirror mirror"), Phrases.parse("watch mirror mirror"))
    }

    @Test
    fun streams() {
        for (text in listOf("Try different stream", "Try different stream source", "Find a new stream", "another stream")) check(Action.NewStream(), text)
        check(Action.NewStream(StreamWish.SMALLER), "find a smaller stream")
        check(Action.WhatsPlaying, "what's playing?")
        check(Action.WatchTitle("the crown", place = Place.NETFLIX), "watch the crown on netflix")
        check(Action.WatchTitle("dune part two", place = Place.HBO_MAX), "play dune part two on hbo")
    }
}
