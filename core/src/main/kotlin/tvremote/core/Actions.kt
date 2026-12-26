package tvremote.core

/** The keys on the remote. [Controller] decides which device each one goes to. */
enum class Button {
    UP, DOWN, LEFT, RIGHT, OK, BACK,
    VOLUME_UP, VOLUME_DOWN, MUTE,
    FIRE_TV_HOME, FIRE_TV_MENU, FIRE_TV_LIVE,
    TV_HOME, TV_EXIT, CHANNEL_UP, CHANNEL_DOWN, CHANNEL_LIST, GUIDE,
    DIGIT_0, DIGIT_1, DIGIT_2, DIGIT_3, DIGIT_4, DIGIT_5, DIGIT_6, DIGIT_7, DIGIT_8, DIGIT_9, DASH,
}

/** Everything the app can do. Buttons, typed commands and later the AI all choose from this list. */
sealed interface Action {
    data object PowerOn : Action
    data object PowerOff : Action
    data class Press(val button: Button, val times: Int = 1) : Action {
        init {
            require(times in 1..MAX_PRESSES)
        }
    }
    data object PlayPause : Action
    data class Skip(val forward: Boolean) : Action
    data object WatchFireTv : Action
    data object WatchLiveTv : Action
    data object WatchHdmi3 : Action

    /** A channel as it appears on the TV, such as 39-3, or 1110 on Samsung TV Plus. */
    data class WatchChannel(val channel: String) : Action {
        init {
            require(isChannel(channel))
        }
    }

    /** Types a channel on live TV without switching the input first. */
    data class EnterChannel(val channel: String) : Action {
        init {
            require(isChannel(channel))
        }
    }

    /** Opens a channel from the Cube's own live guide, by name. */
    data class WatchCubeChannel(val name: String) : Action

    /** Looks for the last Cube channel in the guide again, because its saved number opened another one. */
    data object WrongCubeChannel : Action
    data object WatchStremio : Action

    /** Opens a show or movie, or an episode of it, at [place]. Without one, the first streaming service that has it is used. */
    data class WatchTitle(
        val title: String,
        val kind: Kind? = null,
        val year: Int? = null,
        val season: Int? = null,
        val episode: Int? = null,
        val place: Place? = null,
    ) : Action

    /** Opens the same episode or movie in another version, with or without something that its title mentions, such as ASL. */
    data class OtherVersion(val without: String? = null, val with: String? = null) : Action

    /** Plays another stream of what Stremio is showing. */
    data class NewStream(val wish: StreamWish = StreamWish.ANY) : Action

    /** Opens a stream from the list that was read last. */
    data class PickStream(val text: String) : Action
    data object WhatsPlaying : Action
    data class SearchStremio(val title: String) : Action
    data object OpenSmartTube : Action
    data class SearchSmartTube(val query: String) : Action

    /** Plays the video that matches best, from [start] seconds if it is given. */
    data class PlayVideo(val query: String, val start: Int? = null) : Action {
        init {
            require(start == null || start in 1..MAX_SECONDS)
        }
    }

    /** Plays what a YouTube channel is streaming right now. */
    data class WatchLiveStream(val name: String) : Action

    /** Jumps to a time in the YouTube video that is playing. */
    data class GoToTime(val seconds: Int) : Action {
        init {
            require(seconds in 0..MAX_SECONDS)
        }
    }

    /** Jumps ahead in the YouTube video that is playing, or back if [seconds] is negative. */
    data class SkipTime(val seconds: Int) : Action {
        init {
            require(seconds != 0 && seconds in -MAX_SECONDS..MAX_SECONDS)
        }
    }

    /** Finds where something happens in the YouTube video that is playing, and jumps there. */
    data class FindMoment(val what: String) : Action

    /** Opens a YouTube channel. The handle is the part of its address after the @, if it is known. */
    data class OpenVideoChannel(val name: String, val handle: String? = null) : Action {
        init {
            require(handle == null || handle.matches(HANDLE))
        }
    }
    data object OpenIpvanish : Action

    /** Opens an app on the Cube by name. */
    data class OpenApp(val name: String) : Action

    /** Gets the Cube ready to show this phone's screen. The phone then asks which screen to use. */
    data object MirrorPhone : Action
    data object StopMirroring : Action

    /** Searches carry a title, which can be misspelled or misread. */
    val isSearch get() = this is WatchTitle || this is SearchStremio || this is SearchSmartTube ||
        this is PlayVideo || this is WatchLiveStream || this is OpenVideoChannel

    companion object {
        const val MAX_PRESSES = 20
        const val MAX_SECONDS = 24 * 3600
        private val HANDLE = Regex("""[\p{L}\p{N}._·-]{3,30}""")
        private val CHANNEL = Regex("""\d{1,4}(-\d{1,3})?""")

        fun isChannel(text: String) = text.matches(CHANNEL)
    }
}

/** Turns common phrases into actions on the phone, with no internet needed. */
object Phrases {
    private val filler = Regex("""\b(please|can you|could you|would you|the|my|a|to|hey|just|now)\b""")
    private val numbers = listOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    )
    private val search = Regex("""^(?:search(?: stremio)?(?: for)?|find|look for|look up)\s+(.+)$""")
    private val watch = Regex("""^(?:watch|play|put on)\s+(.+)$""")
    private val episode = Regex("""^(.+?),?\s+season (\d{1,2})(?:,?\s+episode (\d{1,3}))?$""")
    private val watchWords = Regex("""^(?:(?:go|switch|change|turn|tune|watch|put on|open)\s+)+""")
    private val trailingApp = Regex("""\s+(?:on|in)\s+(?:stremio|(?:the )?(?:fire ?stick|fire ?tv|cube))$""")
    private val onCube = Regex("""^(?:(go to|switch to|change to|turn to|turn on|tune to|watch|play|put on|open) )?(?:the )?(.+?)(?: (?:on|in|through|from) (?:the |my )?(?:fire ?stick|fire ?tv|cube|amazon prime(?: video)?|prime(?: video)?)(?: (?:live )?(?:guide|channels?))?)$""")
    private val videoSearch = listOf(
        Regex("""^(?:search|look on|check) (?:youtube|smart ?tube)(?: for)?\s+(.+)$"""),
        Regex("""^(?:search(?: for)?|find|look for|look up)\s+(.+?)\s+(?:on|in)\s+(?:youtube|smart ?tube)$"""),
    )
    private val videoChannel = listOf(
        Regex("""^(?:go to|open|show|watch|play|put on)\s+(?:the\s+)?(.+?)(?:'s)?\s+(?:youtube channel|channel (?:on|in) (?:youtube|smart ?tube))$"""),
    )
    private val video = Regex("""^(?:go to|open|show|watch|play|put on)\s+(.+?)(?:\s+video)?\s+(?:on|in)\s+(?:youtube|smart ?tube)$""")
    private val liveStream = listOf(
        Regex("""^(?:(?:go to|open|show|watch|play|put on) )?(?:the )?(.+?) live ?stream (?:(?:on|in|from) )?(?:youtube|smart ?tube)$"""),
        Regex("""^(?:(?:go to|open|show|watch|play|put on) )?(?:the )?(.+?) (?:(?:on|in) )?(?:youtube|smart ?tube) live(?: ?stream)?$"""),
    )

    /** "Live" can also mean a concert, so this counts only for TV channels. */
    private val liveOnYouTube = Regex("""^(?:(?:go to|open|show|watch|play|put on) )?(?:the )?(?:live )?(.+?)(?: live)? (?:(?:on|in) )?(?:youtube|smart ?tube)$""")
    private val music = listOf(
        Regex("""^listen to (?!me\b)(.+)$"""),
        Regex("""^(?:play|put on) (.+ (?:song|songs|music|album|playlist|soundtrack))$"""),
        Regex("""^(?:play|put on) (.+ by .+)$"""),
    )
    private val anyMusic = Regex("""^(?:(?:play|put on|listen to|start) )?(?:me )?(?:some |any )?(?:music|songs)$""")
    private val mirror = Regex(
        """^(?:(?:start|open) )?(?:(?:show|see|put|display|mirror|cast|share|project) (?:phone|phone's|phones|screen|(?:phone|phone's|phones) screen)(?: up)?(?: on| in)?(?: (?:big )?(?:screen|tv|fire ?tv|fire ?stick|cube))?|(?:phone |screen ?)?(?:mirror(?:ing)?|casting|sharing)|smart view)$""",
    )
    private val stopMirror = Regex(
        """^(?:(?:stop|end|quit|cancel|close|turn off) (?:(?:phone |screen ?)?(?:mirroring|casting|sharing)(?: (?:phone|screen|phone screen))?|showing (?:phone|screen|phone screen)|smart view)|disconnect(?: (?:phone|screen|phone screen|mirroring|smart view))?)(?: (?:on|from) (?:tv|screen|cube|fire ?tv|fire ?stick))?$""",
    )
    private val newStream = Regex(
        """^(?:(?:find|get|try|pick|play|use|give|choose|switch|open|show)(?: me)? )?(?:new|another|different|other|better|smaller|next) (?:stream|source|link|stream source)$""",
    )
    private val onService = Regex("""^(?:watch|play|put on|open) (.+?) (?:on|in) (hbo max|hbo|max|netflix|prime video|amazon prime|prime|stremio)$""")
    private val app = Regex("""^(?:(?:open|launch|start|run|use|go to|switch to|watch|play|put on|pull up) )?(?:up )?(?:the )?(.+?)(?: app)?(?: (?:on|in) (?:the |my )?(?:fire ?stick|fire ?tv|cube|tv))?$""")
    private val channel = Regex(
        """^(?:(?:go|switch|change|turn|tune|watch|put on|open)\s+)?(?:live tv\s+)?channel\s+(\d{1,4})(?:\s*(?:-|\.|\bdash\b|\bpoint\b|\bdot\b|\s)\s*(\d{1,3}))?$""",
    )

    private val part = Regex("""^(?:go|skip|jump|take me|fast forward|rewind)(?: back| ahead| forward)? to (?:the )?(?:part |bit |point |moment |scene )?((?:where|when) .+)$""")
    private val goTo = listOf(
        Regex("""^(?:go|skip|jump)(?: back| ahead| forward)? to (?:the )?(.+?)(?: mark)?(?: (?:in|into|of|in to)(?: (?:the|this) video)?)?$"""),
        Regex("""^(?:go|skip|jump) (.+?) (?:in|into|in to)(?: (?:the|this) video)?$"""),
    )
    private val skip = Regex("""^((?:go|skip|jump) (?:back|ahead|forward)|skip|rewind|fast forward)(?: by)? (.+)$""")
    private val clock = Regex("""\d{1,4}:[0-5]\d(?::[0-5]\d)?""")
    private val spoken = run {
        val number = """(\d{1,5}|${numbers.joinToString("|")})"""
        Regex("""(?:$number\s*(?:hours?|hrs?|h))?(?:,? and |,? )?(?:$number\s*(?:minutes?|mins?|m))?(?:,? and |,? )?(?:$number\s*(?:seconds?|secs?|s))?""")
    }

    private val joiner = Regex("""\s*(?:,|;|\band then\b|\bthen\b|\band\b)+\s*""", RegexOption.IGNORE_CASE)

    /**
     * Splits "watch the office and turn down the volume" into its steps. Titles such as "tom and
     * jerry" stay whole, because everything after a joining word must be a command by itself.
     */
    fun parseAll(
        input: String,
        channels: Channels = Channels(),
        cube: CubeChannels = CubeChannels(""),
        apps: AppList = AppList(),
    ): List<Action> {
        for (join in joiner.findAll(input)) {
            val first = parse(input.substring(0, join.range.first), channels, cube, apps) ?: continue
            val rest = commands(input.substring(join.range.last + 1), channels, cube, apps) ?: continue
            return listOf(first) + rest
        }
        return listOfNotNull(parse(input, channels, cube, apps))
    }

    private fun commands(input: String, channels: Channels, cube: CubeChannels, apps: AppList): List<Action>? =
        input.split(joiner).map { command(it, channels, cube, apps) ?: return null }

    private fun command(input: String, channels: Channels, cube: CubeChannels, apps: AppList): Action? =
        parse(input, channels, cube, apps)?.takeUnless { it.isSearch }

    fun parse(
        input: String,
        channels: Channels = Channels(),
        cube: CubeChannels = CubeChannels(""),
        apps: AppList = AppList(),
    ): Action? {
        val raw = input.trim().lowercase().trimEnd('.', '!', '?').replace(Regex("""\s+"""), " ")
        val text = raw.replace(filler, " ").replace(Regex("""\s+"""), " ").trim()
        exact(text)?.let { return it }
        volume(text)?.let { return it }
        if (stopMirror.matches(text)) return Action.StopMirroring
        if (mirror.matches(text)) return Action.MirrorPhone
        if (newStream.matches(text)) {
            return Action.NewStream(if ("smaller" in text) StreamWish.SMALLER else if ("better" in text) StreamWish.SHARPER else StreamWish.ANY)
        }
        channel.find(text)?.let { match ->
            return Action.WatchChannel(match.groupValues.drop(1).filter(String::isNotEmpty).joinToString("-"))
        }
        // Titles and times keep their small words, so match them on what was typed.
        val polite = raw.replace(Regex("""^(?:please |can you |could you |would you |hey )+"""), "")
        moment(polite)?.let { return it }
        app.find(polite)?.let { apps.find(it.groupValues[1]) }?.let { return Action.OpenApp(it.name) }
        liveStream(polite, channels, cube)?.let { return it }
        cubeChannel(polite, cube)?.let { return it }
        channels.find(text.replace(watchWords, ""))?.let { return Action.WatchChannel(it) }
        onService.find(polite)?.destructured?.let { (name, service) -> return title(name).copy(place = place(service)) }
        videoSearch.firstNotNullOfOrNull { it.find(polite) }?.let { return Action.SearchSmartTube(it.groupValues[1]) }
        videoChannel.firstNotNullOfOrNull { it.find(polite) }?.let { return Action.OpenVideoChannel(it.groupValues[1]) }
        video.find(polite)?.let { return Action.PlayVideo(it.groupValues[1]) }
        if (anyMusic.matches(polite)) return Action.PlayVideo("popular music mix")
        music.firstNotNullOfOrNull { it.find(polite) }?.let { return Action.PlayVideo(it.groupValues[1].removePrefix("some ")) }
        search.find(polite)?.let { return Action.SearchStremio(it.groupValues[1].replace(trailingApp, "")) }
        return watch.find(polite)?.let { title(it.groupValues[1].replace(trailingApp, "")) }
    }

    private fun liveStream(text: String, channels: Channels, cube: CubeChannels): Action? {
        liveStream.firstNotNullOfOrNull { it.find(text) }?.let { return Action.WatchLiveStream(it.groupValues[1]) }
        val name = liveOnYouTube.find(text)?.takeIf { Regex("""\blive\b""") in text }?.groupValues?.get(1) ?: return null
        return if (channels.find(name) != null || cube.find(name) != null) Action.WatchLiveStream(name) else null
    }

    /** Some channels are named after a show or movie, so "watch batman on the firestick" is left to the title search. */
    private fun cubeChannel(text: String, cube: CubeChannels): Action? {
        val (verb, name) = onCube.find(text)?.destructured ?: return null
        val channel = cube.find(name) ?: return null
        val isTitle = verb in listOf("watch", "play", "put on") && channel.otherNames.isEmpty() && !name.endsWith("channel")
        return if (isTitle) null else Action.WatchCubeChannel(channel.name)
    }

    private fun moment(text: String): Action? {
        part.find(text)?.let { return Action.FindMoment(it.groupValues[1]) }
        goTo.firstNotNullOfOrNull { it.find(text) }?.let { match ->
            seconds(match.groupValues[1])?.let { return Action.GoToTime(it) }
        }
        val (way, time) = skip.find(text)?.destructured ?: return null
        val seconds = seconds(time)?.takeIf { it > 0 } ?: return null
        return Action.SkipTime(if ("back" in way || way.startsWith("rewind")) -seconds else seconds)
    }

    /** Reads "1:30", "90 seconds" and "1 hour and 5 minutes". */
    private fun seconds(text: String): Int? {
        val parts = if (text.matches(clock)) {
            text.split(":").map(String::toInt)
        } else {
            val match = spoken.matchEntire(text)?.takeIf { it.value.isNotEmpty() } ?: return null
            match.groupValues.drop(1).map { if (it.isEmpty()) 0 else it.toIntOrNull() ?: (numbers.indexOf(it) + 1) }
        }
        return parts.fold(0) { total, part -> total * 60 + part }.takeIf { it <= Action.MAX_SECONDS }
    }

    private fun place(name: String) = when (name) {
        "netflix" -> Place.NETFLIX
        "stremio" -> Place.STREMIO
        "hbo max", "hbo", "max" -> Place.HBO_MAX
        else -> Place.PRIME_VIDEO
    }

    private fun title(text: String): Action.WatchTitle {
        val (title, season, number) = episode.find(text)?.destructured ?: return Action.WatchTitle(text)
        return Action.WatchTitle(title, Kind.SERIES, season = season.toInt(), episode = number.toIntOrNull())
    }

    private fun exact(text: String): Action? = when (text) {
        "power on", "turn on", "on", "turn on tv", "turn tv on", "tv on", "turn everything on",
        "turn on everything", "everything on" -> Action.PowerOn
        "power off", "turn off", "off", "turn off tv", "turn tv off", "tv off", "turn everything off",
        "turn off everything", "everything off", "shut everything down", "shut down", "shut off",
        "good night", "goodnight" -> Action.PowerOff
        "stremio", "watch stremio", "open stremio", "start stremio", "launch stremio", "play stremio",
        "put on stremio" -> Action.WatchStremio
        "youtube", "open youtube", "watch youtube", "smarttube", "smart tube", "open smarttube", "open smart tube",
        "watch smarttube", "launch smarttube" -> Action.OpenSmartTube
        "live tv", "watch live tv", "go live tv", "switch live tv", "open live tv", "put on live tv", "antenna",
        "watch antenna" -> Action.WatchLiveTv
        "fire tv", "watch fire tv", "go fire tv", "switch fire tv", "fire stick", "firestick", "cube" -> Action.WatchFireTv
        "hdmi 3", "hdmi three", "watch hdmi 3", "go hdmi 3", "switch hdmi 3" -> Action.WatchHdmi3
        "channel up", "next channel" -> Action.Press(Button.CHANNEL_UP)
        "channel down", "previous channel" -> Action.Press(Button.CHANNEL_DOWN)
        "guide", "open guide", "show guide", "tv guide" -> Action.Press(Button.GUIDE)
        "channel list", "channels", "show channels" -> Action.Press(Button.CHANNEL_LIST)
        "live channels", "fire tv live channels", "prime live channels" -> Action.Press(Button.FIRE_TV_LIVE)
        "what's playing", "what is playing", "whats playing", "what's this", "what is this", "what's on", "what is on",
        "what's on tv", "what am i watching" -> Action.WhatsPlaying
        "wrong channel", "that's wrong channel", "that is wrong channel", "it's wrong channel" -> Action.WrongCubeChannel
        "tv home", "tv menu", "open tv menu" -> Action.Press(Button.TV_HOME)
        "ipvanish", "open ipvanish", "vpn", "open vpn", "start ipvanish", "launch ipvanish" -> Action.OpenIpvanish
        "play", "pause", "resume", "unpause", "play pause", "pause it", "play it", "stop" -> Action.PlayPause
        "rewind", "skip back", "go back 10 seconds" -> Action.Skip(forward = false)
        "fast forward", "skip", "skip ahead", "skip forward" -> Action.Skip(forward = true)
        "mute", "unmute", "mute tv", "unmute tv", "mute it", "mute sound" -> Action.Press(Button.MUTE)
        "home", "go home", "home screen", "go home screen" -> Action.Press(Button.FIRE_TV_HOME)
        "back", "go back" -> Action.Press(Button.BACK)
        "menu", "open menu" -> Action.Press(Button.FIRE_TV_MENU)
        "up", "go up", "move up" -> Action.Press(Button.UP)
        "down", "go down", "move down" -> Action.Press(Button.DOWN)
        "left", "go left", "move left" -> Action.Press(Button.LEFT)
        "right", "go right", "move right" -> Action.Press(Button.RIGHT)
        "ok", "okay", "select", "enter", "press ok" -> Action.Press(Button.OK)
        "louder", "make it louder" -> Action.Press(Button.VOLUME_UP, 3)
        "quieter", "make it quieter", "softer" -> Action.Press(Button.VOLUME_DOWN, 3)
        else -> null
    }

    private val volumePattern = Regex(
        """^(?:turn )?(?:volume|sound|it) (up|down)(?: (?:by )?(\d{1,3}|[a-z]+))?$|^turn (up|down) (?:volume|sound|it)(?: (?:by )?(\d{1,3}|[a-z]+))?$""",
    )

    private fun volume(text: String): Action? {
        val match = volumePattern.find(text) ?: return null
        val direction = match.groupValues[1] + match.groupValues[3]
        val amount = match.groupValues[2] + match.groupValues[4]
        val times = when {
            amount.isEmpty() -> 3
            amount[0].isDigit() -> amount.toInt()
            else -> (numbers.indexOf(amount) + 1).takeIf { it > 0 } ?: return null
        }.coerceIn(1, Action.MAX_PRESSES)
        return Action.Press(if (direction == "up") Button.VOLUME_UP else Button.VOLUME_DOWN, times)
    }
}
