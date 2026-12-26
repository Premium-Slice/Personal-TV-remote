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

sealed interface Outcome {
    /** The Cube reported that it happened. */
    data class Confirmed(val message: String) : Outcome

    /** The command went out, but nothing can report back on it. */
    data class Sent(val message: String) : Outcome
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
            is Action.WatchTitle -> stremio { openTitle(action) }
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
        val kind = if (title.kind == Kind.SERIES) "show" else "movie"
        val details = listOf(kind, title.year).filter(String::isNotEmpty).joinToString(", ")
        return "Opening ${title.name} ($details) in Stremio"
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

    private fun stremio(open: () -> String): Outcome {
        val tv = problems("TV" to {
            hub.send(TvCode.POWER_ON)
            pause(READY_MILLIS)
            hub.send(TvCode.HDMI_1)
        })
        wakeCube()
        val vpn = settledVpnState()
        if (vpn != VpnState.ON) return Outcome.VpnNotOn(vpn)
        val message = open()
        for (attempt in 1..6) {
            pause(1000)
            if (apps.appInFront() == CubeShell.STREMIO) {
                hub.sendQuietly(TvCode.HDMI_1)
                return if (tv.isEmpty()) Outcome.Confirmed(message) else result(tv, "")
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
    }
}
