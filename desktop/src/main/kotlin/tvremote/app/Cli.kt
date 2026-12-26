package tvremote.app

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.io.PrintStream
import java.security.GeneralSecurityException
import kotlin.system.exitProcess
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import tvremote.core.Action
import tvremote.core.AppList
import tvremote.core.Broadlink
import tvremote.core.Channels
import tvremote.core.Controller
import tvremote.core.CubeChannels
import tvremote.core.CubeShell
import tvremote.core.FireTv
import tvremote.core.OnlineVideos
import tvremote.core.Outcome
import tvremote.core.Phrases
import tvremote.core.Recent
import tvremote.core.Steps
import tvremote.core.TextSync
import tvremote.core.Video

private const val HELP = """TV Remote command line

  tv do "watch channel 39-3"           Do something in plain words
  tv run ACTION [options]              Do one exact action, such as: tv run watch_title --text "The Office" --season 3 --episode 4
  tv steps -                           Do up to 8 actions, given as JSON on standard input
  tv type "text" [--enter]             Type into the text box that is open on the Fire TV
  tv status                            Show what the Fire TV is doing
  tv list actions|apps|channels|cube-channels
  tv guide                             Instructions for an AI assistant

Options for run: --text --kind --year --season --episode --seconds --times --handle
Add --json to any command for JSON output, or --dry-run to see the steps without doing them."""

/** The launcher passes the arguments this way, because Java on Windows can lose letters in them. */
fun main() {
    val words = System.getenv("TV_REMOTE_ARGS").orEmpty().split('\u001F').filterIndexed { index, _ -> index > 0 }
    val code = Cli(DesktopPlatform.open(), System.out, System.err) { FileInputStream(FileDescriptor.`in`).reader().readText() }.run(words)
    System.out.flush()
    // Connections can leave threads behind.
    exitProcess(code)
}

/** Does one command and ends. It can do only what the remote's own list of actions allows. */
class Cli(
    private val platform: DesktopPlatform,
    private val out: PrintStream,
    private val err: PrintStream,
    private val connect: (Config, Cli) -> Tv = ::connectTv,
    private val input: () -> String,
) {
    /** The parts of a connected TV that commands need. */
    class Tv(val controller: Controller, val shell: CubeShell, val buttons: FireTv)

    /** Shown to the person or assistant, with the exit code that goes with it. */
    private class Stop(val code: Int, message: String) : Exception(message)

    private val store = ConfigStore(platform.storage)
    private val config = store.load()
    private val channels = Channels(config.channels ?: Channels.builtIn)

    // The window can save changes meanwhile, so only the learned part is replaced.
    internal val cubeChannels = CubeChannels(saved = config.cubeNumbers) { store.save(store.load().copy(cubeNumbers = it)) }
    internal val apps = AppList(config.apps) { store.save(store.load().copy(apps = it)) }
    internal val recent: Recent = readRecent()
    private var json = false

    internal fun note(text: String) = err.println(text)

    fun run(arguments: List<String>): Int {
        json = "--json" in arguments
        val words = arguments - setOf("--json")
        return try {
            when (words.firstOrNull()) {
                null, "help", "--help", "-h", "/?" -> say(HELP)
                "guide" -> say(javaClass.getResourceAsStream("/assistant-guide.md")!!.use { it.readBytes().decodeToString().trim() })
                "list" -> list(words.drop(1))
                "do" -> perform(words.drop(1)) { rest -> phrase(rest.joinToString(" ")) }
                "run" -> perform(words.drop(1)) { rest -> listOf(step(options(rest))) }
                "steps" -> perform(words.drop(1), ::steps)
                "type" -> type(words.drop(1))
                "status" -> status()
                else -> throw Stop(USAGE, "There is no command called ${words.first()}. Run \"tv help\" to see them all")
            }
        } catch (e: Stop) {
            fail(e.code, e.message!!)
        } catch (e: IOException) {
            fail(FAILED, e.message ?: "The command failed")
        }
    }

    private fun say(text: String): Int {
        out.println(if (json) JSONObject().put("ok", true).put("text", text) else text)
        return OK
    }

    private fun fail(code: Int, message: String): Int {
        if (json) out.println(JSONObject().put("ok", false).put("status", STATUS.getValue(code)).put("message", message)) else err.println(message)
        return code
    }

    private fun list(words: List<String>): Int {
        val items = when (words.singleOrNull()) {
            "actions" -> Steps.names
            "apps" -> apps.all.map { it.name }
            "channels" -> channels.numbers.map { "${it.key}: ${it.value}" }
            "cube-channels" -> cubeChannels.all.map { it.name }
            else -> throw Stop(USAGE, "Use: tv list actions, apps, channels or cube-channels")
        }
        out.println(if (json) JSONObject().put("ok", true).put("items", JSONArray(items)) else items.joinToString("\n"))
        return OK
    }

    private fun phrase(text: String): List<Action> {
        if (text.isBlank()) throw Stop(USAGE, "Use: tv do \"what you want\"")
        return Phrases.parseAll(text, channels, cubeChannels, apps).ifEmpty {
            throw Stop(NOT_UNDERSTOOD, "I don't know that one. Use \"tv run\" with an action from \"tv list actions\"")
        }
    }

    private fun options(words: List<String>): JSONObject {
        val action = words.firstOrNull() ?: throw Stop(USAGE, "Use: tv run ACTION [options]. Run \"tv list actions\" to see them all")
        val json = JSONObject().put("action", action)
        for (pair in words.drop(1).chunked(2)) {
            val name = pair[0].removePrefix("--")
            val value = pair.getOrNull(1)
            if (!pair[0].startsWith("--") || name !in TEXTS + NUMBERS || value == null) throw Stop(USAGE, "I don't know what ${pair.joinToString(" ")} means. Run \"tv help\"")
            json.put(name, if (name in TEXTS) value else value.toIntOrNull() ?: throw Stop(USAGE, "--$name needs a whole number"))
        }
        return json
    }

    private fun steps(words: List<String>): List<Action> {
        val text = if (words == listOf("-")) input() else words.joinToString(" ")
        val list = try {
            JSONArray(text.trim().removePrefix("\uFEFF"))
        } catch (e: JSONException) {
            throw Stop(USAGE, "The steps must be a JSON list, such as [{\"action\":\"power_on\"}]")
        }
        if (list.length() !in 1..Steps.MAX) throw Stop(USAGE, "Give 1 to ${Steps.MAX} steps")
        return List(list.length()) { step(list.optJSONObject(it) ?: throw Stop(USAGE, "Each step must be a JSON object")) }
    }

    private fun step(json: JSONObject): Action {
        val name = json.optString("action")
        if (name !in Steps.names) throw Stop(USAGE, "There is no action called $name. Run \"tv list actions\" to see them all")
        return try {
            Steps.read(json, channels, cubeChannels)
        } catch (e: IllegalArgumentException) {
            throw Stop(USAGE, "$name has a missing or wrong value. Run \"tv guide\" to see what it needs")
        } catch (e: JSONException) {
            throw Stop(USAGE, "$name has a missing or wrong value. Run \"tv guide\" to see what it needs")
        }
    }

    /** Runs the steps in order, and stops at the first one that does not work. */
    private fun perform(words: List<String>, read: (List<String>) -> List<Action>): Int {
        val steps = read(words - setOf("--dry-run"))
        if ("--dry-run" in words) {
            out.println(if (json) JSONObject().put("ok", true).put("steps", JSONArray(steps.map(Action::toString))) else steps.joinToString("\n"))
            return OK
        }
        val tv = connect()
        val results = JSONArray()
        var code = OK
        try {
            for ((index, action) in steps.withIndex()) {
                if (index > 0 && steps[index - 1].watching != null) Thread.sleep(AFTER_SWITCH_MILLIS)
                val outcome = tv.controller.perform(action)
                code = outcome.code
                var message = outcome.text
                if (outcome is Outcome.VpnNotOn) {
                    val opened = tv.controller.perform(Action.OpenIpvanish) !is Outcome.Failed
                    message += if (opened) " IPVanish is open on the TV. Connect it there, then do this again" else ". Open it on the TV and connect"
                }
                results.put(JSONObject().put("step", action.toString()).put("status", outcome.status).put("message", message))
                if (!json) (if (code == OK) out else err).println(message)
                if (code != OK) break
            }
        } finally {
            saveRecent(tv.controller.recent)
            tv.shell.close()
        }
        if (json) out.println(JSONObject().put("ok", code == OK).put("status", STATUS.getValue(code)).put("results", results))
        return code
    }

    private fun type(words: List<String>): Int {
        val text = (words - setOf("--enter")).joinToString(" ")
        val enter = "--enter" in words
        if (text.isEmpty() && !enter) throw Stop(USAGE, "Use: tv type \"text\" [--enter]")
        if (text.length > MAX_TYPED) throw Stop(USAGE, "That text is longer than $MAX_TYPED letters")
        val tv = connect()
        tv.shell.use {
            TextSync(tv.buttons, tv.shell).update(text)
            if (enter) tv.shell.finishTyping()
        }
        return say("Typed on the TV")
    }

    private fun status(): Int {
        val tv = connect()
        val answer = tv.shell.use { shell ->
            val front = shell.appInFront()
            val playback = shell.playback()
            JSONObject().put("ok", true)
                .put("app", apps.all.firstOrNull { it.id == front }?.name ?: front ?: JSONObject.NULL)
                .put("ipvanish", shell.vpnState().name.lowercase())
                .put("video", playback?.description ?: JSONObject.NULL)
                .put("video_seconds", playback?.seconds ?: JSONObject.NULL)
        }
        if (json) {
            out.println(answer)
        } else {
            out.println("App on the Fire TV: ${answer.get("app")}")
            out.println("IPVanish: ${answer.get("ipvanish")}")
            if (!answer.isNull("video")) out.println("YouTube video: ${answer.get("video")}, at ${answer.get("video_seconds")} seconds")
        }
        return OK
    }

    private fun connect(): Tv {
        if (!config.isComplete) throw Stop(NOT_SET_UP, "Open the TV Remote window and finish setup first")
        return connect(config, this)
    }

    private fun readRecent(): Recent = try {
        val saved = JSONObject(platform.recent.read() ?: "{}")
        val video = saved.optJSONObject("video")?.let { Video(it.getString("id"), it.getString("title"), it.getString("channel")) }
        Recent(video, saved.optLong("openedAt"), saved.optString("cubeChannel").ifEmpty { null })
    } catch (e: GeneralSecurityException) {
        Recent()
    } catch (e: JSONException) {
        Recent()
    }

    private fun saveRecent(new: Recent) {
        if (new == recent) return
        val saved = JSONObject().put("openedAt", new.openedAt)
        new.video?.let { saved.put("video", JSONObject().put("id", it.id).put("title", it.title).put("channel", it.channel)) }
        new.cubeChannel?.let { saved.put("cubeChannel", it) }
        platform.recent.write(saved.toString())
    }

    private val Outcome.code
        get() = when (this) {
            is Outcome.Confirmed, is Outcome.Sent, is Outcome.Told -> OK
            is Outcome.Failed, Outcome.Cancelled -> FAILED
            is Outcome.VpnNotOn -> VPN_OFF
        }

    private val Outcome.status
        get() = when (this) {
            is Outcome.Confirmed -> "confirmed"
            is Outcome.Sent -> "sent"
            is Outcome.Told -> "answer"
            else -> STATUS.getValue(code)
        }

    companion object {
        const val OK = 0
        const val FAILED = 1
        const val USAGE = 2
        const val VPN_OFF = 3
        const val NOT_SET_UP = 4
        const val NOT_UNDERSTOOD = 5
        private val STATUS = mapOf(
            OK to "ok",
            FAILED to "failed",
            USAGE to "wrong_usage",
            VPN_OFF to "vpn_not_on",
            NOT_SET_UP to "not_set_up",
            NOT_UNDERSTOOD to "not_understood",
        )
        private val TEXTS = listOf("text", "kind", "handle")
        private val NUMBERS = listOf("year", "season", "episode", "seconds", "times")
        private const val MAX_TYPED = 200
    }
}

private fun connectTv(config: Config, cli: Cli): Cli.Tv {
    val cube = config.cube!!
    val shell = CubeShell(cube.host, config.key!!)
    val buttons = FireTv(cube.host, cube.token, cube.certificate)
    val controller = Controller(
        Broadlink(config.hub!!),
        buttons,
        shell,
        videos = OnlineVideos({ config.youTube }, { (config.gemini as? GeminiChoice.Key)?.key }),
        screen = shell,
        guide = shell,
        cubeChannels = cli.cubeChannels,
        appList = cli.apps,
        onSearch = { if (it != null) cli.note("Looking for $it in the Cube's guide. The first time can take several minutes") },
        now = System::currentTimeMillis,
        recent = cli.recent,
    )
    return Cli.Tv(controller, shell, buttons)
}
