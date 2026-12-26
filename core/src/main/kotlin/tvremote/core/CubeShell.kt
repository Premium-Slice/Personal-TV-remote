package tvremote.core

import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import kotlin.math.abs

enum class VpnState { ON, OFF, UNKNOWN }

/** The key that identifies this phone to the Cube's debugging service. */
class CubeKey(val privateKey: ByteArray, val publicKey: ByteArray) {
    internal fun toKeyPair() = AdbKeyPair(
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateKey)),
        publicKey,
    )

    companion object {
        fun generate(scratch: File): CubeKey {
            val private = File(scratch, "key")
            val public = File(scratch, "key.pub")
            try {
                AdbKeyPair.generate(private, public)
                val pem = private.readLines().filterNot { it.startsWith("-----") }.joinToString("")
                return CubeKey(Base64.getDecoder().decode(pem), public.readBytes() + 0)
            } finally {
                private.delete()
                public.delete()
            }
        }
    }
}

/**
 * Opens apps and links on the Cube and reads its state over ADB. Callers choose from fixed
 * operations, and the only free text (a search) is URL-encoded before it reaches the shell.
 */
class CubeShell(private val host: String, private val key: CubeKey, private val port: Int = 5555) :
    CubeApps, CubeGuide, CubeScreen, AutoCloseable {
    private var connection: Dadb? = null

    /**
     * Asks for this phone to be allowed, and waits until someone chooses Always allow on the TV.
     *
     * The Cube reports the answer to whichever device asked first and is still connected, which can
     * be another app on this phone. So the answer is found by trying the key again, not by waiting
     * for a reply. The same key must be used on every attempt, or an earlier approval is lost.
     */
    fun requestApproval(waitMillis: Long = 120_000) {
        if (isApproved()) return
        val end = System.nanoTime() + waitMillis * 1_000_000
        // The TV keeps asking only while this connection stays open.
        AdbHandshake(host, port, key).use { prompt ->
            if (prompt.authenticate(offerKey = true)) return
            while (System.nanoTime() < end) {
                Thread.sleep(1500)
                try {
                    if (isApproved()) return
                } catch (e: IOException) {
                    // One missed answer does not end the wait.
                }
            }
        }
        throw IOException("The Cube hasn't allowed this device yet. Choose Always allow on the TV, then tap Continue again")
    }

    private fun isApproved(): Boolean = AdbHandshake(host, port, key).use { it.authenticate(offerKey = false) }

    @Synchronized
    private fun connect(): Dadb {
        close()
        val dadb = Dadb.create(host, port, key.toKeyPair(), connectTimeout = 3000, socketTimeout = 10_000)
        connection = dadb
        return dadb
    }

    fun deviceName(): String = run("settings get global device_name").trim().takeUnless { it == "null" }.orEmpty()

    override fun openStremio() = open(STREMIO)

    override fun searchStremio(title: String) = view("stremio:///search?search=${encode(title)}", STREMIO, "Stremio")

    override fun openTitle(title: Title, season: Int?, episode: Int?) {
        val video = if (title.kind == Kind.MOVIE) "/${title.id}" else if (season != null && episode != null) "/${title.id}:$season:$episode" else ""
        view("stremio:///detail/${title.kind.id}/${title.id}$video", STREMIO, "Stremio")
    }

    override fun openSmartTube() = open(smartTube())

    override fun searchSmartTube(query: String) =
        view("https://www.youtube.com/results?search_query=${encode(query)}", smartTube(), "SmartTube")

    // SmartTube plays the first result when a search link says method=play.
    override fun playVideo(query: String) =
        view("https://www.youtube.com/results?search_query=${encode(query)}&method=play", smartTube(), "SmartTube")

    override fun openVideo(id: String, start: Int?) =
        view("https://www.youtube.com/watch?v=${encode(id)}" + if (start == null) "" else "&t=$start", smartTube(), "SmartTube")

    override fun playback(): Playback? = nowPlaying()?.takeIf { it.app == smartTube() }?.playback

    override fun nowPlaying(): NowPlaying? {
        val name = appInFront() ?: return null
        return NowPlaying(name, parsePlayback(run("cat /proc/uptime; dumpsys media_session"), name))
    }

    override fun openLink(source: Source) {
        require(source.link.matches(LINK))
        // Netflix ignores the title in a link unless it is told that the link came from outside.
        val number = NETFLIX.find(source.link)?.groupValues?.get(1)
        val extras = if (number == null) "" else "-f 0x10808000 -e source 30 -e amzn_deeplink_data $number "
        view(source.link, extras + source.place.app, source.place.label)
    }

    override fun readScreen(): List<ScreenItem> = parseScreen(run("uiautomator dump $SCREEN >/dev/null; cat $SCREEN; rm -f $SCREEN"))

    override fun move(direction: Direction, times: Int) {
        require(times in 1..MAX_ROWS)
        run("input keyevent" + " KEYCODE_DPAD_$direction".repeat(times))
    }

    override fun openVideoChannel(path: String) =
        view("https://www.youtube.com/" + path.split('/').joinToString("/") { encode(it).replace("%40", "@") }, smartTube(), "SmartTube")

    override fun openApp(id: String) {
        require(id.matches(PACKAGE_NAME))
        open(id)
    }

    override fun openMirroring() {
        val reply = run("am start -n $MIRRORING")
        if ("Error" in reply) throw IOException("The Cube's mirroring screen didn't open")
    }

    override fun installedApps(): Set<String> = listOf("LEANBACK_LAUNCHER", "LAUNCHER").flatMap { category ->
        val reply = run("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.$category")
        ACTIVITY.findAll(reply).map { it.groupValues[1] }
    }.toSet()

    override fun goHome() {
        run("input keyevent KEYCODE_HOME")
    }

    override fun readGuide(): GuideView =
        parseGuide(run("uiautomator dump $SCREEN >/dev/null; cat $SCREEN; rm -f $SCREEN"))

    override fun moveInGuide(rows: Int) {
        require(rows in -MAX_ROWS..MAX_ROWS)
        run("input keyevent" + (if (rows > 0) " KEYCODE_DPAD_DOWN" else " KEYCODE_DPAD_UP").repeat(abs(rows)))
    }

    override fun openHighlighted() {
        run("input keyevent KEYCODE_DPAD_CENTER")
    }

    override fun lastChannelNumber(): Int? = CHANNEL.findAll(run("logcat -d -v brief -t 4000")).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    override fun openCubeChannel(number: Int) {
        val reply = run("am start -a android.intent.action.VIEW -d content://android.media.tv/channel/$number")
        if ("Error" in reply) throw IOException("The Cube didn't open that channel")
    }

    override fun openIpvanish() =
        open(installed("IPVanish") { "ipvanish" in it && "kill" !in it })

    private fun smartTube() = installed("SmartTube") { "smarttube" in it || it == "com.teamsmart.videomanager.tv" }

    /** Text is limited to plain characters, and quoted so the shell cannot act on it. */
    override fun type(text: String) {
        require(text.all { it in ' '..'~' })
        // "input text" reads %s as a space.
        run("input text '" + text.replace("'", "'\\''").replace(" ", "%s") + "'")
    }

    override fun deleteLetters(count: Int) {
        require(count in 1..MAX_DELETES)
        run("input keyevent" + " KEYCODE_DEL".repeat(count))
    }

    // Deletes both ways instead of jumping to the end first, because outside a text box "End" can scroll a list.
    override fun clearText() {
        deleteLetters(MAX_DELETES)
        run("input keyevent" + " KEYCODE_FORWARD_DEL".repeat(MAX_DELETES))
    }

    /** On Fire TV's on-screen keyboard, the play/pause key is a shortcut for Next. */
    fun finishTyping() {
        run("input keyevent KEYCODE_MEDIA_PLAY_PAUSE")
    }

    override fun vpnState(): VpnState = parseVpnState(run("dumpsys connectivity"))

    override fun sleep() {
        run("input keyevent KEYCODE_SLEEP")
    }

    override fun wake() {
        run("input keyevent KEYCODE_WAKEUP")
    }

    /** What is on screen, or null when it cannot be read. */
    override fun appInFront(): String? = FOCUS.find(run("dumpsys window"))?.groupValues?.get(1)

    private fun installed(label: String, matches: (String) -> Boolean): String =
        run("pm list packages").lines()
            .map { it.removePrefix("package:").trim() }
            .firstOrNull { it.matches(PACKAGE_NAME) && matches(it) }
            ?: throw IOException("$label is not installed on the Cube")

    private fun encode(text: String) =
        URLEncoder.encode(text.trim().take(100), "UTF-8").replace("+", "%20").replace("*", "%2A")

    private fun view(link: String, name: String, label: String) {
        val reply = run("am start -a android.intent.action.VIEW -d '$link' $name")
        if ("Error" in reply) throw IOException("$label did not open. Is it installed on the Cube?")
    }

    private fun open(name: String) {
        for (category in listOf("LEANBACK_LAUNCHER", "LAUNCHER")) {
            val reply = run("monkey -p $name -c android.intent.category.$category 1")
            if ("Events injected: 1" in reply) return
        }
        throw IOException("$name did not open on the Cube")
    }

    @Synchronized
    private fun run(command: String): String {
        val existing = connection
        if (existing != null) {
            try {
                return existing.shell(command).allOutput
            } catch (e: IOException) {
                // The Cube drops idle connections when it sleeps. Every command here is safe to repeat.
            }
        }
        try {
            return connect().shell(command).allOutput
        } catch (e: IOException) {
            close()
            throw IOException("The Cube did not accept the app connection. Check that ADB Debugging is on", e)
        }
    }

    @Synchronized
    override fun close() {
        connection?.close()
        connection = null
    }

    companion object {
        const val STREMIO = "com.stremio.one"
        const val MAX_DELETES = 100
        private const val MIRRORING = "com.amazon.cast.sink/.DisplayMirroringSinkActivity"
        private const val MAX_ROWS = 500
        private const val SCREEN = "/sdcard/tvremote.xml"
        private val LINK = Regex("""https://(play\.hbomax\.com|www\.netflix\.com|app\.primevideo\.com)/[\w./?=-]+""")
        private val NETFLIX = Regex("""netflix\.com/\w+/(\d+)""")
        private val CHANNEL = Regex("""android\.media\.tv/channel/(\d{1,9})""")
        private val NODE = Regex("<node [^>]*>")
        private val ATTRIBUTE = Regex("""([\w-]+)="([^"]*)"""")
        private val BOUNDS = Regex("""\[(\d+),(\d+)]\[(\d+),(\d+)]""")
        private val ESCAPE = Regex("&(#\\d{1,6}|#x[0-9a-fA-F]{1,5}|amp|lt|gt|quot|apos);")
        private val SPACES = Regex("\\s+")

        /** Channel names are the narrow column on the left. Programs start further right. */
        internal fun parseGuide(screen: String): GuideView {
            val rows = NODE.findAll(screen).mapNotNull { node ->
                val values = ATTRIBUTE.findAll(node.value).associate { it.groupValues[1] to it.groupValues[2] }
                val text = values["text"].orEmpty().ifEmpty { values["content-desc"].orEmpty() }
                val (left, top, right) = BOUNDS.matchEntire(values["bounds"].orEmpty())?.destructured ?: return@mapNotNull null
                if (text.isBlank() || left.toInt() !in 190..240 || right.toInt() > 470 || top.toInt() <= 300) return@mapNotNull null
                Triple(top.toInt(), unescape(text).replace(SPACES, " ").trim(), values["focused"] == "true" || values["selected"] == "true")
            }.sortedBy { it.first }.toList()
            return GuideView(rows.map { it.second }, rows.indexOfFirst { it.third }.takeIf { it >= 0 })
        }

        internal fun parseScreen(screen: String): List<ScreenItem> = NODE.findAll(screen).mapNotNull { node ->
            val values = ATTRIBUTE.findAll(node.value).associate { it.groupValues[1] to it.groupValues[2] }
            val text = unescape(values["text"].orEmpty().ifEmpty { values["content-desc"].orEmpty() }).trim()
            val (left, top, right, bottom) = BOUNDS.matchEntire(values["bounds"].orEmpty())?.destructured ?: return@mapNotNull null
            val highlighted = values["focused"] == "true"
            if (text.isEmpty() && !highlighted) null else ScreenItem(text, left.toInt(), top.toInt(), right.toInt(), bottom.toInt(), highlighted)
        }.toList()

        private fun unescape(text: String) = ESCAPE.replace(text) { match ->
            when (val code = match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val value = if (code[1] == 'x') code.drop(2).toInt(16) else code.drop(1).toInt()
                    if (Character.isValidCodePoint(value)) String(Character.toChars(value)) else ""
                }
            }
        }

        private val ACTIVITY = Regex("""^\s*([A-Za-z][A-Za-z0-9_.]*)/\S+""", RegexOption.MULTILINE)
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_.]*")
        private val FOCUS = Regex("""mCurrentFocus=Window\{\S+ \S+ ([A-Za-z0-9_.]+)/""")
        private val NETWORK = Regex("""NetworkAgentInfo\s*\{""")
        private val VPN = Regex("""type: VPN\[[^]]*], state: CONNECTED/CONNECTED|\bVPN CONNECTED\b|Transports: [A-Z|]*VPN""")

        private val PLAYBACK = Regex("""state=PlaybackState \{state=(\d+), position=(-?\d+).*?updated=(\d+)""")
        private val DESCRIPTION = Regex("""metadata:.*?description=(.*)""")
        private const val PLAYING = "3"

        /** The position is as old as its last update, so the time since then is added while it plays. */
        internal fun parsePlayback(dump: String, name: String): Playback? {
            val session = dump.split(Regex("""(?=\n\s+package=)""")).firstOrNull { it.trimStart().lineSequence().first() == "package=$name" }
            val (state, position, updated) = PLAYBACK.find(session ?: return null)?.destructured ?: return null
            var millis = position.toLong()
            val uptime = dump.trimStart().substringBefore(' ').toDoubleOrNull()
            if (state == PLAYING && uptime != null) millis += ((uptime * 1000).toLong() - updated.toLong()).coerceAtLeast(0)
            val description = DESCRIPTION.find(session)?.groupValues?.get(1).orEmpty().trim()
            val known = description.split(", ").dropLastWhile { it == "null" }.joinToString(", ")
            return Playback(known, (millis / 1000).toInt().coerceAtLeast(0))
        }

        internal fun parseVpnState(dump: String): VpnState = when {
            VPN.containsMatchIn(dump) -> VpnState.ON
            NETWORK.containsMatchIn(dump) -> VpnState.OFF
            else -> VpnState.UNKNOWN
        }
    }
}
