package tvremote.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tvremote.core.Action
import tvremote.core.AppList
import tvremote.core.Broadlink
import tvremote.core.Channels
import tvremote.core.Choice
import tvremote.core.Controller
import tvremote.core.Conversation
import tvremote.core.CubeChannels
import tvremote.core.CubeKey
import tvremote.core.CubeShell
import tvremote.core.FireTv
import tvremote.core.Gemini
import tvremote.core.HubInfo
import tvremote.core.NetworkScan
import tvremote.core.OnlineVideos
import tvremote.core.Outcome
import tvremote.core.Phrases
import tvremote.core.TextSync
import tvremote.core.VpnState
import tvremote.core.YouTube

enum class Screen { REMOTE, ASK, SETUP, GEMINI, MICROPHONE, SETTINGS }

enum class Watching { FIRE_TV, LIVE_TV, HDMI_3 }

/** A Fire TV found on the network. The name is known only if it was paired before. */
data class FoundCube(val host: String, val name: String?)

data class Entry(
    val id: Long,
    val command: String,
    val reply: String?,
    val failed: Boolean = false,
    val choices: List<Choice> = emptyList(),
)

enum class SetupStep { FIND, CHOOSE_CUBE, PIN, APPROVE, HUB, DONE }

/** Steps that stopped because IPVanish is not connected, kept so that they can run again. */
data class VpnStop(val steps: List<Action>, val entry: Long?)

data class SetupState(
    val step: SetupStep = SetupStep.FIND,
    val working: String? = null,
    val error: String? = null,
    val cubes: List<FoundCube> = emptyList(),
    val hubs: List<HubInfo> = emptyList(),
)

/** An optional key from Google, which the person pastes in. */
data class KeyState(val connected: Boolean = false, val checking: Boolean = false, val error: String? = null)

data class UiState(
    val screen: Screen = Screen.REMOTE,
    val ready: Boolean = false,
    val entries: List<Entry> = emptyList(),
    val status: String = "",
    val statusFailed: Boolean = false,
    val busy: Boolean = false,
    /** Other places for the title that was just opened. The remote shows them only for a moment. */
    val choices: List<Choice> = emptyList(),
    /** The channel that the Cube's guide is being searched for. */
    val searchingFor: String? = null,
    /** True when the phone should ask which screen to mirror to. */
    val pickScreen: Boolean = false,
    val watching: Watching = Watching.FIRE_TV,
    val typingError: String? = null,
    val vpn: VpnState = VpnState.UNKNOWN,
    val vpnStop: VpnStop? = null,
    val gemini: KeyState = KeyState(),
    val youTube: KeyState = KeyState(),
    val channels: String = "",
    val setup: SetupState = SetupState(),
)

class RemoteViewModel(private val platform: Platform) : ViewModel() {
    private val store = ConfigStore(platform.storage)
    private var config = store.load()
    private val channels get() = config.channels ?: Channels.builtIn
    private val cubeChannels = CubeChannels(saved = config.cubeNumbers) { numbers ->
        viewModelScope.launch { save(config.copy(cubeNumbers = numbers)) }
    }
    private val appList = AppList(config.apps) { apps -> viewModelScope.launch { save(config.copy(apps = apps)) } }
    private var shell: CubeShell? = null
    private var buttons: FireTv? = null
    private var controller: Controller? = null
    private var pairing: Pairing? = null
    private var typing: Typing? = null
    private val vpnPresses = MutableStateFlow(0)

    // Button presses stay quick while a longer routine, such as Power On, is still running.
    private val routines = Mutex()
    private val presses = Mutex()
    private val texts = Mutex()
    private var nextEntry = 0L
    private val conversation = Conversation()

    val dictation = Dictation(
        viewModelScope,
        platform,
        gemini = { (config.gemini as? GeminiChoice.Key)?.let { Gemini(it.key) } },
        names = { appList.all.map { it.name } + Channels(channels).numbers.keys.flatMap { it.split('/') }.map(String::trim) },
    )

    val updater = platform.installer?.let { Updater(viewModelScope, it, File(platform.scratch, "update")) }

    private val _state = MutableStateFlow(
        UiState(
            screen = if (config.isComplete) firstScreen() else Screen.SETUP,
            ready = config.isComplete,
            gemini = KeyState(connected = config.gemini is GeminiChoice.Key),
            youTube = KeyState(connected = config.youTube != null),
            channels = channels,
        ),
    )
    val state: StateFlow<UiState> = _state

    /** Sends the newest text only, so fast typing never builds up a queue. */
    private class Typing(val typed: MutableStateFlow<String>, val sync: TextSync, val job: Job)

    private class Pairing(val host: String, val fireTv: FireTv, var token: String? = null)

    init {
        connect()
    }

    private fun firstScreen() = when {
        config.gemini == GeminiChoice.NotAsked -> Screen.GEMINI
        platform.asksForMicrophone && !config.askedMicrophone -> Screen.MICROPHONE
        else -> Screen.REMOTE
    }

    /** The last step of setup. */
    fun microphoneAsked() {
        save(config.copy(askedMicrophone = true))
        _state.update { it.copy(screen = firstScreen()) }
    }

    /** Setup goes on after the Gemini key. In Settings, the page stays open. */
    private fun UiState.afterGemini() = if (screen == Screen.SETTINGS) this else copy(screen = firstScreen())

    private fun connect() {
        shell?.let { old -> viewModelScope.launch(Dispatchers.IO) { old.close() } }
        val cube = config.cube ?: return
        val hub = config.hub ?: return
        val key = config.key ?: return
        val newShell = CubeShell(cube.host, key)
        shell = newShell
        val newButtons = FireTv(cube.host, cube.token, cube.certificate)
        buttons = newButtons
        // The keys are read when they are needed, because they can change while the app is open.
        val videos = OnlineVideos({ config.youTube }, { (config.gemini as? GeminiChoice.Key)?.key })
        val newController = Controller(
            Broadlink(hub),
            newButtons,
            newShell,
            videos = videos,
            screen = newShell,
            guide = newShell,
            cubeChannels = cubeChannels,
            appList = appList,
            onSearch = { name -> _state.update { it.copy(searchingFor = name) } },
        )
        controller = newController
        viewModelScope.launch(Dispatchers.IO) {
            try {
                newController.refreshApps()
            } catch (e: IOException) {
                // The last known list still works.
            }
        }
    }

    /** An update closes the app, so it must not interrupt a command or something half done. */
    fun hidden(typing: Boolean) = updater?.appHidden(
        idle = _state.value.let { it.screen in listOf(Screen.REMOTE, Screen.ASK) && !it.busy && it.searchingFor == null && !it.pickScreen } &&
            !typing && !isTyping && !dictation.state.value.listening,
    )

    fun show(screen: Screen) {
        _state.update { it.copy(screen = screen, status = "", statusFailed = false) }
        if (screen == Screen.SETUP) _state.update { it.copy(setup = SetupState()) }
    }

    /**
     * Commands the app knows run at once. Titles and anything else go to Gemini, if it is connected,
     * because it can fix spelling and split up longer requests.
     */
    fun ask(text: String) {
        val id = nextEntry++
        add(Entry(id, text, null))
        val key = (config.gemini as? GeminiChoice.Key)?.key
        val retry = conversation.retry(text)
        if (retry != null && retry.steps.isNotEmpty()) {
            conversation.add(retry.request, retry.steps)
            return run(retry.steps, id)
        }
        val answers = key != null && conversation.isAnswer(text)
        handle(retry?.request ?: text, id, key, answers)
    }

    /** Runs one of the buttons under a reply. It needs no AI. */
    fun choose(choice: Choice) {
        val id = nextEntry++
        add(Entry(id, choice.label, null))
        val steps = listOf(choice.action)
        conversation.add(choice.label, steps)
        run(steps, id)
    }

    private fun handle(text: String, id: Long, key: String?, isAnswer: Boolean) {
        val channels = Channels(channels)
        val known = if (isAnswer) emptyList() else Phrases.parseAll(text, channels, cubeChannels, appList)
        if (known.isNotEmpty() && (key == null || known.none { it.isSearch })) {
            conversation.add(text, known)
            return run(known, id)
        }
        if (key == null) return answer(id, NOT_UNDERSTOOD, failed = true)
        viewModelScope.launch {
            try {
                val plan = withContext(Dispatchers.IO) { Gemini(key).plan(text, channels, cubeChannels, appList, conversation.past) }
                conversation.add(text, plan.steps, plan.reply)
                if (plan.steps.isEmpty()) answer(id, plan.reply.ifEmpty { NOT_UNDERSTOOD }, failed = false) else run(plan.steps, id)
            } catch (e: IOException) {
                // A plain search still works without Gemini.
                val problem = e.message ?: "Gemini didn't answer"
                conversation.add(text, emptyList(), problem, failed = true)
                if (known.isNotEmpty()) run(known, id, "$problem. I used your exact words instead.") else answer(id, problem, failed = true)
            }
        }
    }

    private fun answer(entry: Long, reply: String, failed: Boolean) = _state.update { state ->
        state.copy(entries = state.entries.map { if (it.id == entry) it.copy(reply = reply, failed = failed) else it })
    }

    /** The search itself stops a few seconds later, after it has read the screen. */
    fun cancelSearch() {
        controller?.cancelSearch()
        _state.update { it.copy(searchingFor = null) }
    }

    fun run(action: Action) = run(listOf(action), null)

    /** Runs the steps in order, and stops at the first one that does not work. */
    private fun run(steps: List<Action>, entry: Long?, note: String? = null) {
        val controller = controller ?: return show(Screen.SETUP)
        viewModelScope.launch {
            val replies = listOfNotNull(note).toMutableList()
            var toRead = false
            for ((index, action) in steps.withIndex()) {
                // The TV misses commands while it is still changing its input.
                if (index > 0 && steps[index - 1].watching != null) delay(AFTER_SWITCH_MILLIS)
                val outcome = perform(controller, action)
                // The other streams are in the chat, and are needed right after this one turns out bad.
                if (outcome is Outcome.Told || action is Action.NewStream || action is Action.PickStream) toRead = true
                val stopped = outcome is Outcome.Failed || outcome is Outcome.VpnNotOn || outcome == Outcome.Cancelled
                report(outcome, entry, replies, failed = stopped && outcome != Outcome.Cancelled)
                if (outcome is Outcome.VpnNotOn) showIpvanish(outcome, VpnStop(steps.drop(index), entry), controller)
                if (stopped) {
                    if (entry != null) conversation.failed(steps, "")
                    return@launch
                }
            }
            if (entry != null && !toRead) openRemote(entry)
        }
    }

    /** What comes next is usually done with the buttons. A newer request that is still running keeps the chat open. */
    private fun openRemote(entry: Long) = _state.update {
        if (it.screen == Screen.ASK && it.entries.lastOrNull()?.id == entry) it.copy(screen = Screen.REMOTE) else it
    }

    private suspend fun perform(controller: Controller, action: Action): Outcome {
        val lock = if (action.isPress) presses else routines
        // A new request replaces a search that is still going.
        if (!action.isPress) controller.cancelSearch()
        action.watching?.let { watching -> _state.update { it.copy(watching = watching) } }
        if (!action.isPress) _state.update { it.copy(busy = true, status = action.progress, statusFailed = false, choices = emptyList()) }
        val outcome = lock.withLock { withContext(Dispatchers.IO) { controller.perform(action) } }
        if (!action.isPress) _state.update { it.copy(busy = false) }
        if (action == Action.MirrorPhone && outcome is Outcome.Sent) _state.update { it.copy(pickScreen = true) }
        if (action == Action.OpenIpvanish) vpnPresses.update { it + 1 }
        return outcome
    }

    /** Puts IPVanish on the TV and the remote on this screen, so that it can be connected right away. */
    private suspend fun showIpvanish(outcome: Outcome.VpnNotOn, stop: VpnStop, controller: Controller) {
        _state.update {
            it.copy(screen = Screen.REMOTE, watching = Watching.FIRE_TV, vpn = outcome.state, vpnStop = stop)
        }
        val opened = perform(controller, Action.OpenIpvanish)
        report(opened, null, failed = opened is Outcome.Failed)
    }

    fun screenPickerShown(opened: Boolean) = _state.update {
        if (opened) it.copy(pickScreen = false)
        else it.copy(pickScreen = false, status = platform.mirrorHelp)
    }

    fun dismissVpnStop() = _state.update { it.copy(vpnStop = null) }

    fun runAgain() {
        val stop = _state.value.vpnStop ?: return
        dismissVpnStop()
        run(stop.steps, stop.entry)
    }

    /** One step of a held button. It is skipped, not queued, if the last one is still going. */
    fun repeat(action: Action) {
        val controller = controller ?: return
        if (!presses.tryLock()) return
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) { controller.perform(action) }
                if (outcome is Outcome.Failed) report(outcome, null, failed = true)
            } finally {
                presses.unlock()
            }
        }
    }

    /** Shows the latest message on the remote, and every step's message in the chat. */
    private fun report(outcome: Outcome, entry: Long?, replies: MutableList<String> = mutableListOf(), failed: Boolean) {
        val message = outcome.text
        val choices = outcome.choices
        replies += message
        _state.update { state ->
            state.copy(
                status = message,
                statusFailed = failed,
                choices = if (choices.any { it.action is Action.WatchTitle }) choices else state.choices,
                entries = state.entries.map {
                    if (it.id == entry) it.copy(reply = replies.joinToString("\n"), failed = failed, choices = choices.ifEmpty { it.choices }) else it
                },
            )
        }
        if (choices.isEmpty()) return
        viewModelScope.launch {
            delay(CHOICES_MILLIS)
            _state.update { if (it.choices === choices) it.copy(choices = emptyList()) else it }
        }
    }

    private fun add(entry: Entry) = _state.update { it.copy(entries = (it.entries + entry).takeLast(30)) }

    /** Runs while the remote is on screen. It checks more often just after IPVanish is opened. */
    suspend fun watchVpn() = vpnPresses.collectLatest { presses ->
        if (presses > 0) {
            repeat(VPN_FAST_CHECKS) {
                checkVpn()
                delay(VPN_FAST_MILLIS)
            }
            vpnPresses.value = 0
        }
        while (true) {
            checkVpn()
            delay(VPN_SLOW_MILLIS)
        }
    }

    private suspend fun checkVpn() {
        val shell = shell ?: return
        val state = withContext(Dispatchers.IO) {
            try {
                shell.vpnState()
            } catch (e: IOException) {
                VpnState.UNKNOWN
            }
        }
        _state.update { it.copy(vpn = state) }
    }

    // Typing

    fun startTyping() {
        val buttons = buttons ?: return
        val shell = shell ?: return
        stopTyping()
        val typed = MutableStateFlow("")
        val sync = TextSync(buttons, shell)
        val job = viewModelScope.launch {
            typed.collect { text -> sendText { sync.update(text) } }
        }
        typing = Typing(typed, sync, job)
        _state.update { it.copy(typingError = null) }
    }

    fun type(text: String) {
        typing?.typed?.value = text
    }

    fun clearText() {
        val old = typing ?: return
        startTyping()
        viewModelScope.launch { sendText { old.sync.clear() } }
    }

    /** Presses Next on the TV's keyboard once the last letters have arrived. */
    fun finishTyping() {
        val shell = shell ?: return
        val typing = typing ?: return
        viewModelScope.launch {
            sendText {
                typing.sync.update(typing.typed.value)
                shell.finishTyping()
            }
        }
    }

    fun stopTyping() {
        typing?.job?.cancel()
        typing = null
    }

    private suspend fun sendText(send: () -> Unit) = texts.withLock {
        val error = withContext(Dispatchers.IO) {
            try {
                send()
                null
            } catch (e: IOException) {
                e.message ?: "The TV didn't take that text"
            }
        }
        _state.update { it.copy(typingError = error) }
    }

    // Settings

    /** Google's page puts the key on the clipboard, sometimes with spaces around it. */
    fun saveGeminiKey(typed: String) {
        val key = typed.trim()
        if (_state.value.gemini.checking) return
        _state.update { it.copy(gemini = it.gemini.copy(checking = true, error = null)) }
        viewModelScope.launch {
            val error = problem { Gemini(key).check() }
            if (error != null) {
                _state.update { it.copy(gemini = it.gemini.copy(checking = false, error = error)) }
                return@launch
            }
            save(config.copy(gemini = GeminiChoice.Key(key)))
            _state.update { it.copy(gemini = KeyState(connected = true)).afterGemini() }
        }
    }

    fun saveYouTubeKey(typed: String) {
        val key = typed.trim()
        if (_state.value.youTube.checking) return
        _state.update { it.copy(youTube = KeyState(checking = true)) }
        viewModelScope.launch {
            val error = problem { YouTube(key).check() }
            if (error != null) {
                _state.update { it.copy(youTube = KeyState(error = error)) }
                return@launch
            }
            save(config.copy(youTube = key))
            _state.update { it.copy(youTube = KeyState(connected = true)) }
        }
    }

    fun removeYouTubeKey() {
        save(config.copy(youTube = null))
        _state.update { it.copy(youTube = KeyState()) }
    }

    private suspend fun problem(check: () -> Unit): String? = withContext(Dispatchers.IO) {
        try {
            check()
            null
        } catch (e: IOException) {
            e.message ?: "That key didn't work"
        } catch (e: IllegalArgumentException) {
            "That doesn't look like a key"
        }
    }

    /** Skips Gemini, or forgets the key that was saved. */
    fun skipGemini() {
        save(config.copy(gemini = GeminiChoice.Skipped))
        _state.update { it.copy(gemini = KeyState()).afterGemini() }
    }

    fun saveChannels(text: String) {
        save(config.copy(channels = text.trim().ifEmpty { null }))
        _state.update { it.copy(channels = channels) }
    }

    // Setup

    fun findDevices() = setup("Looking for your Cube and Broadlink hub…") {
        val local = platform.localAddress() ?: throw IOException("Connect this $device to your home network, then try again")
        val hubs = Broadlink.discover(local = local)
        val cubes = NetworkScan.fireTvs(local)
        if (cubes.isEmpty()) throw IOException("No Fire TV found. Turn the Cube on, and turn off any VPN on this $device")
        val moved = config.cube?.let { known -> cubes.firstOrNull { isSameCube(it, known) }?.let { known.copy(host = it) } }
        if (moved == null) return@setup SetupState(SetupStep.CHOOSE_CUBE, cubes = cubes.map { FoundCube(it, knownName(it)) }, hubs = hubs)
        save(config.copy(cube = moved))
        chooseHub(hubs)
    }

    fun chooseCube(host: String) = setup("Asking the Cube to show a PIN…") {
        val fireTv = FireTv(host)
        fireTv.wake(8000)
        fireTv.showPin("TV Remote")
        pairing = Pairing(host, fireTv)
        it.copy(step = SetupStep.PIN)
    }

    fun enterPin(pin: String) = setup("Pairing…") {
        val pairing = pairing ?: return@setup SetupState()
        pairing.token = pairing.fireTv.confirmPin(pin)
        it.copy(step = SetupStep.APPROVE)
    }

    fun approve() = setup("Waiting for you to choose Always allow on the TV…") { state ->
        val pairing = pairing ?: return@setup SetupState()
        val key = config.key ?: CubeKey.generate(platform.scratch).also { save(config.copy(key = it)) }
        val name = knownName(pairing.host) ?: ConfigStore.DEFAULT_NAME
        CubeShell(pairing.host, key).use { it.requestApproval() }
        save(config.copy(cube = CubeConfig(pairing.host, pairing.token!!, pairing.fireTv.certificate!!, name)))
        this.pairing = null
        chooseHub(state.hubs)
    }

    fun useHub(hub: HubInfo) = setup("Connecting to the hub…") { state -> signIn(hub, state) }

    fun findHubs() = setup("Looking for the Broadlink hub…") { chooseHub(Broadlink.discover(local = platform.localAddress())) }

    fun finishSetup(name: String) {
        config.cube?.let { save(config.copy(cube = it.copy(name = name.trim().ifEmpty { it.name }))) }
        connect()
        _state.update { it.copy(ready = true, screen = firstScreen()) }
    }

    val device get() = platform.device

    val isTyping get() = typing != null

    val cubeName get() = config.cube?.name.orEmpty()

    private fun chooseHub(hubs: List<HubInfo>): SetupState {
        val state = SetupState(SetupStep.HUB, hubs = hubs)
        val known = hubs.firstOrNull { it.mac == config.hub?.mac } ?: hubs.singleOrNull()
        return if (known == null) state else signIn(known, state)
    }

    private fun signIn(hub: HubInfo, state: SetupState): SetupState = try {
        Broadlink(hub).signIn()
        save(config.copy(hub = hub))
        state.copy(step = SetupStep.DONE)
    } catch (e: IOException) {
        state.copy(error = e.message)
    }

    private fun isSameCube(host: String, known: CubeConfig) =
        FireTv(host, known.token, known.certificate).acceptsPairing()

    /** Answering with the remembered certificate shows that this is the same device. */
    private fun knownName(host: String): String? =
        config.cube?.takeIf { FireTv(host, it.token, it.certificate).isAwake() }?.name

    private fun save(new: Config) {
        config = new
        store.save(new)
    }

    private fun setup(progress: String, work: (SetupState) -> SetupState) {
        val before = _state.value.setup
        if (before.working != null) return
        _state.update { it.copy(setup = before.copy(working = progress, error = null)) }
        viewModelScope.launch {
            val after = withContext(Dispatchers.IO) {
                try {
                    work(before.copy(error = null))
                } catch (e: IOException) {
                    before.copy(error = e.message ?: "That didn't work")
                } catch (e: IllegalArgumentException) {
                    before.copy(error = e.message ?: "That didn't work")
                }
            }
            _state.update { it.copy(setup = after.copy(working = null)) }
        }
    }

    override fun onCleared() {
        val open = shell ?: return
        Thread { open.close() }.start()
    }

    private val Action.isPress get() = this is Action.Press || this is Action.Skip || this == Action.PlayPause

    private val Action.progress
        get() = when (this) {
            Action.PowerOn -> "Turning everything on…"
            Action.PowerOff -> "Turning everything off…"
            Action.WatchFireTv -> "Switching to Fire TV…"
            Action.WatchLiveTv -> "Switching to live TV…"
            Action.WatchHdmi3 -> "Switching to HDMI 3…"
            is Action.EnterChannel -> "Entering $channel…"
            is Action.WatchCubeChannel, Action.WrongCubeChannel -> "Opening the channel on the Cube…"
            is Action.WatchChannel -> "Going to channel $channel…"
            is Action.WatchTitle -> if (place == null) "Finding where to watch $title…" else "Opening ${place!!.label}…"
            is Action.OtherVersion -> "Looking for another version…"
            is Action.NewStream -> "Reading the list of streams… This can take half a minute."
            is Action.PickStream -> "Starting that stream…"
            Action.WhatsPlaying -> "Checking what's playing…"
            Action.WatchStremio, is Action.SearchStremio -> "Opening Stremio…"
            Action.OpenSmartTube, is Action.SearchSmartTube, is Action.PlayVideo, is Action.OpenVideoChannel,
            is Action.WatchLiveStream -> "Opening YouTube…"
            is Action.GoToTime, is Action.SkipTime -> "Checking what's playing…"
            is Action.FindMoment -> "Finding the part ${what.take(60)}… This can take a minute or two."
            Action.MirrorPhone -> "Getting the Cube ready for your phone…"
            Action.StopMirroring -> "Stopping mirroring…"
            is Action.OpenApp -> "Opening $name…"
            Action.OpenIpvanish -> "Opening IPVanish…"
            else -> ""
        }

    private companion object {
        const val CHOICES_MILLIS = 8_000L
        const val VPN_FAST_CHECKS = 12
        const val VPN_FAST_MILLIS = 5_000L
        const val VPN_SLOW_MILLIS = 30_000L
        const val NOT_UNDERSTOOD = "I don't know that one. Try \"volume up 5\", \"search for\" and a title, " +
            "or \"channel 30\". Connect Gemini in Settings to ask in your own words."
    }
}

/** The TV misses commands while it is still changing its input. */
internal const val AFTER_SWITCH_MILLIS = 3_000L

/** What the TV shows after this action, or null if it does not change. */
internal val Action.watching
    get() = when (this) {
        Action.WatchLiveTv, is Action.WatchChannel -> Watching.LIVE_TV
        Action.WatchHdmi3 -> Watching.HDMI_3
        Action.PowerOn, Action.WatchFireTv, Action.WatchStremio, is Action.WatchTitle, is Action.SearchStremio, is Action.NewStream,
        Action.OpenSmartTube, is Action.SearchSmartTube, is Action.PlayVideo, is Action.OpenVideoChannel,
        is Action.WatchLiveStream, is Action.WatchCubeChannel, Action.WrongCubeChannel,
        is Action.OpenApp, Action.MirrorPhone, Action.OpenIpvanish -> Watching.FIRE_TV
        else -> null
    }

internal val Outcome.choices
    get() = when (this) {
        is Outcome.Confirmed -> choices
        is Outcome.Sent -> choices
        is Outcome.Told -> choices
        else -> emptyList()
    }

internal val Outcome.text
    get() = when (this) {
        is Outcome.Confirmed -> message
        is Outcome.Sent -> message
        is Outcome.Told -> message
        is Outcome.Failed -> message
        Outcome.Cancelled -> "Stopped looking for that channel"
        is Outcome.VpnNotOn -> if (state == VpnState.OFF) "IPVanish not connected!" else "I couldn't check IPVanish"
    }
