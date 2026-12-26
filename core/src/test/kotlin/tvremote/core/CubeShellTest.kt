package tvremote.core

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CubeShellTest {
    private val key = CubeKey.generate(File(System.getProperty("java.io.tmpdir")))
    private val cube = FakeCube().apply { allowed += String(key.publicKey) }
    private val shell = CubeShell("127.0.0.1", key, cube.port)

    @AfterTest
    fun stop() {
        shell.close()
        cube.close()
    }

    @Test
    fun alreadyAllowedPhoneIsNotAskedAgain() {
        shell.requestApproval(waitMillis = 0)
        assertTrue(cube.questions.isEmpty())
        assertEquals("Den", shell.deviceName())
    }

    @Test
    fun waitsForApproval() {
        cube.allowed.clear()
        thread { cube.approveNextQuestion() }
        shell.requestApproval(waitMillis = 10_000)
        assertTrue(cube.questions.single().endsWith(" unknown@unknown\u0000"))
        assertEquals("Den", shell.deviceName())
    }

    @Test
    fun seesTheApprovalWhenAnotherAppGetsTheReply() {
        cube.allowed.clear()
        val otherKey = CubeKey.generate(File(System.getProperty("java.io.tmpdir")))
        AdbHandshake("127.0.0.1", cube.port, otherKey).use { other ->
            other.authenticate(offerKey = true)
            cube.approveNextQuestion()
            thread { cube.approveNextQuestion() }
            shell.requestApproval(waitMillis = 10_000)
        }
        assertEquals("Den", shell.deviceName())
    }

    @Test
    fun anApprovalAfterTheWaitStillCounts() {
        cube.allowed.clear()
        assertFailsWith<IOException> { shell.requestApproval(waitMillis = 0) }
        cube.approveNextQuestion()
        shell.requestApproval(waitMillis = 0)
        assertEquals(1, cube.questions.size)
    }

    @Test
    fun opensOnlyLinksOfTheServices() {
        shell.openLink(Source(Place.NETFLIX, "https://www.netflix.com/watch/80077369?source=30"))
        assertEquals(
            "am start -a android.intent.action.VIEW -d 'https://www.netflix.com/watch/80077369?source=30' " +
                "-f 0x10808000 -e source 30 -e amzn_deeplink_data 80077369 com.netflix.ninja",
            cube.commands.single(),
        )
        shell.openLink(Source(Place.HBO_MAX, "https://play.hbomax.com/video/watch/053f7f7a-bcc6"))
        assertEquals("am start -a android.intent.action.VIEW -d 'https://play.hbomax.com/video/watch/053f7f7a-bcc6' com.hbo.hbonow", cube.commands.last())
        for (link in listOf("https://play.hbomax.com/a'; reboot '", "https://evil.example/a", "https://play.hbomax.com/\$(id)", "http://www.netflix.com/watch/1")) {
            assertFailsWith<IllegalArgumentException> { shell.openLink(Source(Place.HBO_MAX, link)) }
        }
        assertEquals(2, cube.commands.size)
    }

    @Test
    fun readsTheScreen() {
        val screen = """<node text="Dune &amp; more&#10;&#128190; 3 GB" bounds="[10,20][110,60]" focused="false" /><node text="" bounds="[0,10][200,70]" focused="true" /><node text="" bounds="[0,0][9,9]" focused="false" />"""
        val (label, highlight) = CubeShell.parseScreen(screen)
        assertEquals("Dune & more\n\uD83D\uDCBE 3 GB", label.text)
        assertTrue(highlight.highlighted && highlight.covers(label))
    }

    @Test
    fun searchTextCannotReachTheShell() {
        shell.searchStremio("it's; reboot \$(id) `x` & \"y\" *")
        val command = cube.commands.single()
        val link = Regex("""^am start -a android.intent.action.VIEW -d '([^']*)' com.stremio.one$""").find(command)
        assertEquals(
            "stremio:///search?search=it%27s%3B%20reboot%20%24%28id%29%20%60x%60%20%26%20%22y%22%20%2A",
            link?.groupValues?.get(1),
        )
    }

    @Test
    fun clearingDeletesOnBothSidesOfTheCursor() {
        shell.clearText()
        val keys = cube.commands.flatMap { it.removePrefix("input keyevent ").split(" ") }
        assertEquals(mapOf("KEYCODE_DEL" to 100, "KEYCODE_FORWARD_DEL" to 100), keys.groupingBy { it }.eachCount())
    }

    @Test
    fun typedTextCannotReachTheShell() {
        shell.type("it's 5% \$(id)")
        assertEquals("input text 'it'\\''s%s5%%s\$(id)'", cube.commands.single())
        assertFailsWith<IllegalArgumentException> { shell.type("a\nreboot") }
    }

    @Test
    fun findsSmartTube() {
        shell.searchSmartTube("cats & dogs")
        assertEquals(
            "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/results?search_query=cats%20%26%20dogs' app.smarttube.fdroid",
            cube.commands.last(),
        )
    }

    @Test
    fun opensVideosAndChannels() {
        shell.playVideo("it's 'raining'")
        val start = "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/"
        assertEquals("${start}results?search_query=it%27s%20%27raining%27&method=play' app.smarttube.fdroid", cube.commands.last())
        shell.openVideo("EwTZ2xpQwpA", 60)
        assertEquals("${start}watch?v=EwTZ2xpQwpA&t=60' app.smarttube.fdroid", cube.commands.last())
        shell.openVideoChannel("channel/UC-_1")
        assertEquals("${start}channel/UC-_1' app.smarttube.fdroid", cube.commands.last())
        shell.openVideoChannel("@MrBeast")
        assertEquals("$start@MrBeast' app.smarttube.fdroid", cube.commands.last())
    }

    @Test
    fun readsWhatSmartTubePlays() {
        val dump = """
            105.00 200.0
            MEDIA SESSION SERVICE (dumpsys media_session)
                Other com.other/Other (userId=0)
                  package=com.other
                  state=PlaybackState {state=2, position=5, buffered position=0, speed=0.0, updated=9000, actions=1}
                  metadata:size=1, description=Other, null, null
                app.smarttube.fdroid app.smarttube.fdroid/app.smarttube.fdroid (userId=0)
                  package=app.smarttube.fdroid
                  active=true
                  state=PlaybackState {state=STATE, position=60000, buffered position=90000, speed=1.0, updated=100000, actions=7}
                  metadata:size=6, description=DESCRIPTION
        """.trimIndent()
        fun read(state: String, description: String) =
            CubeShell.parsePlayback(dump.replace("STATE", state).replace("DESCRIPTION", description), "app.smarttube.fdroid")
        assertEquals(Playback("Rain, Snow, Tay • 1M views", 65), read("3", "Rain, Snow, Tay • 1M views, null"))
        assertEquals(Playback("", 60), read("2", "null, null, null"))
        assertEquals(null, CubeShell.parsePlayback(dump, "com.missing"))
    }

    @Test
    fun readsTheGuide() {
        fun node(text: String, bounds: String, focused: Boolean = false) =
            """<node index="0" text="$text" content-desc="" focused="$focused" selected="false" bounds="$bounds" />"""
        val screen = node("Now", "[600,400][900,450]", true) + node("CNN  Headlines", "[216,500][460,560]") +
            node("A&amp;E &#39;x&#39;", "[216,400][460,460]", true) + node("Recommended", "[216,100][460,160]")
        assertEquals(GuideView(listOf("A&E 'x'", "CNN Headlines"), 0), CubeShell.parseGuide(screen))
        assertEquals(GuideView(emptyList(), null), CubeShell.parseGuide("ERROR: null root node"))
    }

    @Test
    fun opensAppsByPackage() {
        shell.openStremio()
        shell.openIpvanish()
        assertTrue(cube.commands.any { it == "monkey -p com.stremio.one -c android.intent.category.LEANBACK_LAUNCHER 1" })
        assertTrue(cube.commands.any { it == "monkey -p com.ixonn.ipvanish -c android.intent.category.LEANBACK_LAUNCHER 1" })
        assertEquals("com.stremio.one", shell.appInFront())
        cube.launches = false
        assertFailsWith<IOException> { shell.openStremio() }
    }

    @Test
    fun reconnectsAfterTheCubeDropsTheConnection() {
        shell.sleep()
        cube.dropConnections()
        shell.wake()
        assertTrue("input keyevent KEYCODE_WAKEUP" in cube.commands)
    }

    @Test
    fun readsVpnState() {
        val wifi = "NetworkAgentInfo{ ni{[type: WIFI[], state: CONNECTED/CONNECTED, reason: (unspecified)"
        assertEquals(VpnState.OFF, CubeShell.parseVpnState(wifi))
        assertEquals(VpnState.ON, CubeShell.parseVpnState("$wifi\nNetworkAgentInfo{ ni{[type: VPN[], state: CONNECTED/CONNECTED,"))
        assertEquals(VpnState.ON, CubeShell.parseVpnState("$wifi nc{[ Transports: WIFI|VPN Capabilities: INTERNET"))
        assertEquals(VpnState.OFF, CubeShell.parseVpnState("$wifi Capabilities: NOT_METERED&INTERNET&NOT_VPN&TRUSTED"))
        assertEquals(VpnState.OFF, CubeShell.parseVpnState("$wifi\ntype: VPN[], state: DISCONNECTED/DISCONNECTED"))
        assertEquals(VpnState.UNKNOWN, CubeShell.parseVpnState("Permission Denial"))
    }
}

/**
 * A minimal debugging service. As on Android 9, approving a key tells only the first connection
 * that asked, for as long as that one stays connected.
 */
private class FakeCube : AutoCloseable {
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    private val sockets = java.util.Collections.synchronizedList(mutableListOf<Socket>())
    val port get() = server.localPort
    val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
    val allowed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    val questions = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var approved = 0
    private var firstToAsk: (() -> Unit)? = null
    @Volatile var launches = true

    init {
        thread(isDaemon = true) {
            try {
                while (true) server.accept().let { sockets += it; thread(isDaemon = true) { serve(it) } }
            } catch (e: IOException) {
                // closed
            }
        }
    }

    fun approveNextQuestion() {
        while (questions.size <= approved) Thread.sleep(20)
        allowed += questions[approved++]
        try {
            firstToAsk?.invoke()
        } catch (e: IOException) {
            // The app that asked has gone.
        }
    }

    fun dropConnections() = sockets.toList().forEach { it.close() }

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        fun send(command: String, a: Int, b: Int, payload: ByteArray = ByteArray(0)) {
            val name = ByteBuffer.wrap(command.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(name).putInt(a).putInt(b).putInt(payload.size)
                .putInt(payload.sumOf { it.toInt() and 0xFF }).putInt(name.inv())
            socket.getOutputStream().write(header.array() + payload)
        }
        fun welcome() = send("CNXN", 0x01000000, 4096, "device::ro.product.model=x;features=shell_v2,cmd".toByteArray())
        val challenge = ByteArray(20) { it.toByte() }
        try {
            while (true) {
                val header = ByteArray(24).also(input::readFully)
                val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val command = String(header, 0, 4)
                val arg0 = fields.getInt(4)
                val payload = ByteArray(fields.getInt(12)).also(input::readFully)
                when (command) {
                    "CNXN" -> send("AUTH", 1, 0, challenge)
                    "AUTH" -> if (arg0 == 3) {
                        firstToAsk = firstToAsk ?: ::welcome
                        questions += String(payload)
                    } else if (allowed.toList().any { signedBy(it, challenge, payload) }) {
                        welcome()
                    } else {
                        send("AUTH", 1, 0, challenge)
                    }
                    "OPEN" -> {
                        val text = String(payload).trimEnd('\u0000').removePrefix("shell,v2,raw:")
                        val reply = answer(text).toByteArray()
                        send("OKAY", 9, arg0)
                        send("WRTE", 9, arg0, packet(1, reply) + packet(3, byteArrayOf(0)))
                        send("CLSE", 9, arg0)
                    }
                }
            }
        } catch (e: EOFException) {
            socket.close()
        } catch (e: IOException) {
            socket.close()
        }
    }

    private fun signedBy(publicKey: String, challenge: ByteArray, signature: ByteArray): Boolean {
        val words = Base64.getDecoder().decode(publicKey.substringBefore(' '))
        val modulus = BigInteger(1, words.copyOfRange(8, 264).reversedArray())
        val padded = BigInteger(1, signature).modPow(BigInteger.valueOf(65537), modulus).toByteArray()
        val digestInfo = "3021300906052b0e03021a05000414".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val expected = byteArrayOf(1) + ByteArray(256 - 3 - digestInfo.size - challenge.size) { -1 } + 0 + digestInfo + challenge
        return padded.contentEquals(expected)
    }

    private fun packet(id: Int, data: ByteArray) =
        ByteBuffer.allocate(5 + data.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(data.size).put(data).array()

    private fun answer(command: String): String {
        if (command.startsWith("settings get")) return "Den\n"
        commands += command
        return when {
            command.startsWith("pm list") -> "package:com.ipvanish.killswitch\npackage:com.ixonn.ipvanish\npackage:com.stremio.one\npackage:app.smarttube.fdroid\n"
            command.startsWith("monkey") -> if (launches) "Events injected: 1\n" else "** No activities found to run, monkey aborted.\n"
            command.startsWith("dumpsys window") -> "  mCurrentFocus=Window{4f1 u0 com.stremio.one/com.stremio.tv.MainActivity}\n"
            else -> "\n"
        }
    }

    override fun close() {
        server.close()
        dropConnections()
    }
}
