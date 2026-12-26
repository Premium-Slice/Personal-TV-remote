package tvremote.core

import java.io.IOException
import org.json.JSONObject

/** Reads steps that an AI wrote as JSON. It can only choose from this fixed list. */
object Steps {
    const val MAX = 8
    private const val MAX_TEXT = 100
    private val LAST_NUMBER = Regex("""\d{1,4}(-\d{1,3})?$""")

    private val VERSION = Regex("""^(without|with) (.+)$""", RegexOption.IGNORE_CASE)

    private val simple = mapOf(
        "power_on" to Action.PowerOn,
        "power_off" to Action.PowerOff,
        "fire_tv" to Action.WatchFireTv,
        "live_tv" to Action.WatchLiveTv,
        "hdmi_3" to Action.WatchHdmi3,
        "open_stremio" to Action.WatchStremio,
        "open_smarttube" to Action.OpenSmartTube,
        "wrong_channel" to Action.WrongCubeChannel,
        "mirror_phone" to Action.MirrorPhone,
        "stop_mirroring" to Action.StopMirroring,
        "open_ipvanish" to Action.OpenIpvanish,
        "whats_playing" to Action.WhatsPlaying,
        "play_pause" to Action.PlayPause,
        "rewind" to Action.Skip(forward = false),
        "fast_forward" to Action.Skip(forward = true),
    )
    private val buttons = Button.entries.filterNot { it.name.startsWith("DIGIT") || it == Button.DASH }
        .associateBy { it.name.lowercase() }

    /** What [read] accepts as the place for a title. */
    val places: List<String> = Place.entries.map { it.name.lowercase() }

    /** Every action that [read] knows. */
    val names: List<String> = simple.keys.toList() + listOf(
        "watch_title", "watch_channel", "watch_cube_channel", "open_app",
        "search_stremio", "search_smarttube", "play_video", "watch_live_stream",
        "open_video_channel", "go_to_time", "skip_time", "find_moment", "other_version", "new_stream",
    ) + buttons.keys

    /** Anything outside the list stops the whole plan. */
    fun read(json: JSONObject, channels: Channels, cube: CubeChannels): Action {
        val name = json.getString("action")
        val text = json.optString("text").filterNot(Char::isISOControl).trim().take(MAX_TEXT)
        simple[name]?.let { return it }
        return when (name) {
            "watch_channel" -> channel(text, channels, cube)
            "open_app" -> Action.OpenApp(required(text))
            "watch_cube_channel" -> Action.WatchCubeChannel(required(text))
            "watch_title" -> Action.WatchTitle(
                required(text),
                Kind.entries.firstOrNull { it.id == json.optString("kind") },
                json.optInt("year").takeIf { it in 1880..2100 },
                json.optInt("season").takeIf { it in 1..99 },
                json.optInt("episode").takeIf { it in 1..999 },
                Place.entries.firstOrNull { it.name.lowercase() == json.optString("place") },
            )
            "other_version" -> version(text)
            "new_stream" -> Action.NewStream(StreamWish.entries.firstOrNull { it.name.lowercase() == text.lowercase() } ?: StreamWish.ANY)
            "search_stremio" -> Action.SearchStremio(required(text))
            "watch_live_stream" -> Action.WatchLiveStream(required(text))
            "search_smarttube" -> Action.SearchSmartTube(required(text))
            "play_video" -> Action.PlayVideo(required(text), json.optInt("seconds").takeIf { it > 0 })
            "go_to_time" -> Action.GoToTime(json.getInt("seconds"))
            "skip_time" -> Action.SkipTime(json.getInt("seconds"))
            "find_moment" -> Action.FindMoment(required(text))
            "open_video_channel" -> Action.OpenVideoChannel(required(text), json.optString("handle").trim().removePrefix("@").ifEmpty { null })
            else -> Action.Press(
                requireNotNull(buttons[name]) { "Unknown action" },
                json.optInt("times", 1).coerceIn(1, Action.MAX_PRESSES),
            )
        }
    }

    private fun version(text: String): Action {
        val (way, what) = VERSION.find(text)?.destructured ?: return Action.OtherVersion()
        return if (way.lowercase() == "with") Action.OtherVersion(with = what) else Action.OtherVersion(without = what)
    }

    /** Gemini sometimes answers with a channel's name, or its name and number, instead of only the number. */
    private fun channel(text: String, channels: Channels, cube: CubeChannels): Action {
        val number = text.replace('.', '-')
        if (Action.isChannel(number)) return Action.WatchChannel(number)
        channels.find(text)?.let { return Action.WatchChannel(it) }
        LAST_NUMBER.find(number)?.value?.takeIf { it in channels.numbers.values }?.let { return Action.WatchChannel(it) }
        cube.find(text)?.let { return Action.WatchCubeChannel(it.name) }
        throw IOException("I couldn't find a channel called ${text.take(40)} in your lists")
    }

    private fun required(text: String) = text.also { require(it.isNotEmpty()) }
}
