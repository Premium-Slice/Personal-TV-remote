package tvremote.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject
import tvremote.core.*

/** Shows that the text really goes through the lock. */
internal object TestLock : Lock {
    override fun close(data: ByteArray) = byteArrayOf(7) + data.map { (it.toInt() xor 0x55).toByte() }
    override fun open(data: ByteArray): ByteArray {
        if (data.firstOrNull() != 7.toByte()) throw GeneralSecurityException()
        return data.drop(1).map { (it.toInt() xor 0x55).toByte() }.toByteArray()
    }
}

class CliTest {
    private val folder = Files.createTempDirectory("cli").toFile()
    private val platform = DesktopPlatform(folder, TestLock)
    private val log = mutableListOf<String>()
    private var vpn = VpnState.ON
    private var broken = false
    private var errors = ""

    private val hub = object : Hub {
        override fun send(code: TvCode) {
            if (broken) throw IOException("The Broadlink hub did not answer")
            log += "tv $code"
        }
    }
    private val buttons = object : CubeButtons {
        override fun press(button: CubeButton) { log += "cube $button" }
        override fun playPause() { log += "playPause" }
        override fun skip(forward: Boolean) { log += "skip $forward" }
        override fun wake() = true
        override fun appNames() = emptyMap<String, String>()
        override fun type(text: String) { log += "type $text" }
    }
    private val cube = object : CubeApps, CubeGuide by (java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(CubeGuide::class.java),
    ) { _, method, arguments -> log += method.name + arguments.orEmpty().joinToString(prefix = " "); null } as CubeGuide) {
        var front: String? = null
        override fun readGuide(): GuideView = throw IOException("The guide did not open")
        override fun openStremio() { front = CubeShell.STREMIO; log += "stremio" }
        override fun searchStremio(title: String) { front = CubeShell.STREMIO; log += "search $title" }
        override fun openTitle(title: Title, season: Int?, episode: Int?) { front = CubeShell.STREMIO; log += "title ${title.id} $season $episode" }
        override fun openSmartTube() = Unit
        override fun searchSmartTube(query: String) = Unit
        override fun playVideo(query: String) = Unit
        override fun openVideo(id: String, start: Int?) { log += "video $id $start" }
        override fun playback() = Playback("", 100)
        override fun nowPlaying() = front?.let { tvremote.core.NowPlaying(it, null) }
        override fun openLink(source: tvremote.core.Source) { front = "com.netflix.ninja"; log += source.link }
        override fun openVideoChannel(path: String) = Unit
        override fun openIpvanish() { log += "ipvanish" }
        override fun openApp(id: String) { front = id; log += "app $id" }
        override fun openMirroring() = Unit
        override fun installedApps() = emptySet<String>()
        override fun vpnState() = vpn
        override fun appInFront() = front
        override fun type(text: String) = Unit
        override fun deleteLetters(count: Int) = Unit
        override fun clearText() = Unit
        override fun sleep() = Unit
        override fun wake() = Unit
    }
    private val videos = object : Videos by (java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(Videos::class.java),
    ) { _, _, _ -> null } as Videos) {
        override fun search(query: String) = listOf(Video("abc", "Rain", "Tay"))
    }

    private val streaming = object : tvremote.core.Streaming {
        override fun find(wanted: Action.WatchTitle, episodeName: String?): tvremote.core.Listing? = null
        override fun elsewhere(listing: tvremote.core.Listing, place: tvremote.core.Place) = emptySequence<tvremote.core.Source>()
    }
    private val noScreen = object : tvremote.core.CubeScreen {
        override fun readScreen() = emptyList<tvremote.core.ScreenItem>()
        override fun move(direction: tvremote.core.Direction, times: Int) = Unit
        override fun openHighlighted() = Unit
    }

    private fun setUp() = ConfigStore(platform.storage).save(
        Config(CubeKey(byteArrayOf(1), byteArrayOf(2)), CubeConfig("127.0.0.1", "t", "c", "Den"), HubInfo("127.0.0.1", "aa", 1, "h", false), GeminiChoice.Key("k")),
    )

    private fun tv(vararg words: String, input: String = ""): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val cli = Cli(platform, PrintStream(out), PrintStream(err), { config, cli ->
            val find = { wanted: Action.WatchTitle -> Title("tt1", wanted.kind ?: Kind.MOVIE, wanted.title, "2005") }
            val controller = Controller(hub, buttons, cube, find, videos, streaming, noScreen, cube, cli.cubeChannels, cli.apps, pause = {}, now = System::currentTimeMillis, recent = cli.recent)
            Cli.Tv(controller, CubeShell("127.0.0.1", config.key!!, 1), FireTv("127.0.0.1", "t", "c"))
        }) { input }
        val code = cli.run(words.toList())
        errors = err.toString().trim()
        return code to out.toString().trim()
    }

    @Test
    fun `runs exact actions and plain words`() {
        setUp()
        val (code, text) = tv("run", "watch_title", "--text", "The Office", "--kind", "series", "--season", "3", "--episode", "4", "--json")
        assertEquals(0, code)
        val answer = JSONObject(text)
        assertTrue(answer.getBoolean("ok"))
        assertEquals("confirmed", answer.getJSONArray("results").getJSONObject(0).getString("status"))
        assertContains(log, "title tt1 3 4")
        log.clear()
        assertEquals(0, tv("do", "volume up 5").first)
        assertEquals(List(5) { "tv VOLUME_UP" }, log)
        log.clear()
        assertEquals(0, tv("do", "watch", "channel", "39-3").first)
        assertEquals("tv OK", log.last())
    }

    @Test
    fun `runs several steps and stops at a failure`() {
        setUp()
        val steps = """[{"action":"mute"},{"action":"open_app","text":"Netflix"},{"action":"volume_down","times":2}]"""
        assertEquals(0, tv("steps", "-", input = "\uFEFF$steps\r\n").first)
        assertEquals(listOf("cube MUTE", "tv POWER_ON", "tv HDMI_1", "app com.netflix.ninja", "cube VOLUME_DOWN", "cube VOLUME_DOWN"), log)
        broken = true
        val (code, text) = tv("steps", "-", "--json", input = """[{"action":"mute"},{"action":"ok"},{"action":"mute"}]""")
        assertEquals(1, code)
        val results = JSONObject(text).getJSONArray("results")
        assertEquals(2, results.length())
        assertEquals("failed", results.getJSONObject(1).getString("status"))
    }

    @Test
    fun `refuses anything outside the list`() {
        setUp()
        for (words in listOf(
            listOf("run", "shell", "--text", "reboot"),
            listOf("run", "watch_title"),
            listOf("run", "volume_up", "--times", "lots"),
            listOf("run", "volume_up", "--command", "x"),
            listOf("run", "go_to_time", "--seconds", "-5"),
            listOf("run", "skip_time"),
            listOf("run"),
            listOf("steps", "nonsense"),
            listOf("steps", "[]"),
            listOf("steps", "[1]"),
            listOf("steps", "[" + List(9) { """{"action":"mute"}""" }.joinToString() + "]"),
            listOf("reboot"),
            listOf("list", "secrets"),
            listOf("type"),
        )) {
            val (code, text) = tv(*words.toTypedArray(), "--json")
            assertEquals(2, code, words.toString())
            assertEquals("wrong_usage", JSONObject(text).getString("status"))
        }
        assertEquals(5, tv("do", "do something odd").first)
        assertEquals(emptyList(), log)
        tv("run", "volume_up", "--times", "500")
        assertEquals(Action.MAX_PRESSES, log.size)
    }

    @Test
    fun `waits for the VPN and for setup`() {
        assertEquals(4, tv("run", "power_on").first)
        assertContains(errors, "finish setup")
        assertEquals("PowerOn", tv("run", "power_on", "--dry-run").second)
        setUp()
        vpn = VpnState.OFF
        val (code, text) = tv("run", "open_stremio", "--json")
        assertEquals(3, code)
        assertEquals("vpn_not_on", JSONObject(text).getString("status"))
        assertContains(log, "ipvanish")
        assertFalse("stremio" in log)
    }

    @Test
    fun `remembers between commands`() {
        setUp()
        tv("run", "play_video", "--text", "rain")
        tv("run", "skip_time", "--seconds", "60")
        assertEquals("video abc 160", log.last())
        tv("run", "watch_cube_channel", "--text", "FOX 10 Phoenix US")
        log.clear()
        tv("run", "wrong_channel")
        assertEquals("The guide did not open", errors)
    }

    @Test
    fun `lists names and keeps secrets out`() {
        setUp()
        assertContains(tv("list", "channels").second, "FOX 10")
        assertContains(tv("list", "apps", "--json").second, "Netflix")
        val guide = tv("guide").second
        for (name in tv("list", "actions").second.lines()) assertContains(guide, "`$name`")
        assertContains(tv("help").second, "tv run")
        assertFalse("127.0.0.1" in folder.resolve("config").readBytes().decodeToString())
    }

    @Test
    fun `keeps settings and survives a damaged file`() {
        setUp()
        val store = ConfigStore(platform.storage)
        assertEquals("Den", store.load().cube!!.name)
        assertEquals(listOf("config"), folder.list()!!.toList())
        folder.resolve("config").writeText("damaged")
        assertNull(store.load().cube)
    }
}
