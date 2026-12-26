package tvremote.core

import java.io.IOException

interface Hub {
    fun send(code: TvCode)
}

interface CubeButtons {
    fun press(button: CubeButton)
    fun playPause()
    fun skip(forward: Boolean)
    fun wake(): Boolean
    fun appNames(): Map<String, String>
    fun type(text: String)
}

interface CubeApps {
    fun openStremio()
    fun searchStremio(title: String)
    fun openTitle(title: Title, season: Int?, episode: Int?)
    fun openSmartTube()
    fun searchSmartTube(query: String)
    fun playVideo(query: String)
    fun openVideo(id: String, start: Int?)

    /** What SmartTube is playing, or null if it isn't on screen with a video. */
    fun playback(): Playback?

    /** The app on screen and what it tells about its video. Null if the screen can't be read. */
    fun nowPlaying(): NowPlaying?
    fun openLink(source: Source)

    /** Takes the end of a channel's address, such as "@MrBeast" or "channel/UC...". */
    fun openVideoChannel(path: String)
    fun openIpvanish()
    fun openApp(id: String)

    /** Shows the screen on which the Cube waits for a phone. */
    fun openMirroring()
    fun installedApps(): Set<String>
    fun vpnState(): VpnState
    fun appInFront(): String?
    fun type(text: String)
    fun deleteLetters(count: Int)

    /** Empties the text box, wherever its cursor is. */
    fun clearText()
    fun sleep()
    fun wake()
}

/** SmartTube's own words for its video, such as "Title, Channel • 2M views", which can be empty. */
data class Playback(val description: String, val seconds: Int)

data class NowPlaying(val app: String, val playback: Playback?)

/** Something else that the person may have meant, shown as a button. */
data class Choice(val label: String, val action: Action)

sealed interface Outcome {
    /** The Cube reported that it happened. */
    data class Confirmed(val message: String, val choices: List<Choice> = emptyList()) : Outcome

    /** The command went out, but nothing can report back on it. */
    data class Sent(val message: String, val choices: List<Choice> = emptyList()) : Outcome

    /** An answer or a question to read. The TV did not change. */
    data class Told(val message: String, val choices: List<Choice> = emptyList()) : Outcome
    data class Failed(val message: String) : Outcome

    /** The person stopped it. */
    data object Cancelled : Outcome

    /** Stremio has not been opened, because the VPN is off or its state could not be read. */
    data class VpnNotOn(val state: VpnState) : Outcome
}

/** What the app opened last, so that a later "wrong channel" or "skip ahead 5 minutes" still makes sense. */
data class Recent(val video: Video? = null, val openedAt: Long = 0, val cubeChannel: String? = null)

/** Carries out actions. Calls block, so run them off the main thread. */
class Controller(
    private val hub: Hub,
    private val buttons: CubeButtons,
    private val apps: CubeApps,
    private val findTitle: (Action.WatchTitle) -> Title? = Titles()::find,
    private val videos: Videos,
    private val streaming: Streaming = JustWatch(),
    private val screen: CubeScreen,
    private val guide: CubeGuide,
    private val cubeChannels: CubeChannels = CubeChannels(),
    private val appList: AppList = AppList(),
    /** Gets the name of a channel while the guide is searched for it, and null afterwards. */
    private val onSearch: (String?) -> Unit = {},
    private val pause: (Long) -> Unit = Thread::sleep,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    recent: Recent = Recent(),
) {
    /** The last video that this app opened by its ID. SmartTube doesn't report IDs itself. */
    private var opened: Video? = recent.video
    private var openedAt = recent.openedAt
    private var lastCubeChannel: CubeChannel? = recent.cubeChannel?.let(cubeChannels::find)

    val recent get() = Recent(opened, openedAt, lastCubeChannel?.name)

    @Volatile
    private var searchCancelled = false

    fun cancelSearch() {
        searchCancelled = true
    }

    /** Asks the Cube which apps it has now. */
    fun refreshApps() {
        val installed = apps.installedApps()
        val names = try {
            buttons.appNames()
        } catch (e: IOException) {
            emptyMap()
        }
        appList.update(installed, names)
    }

    fun perform(action: Action): Outcome = try {
        when (action) {
            Action.PowerOn -> powerOn()
            Action.PowerOff -> powerOff()
            is Action.Press -> press(action)
            Action.PlayPause -> cubeButton("Play/pause sent") { buttons.playPause() }
            is Action.Skip -> cubeButton(if (action.forward) "Skip ahead sent" else "Skip back sent") {
                buttons.skip(action.forward)
            }
            Action.WatchStremio -> stremio {
                apps.openStremio()
                "Stremio is open"
            }
            is Action.WatchTitle -> watchTitle(action)
            is Action.OtherVersion -> otherVersion(action)
            is Action.NewStream -> newStream(action.wish)
            is Action.PickStream -> pickStream(action.text)
            Action.WhatsPlaying -> whatsPlaying()
            is Action.SearchStremio -> stremio {
                apps.searchStremio(action.title)
                "Searching Stremio for ${action.title}"
            }
            Action.WatchFireTv -> {
                showCube()
                wakeCube()
                Outcome.Sent("Switched to Fire TV")
            }
            Action.WatchLiveTv -> {
                showLiveTv()
                Outcome.Sent("Switched to live TV")
            }
            Action.WatchHdmi3 -> {
                select(TvCode.HDMI_3)
                Outcome.Sent("Switched to HDMI 3")
            }
            is Action.WatchChannel -> {
                showLiveTv()
                // The TV ignores numbers until the live picture is up.
                pause(INPUT_CHANGE_MILLIS)
                enterChannel(action.channel)
            }
            is Action.EnterChannel -> enterChannel(action.channel)
            is Action.WatchCubeChannel -> watchCubeChannel(action.name)
            Action.WrongCubeChannel -> lastCubeChannel?.let(::searchGuide)
                ?: Outcome.Failed("I haven't opened a channel from the Cube's live guide yet")
            Action.OpenSmartTube -> openOnCube("Opening YouTube on the TV") { apps.openSmartTube() }
            is Action.SearchSmartTube -> openOnCube("Searching YouTube for ${action.query}") {
                apps.searchSmartTube(action.query)
            }
            is Action.PlayVideo -> playVideo(action)
            is Action.WatchLiveStream -> watchLiveStream(action.name)
            is Action.GoToTime -> onVideo { video, _ -> jump(video, action.seconds) }
            is Action.SkipTime -> onVideo { video, at -> jump(video, at + action.seconds) }
            is Action.FindMoment -> onVideo { video, _ -> findMoment(video, action.what) }
            is Action.OpenVideoChannel -> openVideoChannel(action)
            Action.MirrorPhone -> openOnCube("Pick the Cube on your phone, then tap Start") { apps.openMirroring() }
            // Any button on the Cube's remote ends mirroring.
            Action.StopMirroring -> cubeButton("Stopped mirroring on the Cube") { buttons.press(CubeButton.HOME) }
            is Action.OpenApp -> openApp(action.name)
            Action.OpenIpvanish -> {
                apps.openIpvanish()
                Outcome.Sent("Opening IPVanish on the TV")
            }
        }
    } catch (e: IOException) {
        Outcome.Failed(e.message ?: "The command failed")
    }

    private fun powerOn(): Outcome {
        val problems = problems(
            "TV" to { hub.send(TvCode.POWER_ON) },
            "Cube" to { wakeCube() },
        )
        // The TV ignores input changes while it starts up.
        pause(TV_START_MILLIS)
        val input = problems("TV input" to { hub.send(TvCode.HDMI_1) })
        return result(problems + input, "Power on sent")
    }

    private fun powerOff(): Outcome = result(
        problems(
            "TV" to { hub.send(TvCode.POWER_OFF) },
            "Cube" to { apps.sleep() },
        ),
        "Power off sent",
    )

    private fun showCube() = select(TvCode.HDMI_1)

    private fun showLiveTv() = select(TvCode.LIVE_TV)

    private fun select(input: TvCode) {
        hub.send(TvCode.POWER_ON)
        pause(READY_MILLIS)
        hub.send(input)
    }

    private fun enterChannel(channel: String): Outcome {
        for (key in channel) {
            hub.send(if (key == '-') TvCode.DASH else TvCode.valueOf("DIGIT_$key"))
            pause(DIGIT_MILLIS)
        }
        hub.send(TvCode.OK)
        return Outcome.Sent("Channel $channel sent to the TV")
    }

    private fun openOnCube(message: String, open: () -> Unit): Outcome {
        showCube()
        wakeCube()
        open()
        return Outcome.Sent(message)
    }

    private fun watchCubeChannel(name: String): Outcome {
        val channel = cubeChannels.find(name) ?: return Outcome.Failed("I don't know a channel called $name in the Cube's live guide")
        val number = cubeChannels.number(channel) ?: return searchGuide(channel)
        lastCubeChannel = channel
        showCube()
        wakeCube()
        guide.goHome()
        pause(HOME_MILLIS)
        guide.openCubeChannel(number)
        return Outcome.Sent("Opening ${channel.name} on the Cube. Not it? Say \"wrong channel\"")
    }

    private fun searchGuide(channel: CubeChannel): Outcome {
        searchCancelled = false
        lastCubeChannel = channel
        onSearch(channel.name)
        try {
            showCube()
            val search = GuideSearch(guide, ::openGuide, pause) { searchCancelled }
            if (!search.find(channel)) return Outcome.Failed("${channel.name} isn't in the Cube's guide right now")
            guide.openHighlighted()
        } catch (e: GuideSearch.Cancelled) {
            return Outcome.Cancelled
        } finally {
            onSearch(null)
        }
        pause(CHANNEL_START_MILLIS)
        // The channel is already playing, so a missing number only means searching again next time.
        val learned = try {
            guide.lastChannelNumber()?.let { cubeChannels.learn(channel, it) } ?: false
        } catch (e: IOException) {
            false
        }
        return Outcome.Sent("Playing ${channel.name} on the Cube" + if (learned) ". Next time it opens directly" else "")
    }

    private fun openGuide() {
        wakeCube()
        guide.goHome()
        pause(HOME_MILLIS)
        try {
            buttons.press(CubeButton.LIVE)
        } catch (e: FireTv.NotPaired) {
            throw e
        } catch (e: IOException) {
            // Opening the guide twice does no harm, and the Cube can need a moment after waking.
            buttons.wake()
            pause(HOME_MILLIS)
            buttons.press(CubeButton.LIVE)
        }
    }

    private fun openApp(name: String): Outcome {
        val app = appList.find(name) ?: run {
            wakeCube()
            refreshApps()
            appList.find(name)
        } ?: return Outcome.Failed("I don't see an app called $name on the Cube")
        // Stremio still has to wait for the VPN.
        if (app.id == CubeShell.STREMIO) return perform(Action.WatchStremio)
        showCube()
        wakeCube()
        apps.openApp(app.id)
        for (attempt in 1..APP_CHECKS) {
            pause(1000)
            if (apps.appInFront() == app.id) return Outcome.Confirmed("${app.name} is open")
        }
        // A profile page or an update can be in front of it.
        return Outcome.Sent("Opening ${app.name} on the Cube")
    }

    private fun press(action: Action.Press): Outcome {
        repeat(action.times) { index ->
            if (index > 0) pause(REPEAT_MILLIS)
            when (val key = route(action.button)) {
                is Key.Tv -> hub.send(key.code)
                is Key.Cube -> {
                    val outcome = cubeButton("") { buttons.press(key.button) }
                    if (outcome is Outcome.Failed) return outcome
                }
            }
        }
        val name = action.button.name.removePrefix("DIGIT_").lowercase().replace('_', ' ')
            .replaceFirstChar(Char::uppercase).replace("tv", "TV").replace("Tv", "TV")
        return Outcome.Sent(if (action.times > 1) "$name sent ${action.times} times" else "$name sent")
    }

    private sealed interface Key {
        class Tv(val code: TvCode) : Key
        class Cube(val button: CubeButton) : Key
    }

    /**
     * The TV passes arrows, OK and Back on to the Cube, so sending them to the TV works on every
     * screen. Volume up goes to the TV because the Cube's own volume up changes the soundbar's
     * boost instead of its volume.
     */
    private fun route(button: Button): Key = when (button) {
        Button.FIRE_TV_HOME -> Key.Cube(CubeButton.HOME)
        Button.FIRE_TV_MENU -> Key.Cube(CubeButton.MENU)
        Button.FIRE_TV_LIVE -> Key.Cube(CubeButton.LIVE)
        Button.VOLUME_DOWN -> Key.Cube(CubeButton.VOLUME_DOWN)
        Button.MUTE -> Key.Cube(CubeButton.MUTE)
        Button.TV_HOME -> Key.Tv(TvCode.HOME)
        Button.TV_EXIT -> Key.Tv(TvCode.EXIT)
        else -> Key.Tv(TvCode.valueOf(button.name))
    }

    /** A press that got no answer is not repeated, because it may have reached the Cube. */
    private fun cubeButton(message: String, send: () -> Unit): Outcome {
        try {
            send()
            return Outcome.Sent(message)
        } catch (e: FireTv.NotPaired) {
            throw e
        } catch (e: IOException) {
            if (buttons.wake()) return Outcome.Failed("The Cube was slow or asleep. It's awake now, so try again")
            return Outcome.Failed("The Cube did not answer. Check that it's on the same network as this device")
        }
    }

    private fun openTitle(wanted: Action.WatchTitle): String {
        val title = try {
            findTitle(wanted)
        } catch (e: IOException) {
            // Stremio's own search still works.
            null
        }
        if (title == null) {
            apps.searchStremio(wanted.title)
            return "I didn't find an exact match for ${wanted.title}, so I searched Stremio for it"
        }
        apps.openTitle(title, wanted.season, wanted.episode)
        shown = Shown(Place.STREMIO, title.name, title.kind, wanted.season, wanted.episode, now(), title = title)
        val kind = if (title.kind == Kind.SERIES) "show" else "movie"
        val details = listOf(kind, title.year).filter(String::isNotEmpty).joinToString(", ")
        return "Opening ${title.name} ($details) in Stremio"
    }

    /** What was opened last. Netflix, Prime Video and sometimes Stremio don't say enough to find it out later. */
    private data class Shown(
        val place: Place,
        val name: String,
        val kind: Kind,
        val season: Int?,
        val episode: Int?,
        val openedAt: Long,
        val listing: Listing? = null,
        val title: Title? = null,
        /** The second at which the video was when it was opened. */
        val second: Int? = null,
        val tried: Set<String> = emptySet(),
    ) {
        val label get() = name + when {
            kind == Kind.MOVIE || season == null -> ""
            episode == null -> ", season $season"
            else -> ", season $season episode $episode"
        }
    }

    private var shown: Shown? = null
    private var picker: StreamPicker? = null

    /** The title whose streams were listed last. */
    private var listed: Shown? = null
    private var choicesBefore = emptyList<Choice>()
    private var triedStreams = emptySet<String>()
    private var lastStream: Stream? = null

    /** The streaming services go first, and Stremio is for everything that they don't have. */
    private fun watchTitle(wanted: Action.WatchTitle): Outcome {
        if (wanted.place == Place.STREMIO) return stremio { openTitle(wanted) }
        var problem: String? = null
        val listing = try {
            streaming.find(wanted)
        } catch (e: IOException) {
            problem = "I couldn't check your streaming services. "
            null
        }
        val sources = listing?.sources.orEmpty().filter { source -> appList.all.any { it.id == source.place.app } }
        val places = sources.map { it.place }.distinct()
        // Someone who just opened Netflix means Netflix.
        val open = if (places.size < 2) null else apps.appInFront().let { app -> places.firstOrNull { it.app == app } }
        val place = wanted.place.takeIf { it in places } ?: open ?: places.firstOrNull()
        val note = problem ?: if (wanted.place != null && wanted.place != place) "I didn't find it on ${wanted.place.label}. " else ""
        if (listing == null || place == null) return stremio { note + openTitle(wanted.copy(place = null)) }
        val exact = wanted.copy(kind = listing.kind, year = listing.year)
        val choices = (places + Place.STREMIO).filter { it != place }.map { Choice("Watch on ${it.label}", exact.copy(place = it)) }
        return openListing(listing, sources.filter { it.place == place }, note, choices)
    }

    /** HBO Max says in its title whether it is playing a special version, so another link is tried if it is. */
    private fun openListing(listing: Listing, sources: List<Source>, note: String, choices: List<Choice>): Outcome {
        val place = sources.first().place
        showCube()
        wakeCube()
        val tried = mutableSetOf<String>()
        fun open(source: Source): Playback? {
            tried += source.link
            apps.openLink(source)
            val playback = if (place == Place.PRIME_VIDEO) null else started(place, listing.name)
            shown = Shown(place, listing.name, listing.kind, listing.season, listing.episode, now(), listing, second = playback?.seconds, tried = tried.toSet())
            return playback
        }
        var playback = open(sources.first())
        val label = shown!!.label
        if (place == Place.HBO_MAX && playback != null && SPECIAL.containsMatchIn(playback.description)) {
            val others = (sources.asSequence() + streaming.elsewhere(listing, place)).filter { it.link !in tried }.distinct()
            for (source in others.take(MAX_VERSIONS)) {
                playback = open(source)
                if (playback == null || !SPECIAL.containsMatchIn(playback.description)) break
            }
            val special = playback?.let { SPECIAL.find(it.description) }?.value
            if (special != null) return Outcome.Confirmed("${note}Playing $label on HBO Max. I only found the version $special", choices)
        }
        if (place == Place.PRIME_VIDEO) {
            val rest = if (listing.kind == Kind.MOVIE) "Press OK to play it" else "Pick the episode and press OK"
            return Outcome.Sent("${note}Opening ${listing.name} on Prime Video. $rest", choices)
        }
        return if (playback != null) Outcome.Confirmed("${note}Playing $label on ${place.label}", choices)
        else Outcome.Sent("${note}Opening $label on ${place.label}", choices)
    }

    /** Waits for the video. It can take longer than this if the app asks for a profile first. */
    private fun started(place: Place, name: String): Playback? {
        for (attempt in 1..START_CHECKS) {
            pause(1000)
            val playback = apps.nowPlaying()?.takeIf { it.app == place.app }?.playback ?: continue
            // The video before it can still be described for a moment. Netflix never gives a title.
            if (if (place == Place.NETFLIX) attempt >= NETFLIX_START else plain(name) in plain(playback.description)) return playback
        }
        return null
    }

    private fun otherVersion(wanted: Action.OtherVersion): Outcome {
        val now = apps.nowPlaying()
        val before = now?.playback ?: return Outcome.Failed("I can only change the version while something is playing in HBO Max or Netflix")
        val place = Place.entries.firstOrNull { it.app == now.app }
        if (place == Place.STREMIO) return Outcome.Told("Stremio has streams instead of versions. Say \"find a new stream\" for another one")
        if (place != Place.HBO_MAX && place != Place.NETFLIX) return Outcome.Failed("I can't change versions in this app")
        val known = shown?.takeIf { it.place == place && it.listing != null }
        val listing = if (place == Place.HBO_MAX) lookUp(before.description) else known?.takeIf { isStillOn(it, before) }?.listing
        if (listing == null) return Outcome.Told("I can't tell what's playing. Which show and episode, or which movie, is it?")
        val tried = if (known?.listing?.id == listing.id && known.episode == listing.episode) known.tried else emptySet()
        val others = (listing.sources.asSequence().filter { it.place == place } + streaming.elsewhere(listing, place)).filter { it.link !in tried }.distinct()
        val opened = tried.toMutableSet()
        for (source in others.take(MAX_VERSIONS)) {
            opened += source.link
            apps.openLink(source)
            val playback = started(place, listing.name)
            shown = Shown(place, listing.name, listing.kind, listing.season, listing.episode, now(), listing, second = playback?.seconds, tried = opened.toSet())
            val label = shown!!.label
            val back = "You were at ${clock(before.seconds)}"
            if (place == Place.NETFLIX) return Outcome.Sent("Opening another version of $label. $back. Netflix doesn't name versions, so ask again if it's the wrong one")
            if (playback == null) return Outcome.Sent("Opening another version of $label. $back")
            if (fits(playback.description, before.description, wanted)) return Outcome.Confirmed("Playing another version of $label. $back")
        }
        return Outcome.Failed("I couldn't find that version of ${listing.name} on ${place.label}")
    }

    private fun fits(title: String, before: String, wanted: Action.OtherVersion) = when {
        wanted.without != null -> !title.contains(wanted.without, ignoreCase = true)
        wanted.with != null -> title.contains(wanted.with, ignoreCase = true)
        else -> plain(title) != plain(before)
    }

    /** Reads "Episode, Show" or "Movie", as HBO Max writes it. */
    private fun lookUp(description: String): Listing? {
        val names = description.replace(SPECIAL, "").split(", ").map(String::trim).filter(String::isNotEmpty)
        // Both names can have commas in them, so each place to split is tried.
        for (split in 1 until names.size) {
            val show = names.drop(split).joinToString(", ")
            streaming.find(Action.WatchTitle(show, Kind.SERIES), names.take(split).joinToString(", "))?.takeIf { it.episode != null }?.let { return it }
        }
        return if (names.isEmpty()) null else streaming.find(Action.WatchTitle(names.joinToString(", "), Kind.MOVIE))
    }

    /** True if the video moved on about as much as time did. Anything else can mean that somebody started something new. */
    private fun isStillOn(shown: Shown, playback: Playback): Boolean {
        val moved = playback.seconds - (shown.second ?: return false)
        val passed = (now() - shown.openedAt) / 1000
        return moved - passed in -MAX_PAUSE_SECONDS..MAX_AHEAD_SECONDS
    }

    private fun whatsPlaying(): Outcome {
        val now = apps.nowPlaying() ?: return Outcome.Failed("I couldn't see what the Cube is showing")
        val playback = now.playback
        val place = Place.entries.firstOrNull { it.app == now.app }
        val app = place?.label ?: appList.all.firstOrNull { it.id == now.app }?.name ?: return Outcome.Told("I can't tell what's on. It isn't an app that I know")
        if (playback == null) return Outcome.Told("$app is open, and nothing is playing that I can see")
        val at = clock(playback.seconds)
        val title = playback.description
        if (title.isNotEmpty() && place != Place.PRIME_VIDEO) return Outcome.Told("$title\n$app, at $at")
        val known = shown?.takeIf { it.place == place && isStillOn(it, playback) }
        if (known != null) return Outcome.Told("Probably ${known.label}, because I opened it. $app doesn't share titles. It's at $at")
        return Outcome.Told("Something in $app, at $at. $app doesn't share titles, so I can't tell what it is")
    }

    private fun newStream(wish: StreamWish): Outcome {
        val now = apps.nowPlaying()
        if (now?.app != Place.STREMIO.app) return Outcome.Failed("I can only find a new stream while Stremio is on screen")
        val playing = streamed(now.playback) ?: return Outcome.Told("I can't tell what Stremio is playing. Which show and episode, or which movie, is it?")
        val title = playing.title!!
        val same = picker?.let { it.title == title.name && it.season == playing.season && it.episode == playing.episode } == true
        if (!same) {
            triedStreams = emptySet()
            lastStream = null
            choicesBefore = emptyList()
        }
        listed = playing
        return withStreams(playing, null) { streams ->
            streams.choose(wish, triedStreams, lastStream)?.let { return@withStreams play(streams, it) }
            val options = streams.options(triedStreams)
            when {
                options.isEmpty() -> Outcome.Told("I didn't find another stream that fits ${playing.label}. The list is on the TV")
                wish == StreamWish.ANY -> play(streams, options.first(), "The labels aren't clear, so this is my best guess. ")
                else -> Outcome.Told("I didn't find a stream like that. These are the others", choices(streams))
            }
        }
    }

    /** The list is gone once a stream plays, so it is opened again. */
    private fun pickStream(text: String): Outcome {
        val playing = listed ?: return Outcome.Failed("I don't have that list anymore. Ask for a new stream again")
        return withStreams(playing, text) { streams ->
            streams.find(text)?.let { play(streams, it) }
                ?: Outcome.Told("That stream isn't in the list anymore. These are the others", choices(streams))
        }
    }

    private fun withStreams(playing: Shown, until: String?, use: (StreamPicker) -> Outcome): Outcome = stremio(confirm = false) {
        val title = playing.title!!
        apps.openTitle(title, playing.season, playing.episode)
        shown = playing.copy(openedAt = now())
        val streams = StreamPicker(screen, title.name, playing.season, playing.episode, pause).also { picker = it }
        if (streams.read(until).isEmpty()) Outcome.Sent("I opened ${playing.label}, but I couldn't read its streams. Pick one with the arrows")
        else use(streams)
    }

    private fun choices(streams: StreamPicker) = streams.options(triedStreams).map { Choice(it.summary, Action.PickStream(it.text)) }

    private fun play(streams: StreamPicker, stream: Stream, note: String = ""): Outcome {
        if (!streams.open(stream)) return Outcome.Failed("I couldn't select that stream. The list is on the TV, so you can pick it with the arrows")
        triedStreams = triedStreams + stream.text
        lastStream = stream
        val others = choices(streams).ifEmpty { choicesBefore.filter { (it.action as Action.PickStream).text !in triedStreams } }
        choicesBefore = others
        return Outcome.Sent("${note}Starting another stream: ${stream.summary}" + if (others.isEmpty()) "" else "\nNot good? Try one of these", others)
    }

    /** What Stremio is on. It gives a name, but not always the episode. */
    private fun streamed(playback: Playback?): Shown? {
        val known = shown?.takeIf { it.place == Place.STREMIO && it.title != null }
        if (playback == null) return known?.takeIf { it.kind == Kind.MOVIE || it.episode != null }
        val description = playback.description
        val numbers = EPISODE.find(description)?.groupValues?.drop(1)?.filter(String::isNotEmpty)?.map(String::toInt)
        if (known != null && (description.isEmpty() || plain(known.name) in plain(description))) {
            if (known.kind == Kind.MOVIE) return known
            if (numbers != null) return known.copy(season = numbers[0], episode = numbers[1])
            // The next episode starts by itself, so this holds only for a while.
            return known.takeIf { it.episode != null && now() - it.openedAt < EPISODE_MILLIS }
        }
        if (description.isEmpty()) return null
        val name = if (numbers == null) description else description.substring(0, EPISODE.find(description)!!.range.first).trim(' ', '-', '(', ',', ':')
        val title = findTitle(Action.WatchTitle(name, if (numbers == null) Kind.MOVIE else Kind.SERIES)) ?: return null
        return Shown(Place.STREMIO, title.name, title.kind, numbers?.get(0), numbers?.get(1), now(), title = title)
    }

    private fun playVideo(action: Action.PlayVideo): Outcome {
        var problem: String? = null
        val video = try {
            videos.search(action.query)?.firstOrNull()
        } catch (e: IOException) {
            problem = e.message
            null
        }
        opened = video
        openedAt = now()
        if (video != null) return openOnCube("Playing ${video.title} by ${video.channel}") { apps.openVideo(video.id, action.start) }
        val message = listOfNotNull(
            problem?.let { "$it." },
            "Playing the first YouTube result for ${action.query}",
            if (action.start != null) "from the beginning" else null,
        )
        return openOnCube(message.joinToString(" ")) { apps.playVideo(action.query) }
    }

    /** Strangers restream TV channels, so a stream plays by itself only if its channel's name fits. */
    private fun watchLiveStream(name: String): Outcome {
        val video = try {
            videos.liveStreams(name)?.firstOrNull { plain(name) in plain(it.channel) }
        } catch (e: IOException) {
            // SmartTube's search still works.
            null
        }
        if (video != null) {
            opened = video
            openedAt = now()
            return openOnCube("Playing ${video.channel}'s live stream") { apps.openVideo(video.id, null) }
        }
        return openOnCube("I couldn't be sure of the right stream, so I searched YouTube for $name live") {
            apps.searchSmartTube("$name live")
        }
    }

    /** YouTube's own search is surer than a handle, which can be a guess. */
    private fun openVideoChannel(action: Action.OpenVideoChannel): Outcome {
        val found = try {
            videos.findChannel(action.name)
        } catch (e: IOException) {
            // The handle or SmartTube's search still works.
            null
        }
        if (found != null) return openOnCube("Opening ${found.name}'s YouTube channel") { apps.openVideoChannel("channel/${found.id}") }
        val handle = action.handle
        if (handle != null && videos.hasChannel(handle)) {
            return openOnCube("Opening ${action.name}'s YouTube channel") { apps.openVideoChannel("@$handle") }
        }
        return openOnCube("I couldn't find the exact channel, so I searched YouTube for ${action.name}") {
            apps.searchSmartTube(action.name)
        }
    }

    /** Runs [act] with the video that is playing and its current second. */
    private fun onVideo(act: (Video, Int) -> Outcome): Outcome {
        val playback = (1..PLAYBACK_CHECKS).firstNotNullOfOrNull { attempt ->
            if (attempt > 1) pause(1000)
            apps.playback()
        } ?: return Outcome.Failed("I can only jump to a time while YouTube is playing a video")
        val video = identify(playback)
            ?: return Outcome.Failed("I couldn't tell which video this is. Ask for the video by name first, then try again")
        return act(video, playback.seconds)
    }

    private fun identify(playback: Playback): Video? {
        val shown = plain(playback.description)
        opened?.let {
            // Just after opening, SmartTube can still describe the video before it.
            val settling = now() - openedAt < SETTLE_MILLIS
            if (settling || shown.isEmpty() || shown == plain(it.channel) || shown.startsWith(plain(it.title))) return it
        }
        if (shown.isEmpty()) return null
        val found = videos.search(playback.description.substringBefore(" • "))
            ?: throw IOException("I need a free YouTube key to know which video is playing. You can add one in Settings")
        val video = found.firstOrNull { shown.startsWith(plain(it.title)) && plain(it.channel) in shown }
        if (video != null) opened = video
        return video
    }

    private fun jump(video: Video, seconds: Int): Outcome {
        // SmartTube ignores a start time of 0.
        val start = seconds.coerceIn(1, Action.MAX_SECONDS)
        apps.openVideo(video.id, start)
        return Outcome.Sent("Jumping to ${clock(start)}")
    }

    private fun findMoment(video: Video, what: String): Outcome {
        val second = videos.moment(video, what) ?: return Outcome.Failed("I couldn't find the part $what in ${video.title}")
        // Finding it can take a while, so don't interrupt something else that was started meanwhile.
        if (apps.playback()?.let(::identify) != video) {
            return Outcome.Failed("It's at ${clock(second)}, but that video isn't playing anymore")
        }
        return jump(video, second - LEAD_SECONDS)
    }

    private fun clock(seconds: Int): String {
        val short = "%d:%02d".format(seconds / 60 % 60, seconds % 60)
        return if (seconds < 3600) short else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun plain(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

    private fun stremio(open: () -> String): Outcome = stremio(confirm = true) { Outcome.Confirmed(open()) }

    /** Opens Stremio only once the VPN is on. With [confirm], it also waits for Stremio to be on screen. */
    private fun stremio(confirm: Boolean, open: () -> Outcome): Outcome {
        val tv = problems("TV" to {
            hub.send(TvCode.POWER_ON)
            pause(READY_MILLIS)
            hub.send(TvCode.HDMI_1)
        })
        wakeCube()
        val vpn = settledVpnState()
        if (vpn != VpnState.ON) return Outcome.VpnNotOn(vpn)
        val outcome = open()
        if (!confirm) return outcome
        for (attempt in 1..6) {
            pause(1000)
            if (apps.appInFront() == CubeShell.STREMIO) {
                hub.sendQuietly(TvCode.HDMI_1)
                return if (tv.isEmpty()) outcome else result(tv, "")
            }
        }
        return Outcome.Failed("Stremio was asked to open, but it isn't on screen yet")
    }

    private fun wakeCube() {
        buttons.wake()
        // The Cube can answer the network while its picture is still asleep, so wake that too.
        apps.wake()
    }

    /** A VPN can take a few seconds to reconnect after the Cube wakes. */
    private fun settledVpnState(): VpnState {
        var state = apps.vpnState()
        for (attempt in 1..3) {
            if (state == VpnState.ON) break
            pause(1500)
            state = apps.vpnState()
        }
        return state
    }

    private fun Hub.sendQuietly(code: TvCode) {
        try {
            send(code)
        } catch (e: IOException) {
            // Stremio is already confirmed open; this only re-selects the input after a cold start.
        }
    }

    private fun problems(vararg steps: Pair<String, () -> Unit>): List<String> = steps.mapNotNull { (name, step) ->
        try {
            step()
            null
        } catch (e: IOException) {
            "$name: ${e.message}"
        }
    }

    private fun result(problems: List<String>, success: String): Outcome =
        if (problems.isEmpty()) Outcome.Sent(success) else Outcome.Failed(problems.distinct().joinToString("\n"))

    private companion object {
        const val TV_START_MILLIS = 8000L
        const val REPEAT_MILLIS = 220L

        /** A busy TV can miss a code that comes too soon after another. */
        const val READY_MILLIS = 1200L
        const val INPUT_CHANGE_MILLIS = 7000L
        const val DIGIT_MILLIS = 400L
        const val APP_CHECKS = 6
        const val HOME_MILLIS = 3000L
        const val CHANNEL_START_MILLIS = 6000L
        const val PLAYBACK_CHECKS = 5
        const val SETTLE_MILLIS = 15_000L
        const val LEAD_SECONDS = 2
        const val START_CHECKS = 12
        const val NETFLIX_START = 4
        const val MAX_VERSIONS = 3
        const val MAX_PAUSE_SECONDS = 120L
        const val MAX_AHEAD_SECONDS = 30L
        const val EPISODE_MILLIS = 25 * 60_000L

        /** How HBO Max marks a version with something added, such as "(with ASL)". */
        val SPECIAL = Regex("""\(with [^)]{1,40}\)""", RegexOption.IGNORE_CASE)
        val EPISODE = Regex("""\bS(\d{1,2})\s?:?E(\d{1,3})\b|\b(\d{1,2})x(\d{1,3})\b""", RegexOption.IGNORE_CASE)
    }
}
