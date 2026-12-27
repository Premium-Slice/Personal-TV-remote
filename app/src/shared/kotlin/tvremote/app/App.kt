package tvremote.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

private val colors = darkColorScheme(
    primary = Color(0xFF7FD1C7),
    onPrimary = Color(0xFF00201D),
    primaryContainer = Color(0xFF17322F),
    onPrimaryContainer = Color(0xFF7FD1C7),
    background = Color(0xFF101418),
    onBackground = Color(0xFFE6EAEE),
    surface = Color(0xFF101418),
    onSurface = Color(0xFFE6EAEE),
    surfaceVariant = Color(0xFF1D242B),
    onSurfaceVariant = Color(0xFFAFBAC4),
    surfaceContainerHigh = Color(0xFF1D242B),
    outline = Color(0xFF53606B),
    error = Color(0xFFFFB4A6),
)

@Composable
fun RemoteTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors) {
    CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
}

@Composable
fun App(viewModel: RemoteViewModel, openScreenPicker: () -> Boolean) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Kept here so that a half-typed request survives when the remote opens.
    var request by rememberSaveable { mutableStateOf("") }
    val voice by viewModel.dictation.state.collectAsStateWithLifecycle()
    val heard by viewModel.dictation.heard.collectAsStateWithLifecycle()
    // What the box held before a recording, and what the recording put there.
    var before by rememberSaveable { mutableStateOf("") }
    var spoken by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(heard) {
        val words = heard ?: return@LaunchedEffect
        // Anything typed or sent meanwhile stays as it is.
        if (request != spoken) return@LaunchedEffect
        request = words.text.ifEmpty { before }
        spoken = if (words.final) null else request
    }
    val microphone = microphoneAccess()
    val update = viewModel.updater?.state?.collectAsStateWithLifecycle()?.value
    LifecycleStartEffect(Unit) {
        viewModel.updater?.appShown()
        onStopOrDispose { viewModel.hidden(typing = request.isNotEmpty()) }
    }
    if (state.screen == Screen.REMOTE) {
        LifecycleResumeEffect(Unit) {
            val job = lifecycleScope.launch { viewModel.watchVpn() }
            onPauseOrDispose { job.cancel() }
        }
    }
    LaunchedEffect(state.pickScreen) {
        if (state.pickScreen) viewModel.screenPickerShown(openScreenPicker())
    }
    OnBack(enabled = state.ready && state.screen in listOf(Screen.ASK, Screen.SETTINGS, Screen.SETUP)) {
        viewModel.show(if (state.screen == Screen.ASK) Screen.REMOTE else Screen.ASK)
    }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding(),
    ) {
        when (state.screen) {
            Screen.ASK -> AskScreen(
                text = request,
                onText = {
                    request = it
                    if (voice.problem != null) viewModel.dictation.explain(null)
                },
                entries = state.entries,
                searchingFor = state.searchingFor,
                onCancelSearch = viewModel::cancelSearch,
                onAsk = viewModel::ask,
                onChoice = viewModel::choose,
                voice = voice,
                onTalk = {
                    if (microphone.allowed) {
                        before = request
                        request = ""
                        spoken = ""
                        viewModel.dictation.start()
                    } else {
                        microphone.ask { allowed -> if (!allowed) viewModel.dictation.explain(microphone.help) }
                    }
                },
                onTalked = viewModel.dictation::stop,
                onRemote = { viewModel.show(Screen.REMOTE) },
                onSettings = { viewModel.show(Screen.SETTINGS) },
            )
            Screen.REMOTE -> RemoteScreen(
                state = state,
                onAction = { viewModel.run(it) },
                onRepeat = viewModel::repeat,
                onTyping = { open -> if (open) viewModel.startTyping() else viewModel.stopTyping() },
                onType = viewModel::type,
                onClearText = viewModel::clearText,
                onFinishTyping = viewModel::finishTyping,
                onRunAgain = viewModel::runAgain,
                onDismissVpn = viewModel::dismissVpnStop,
                onCancelSearch = viewModel::cancelSearch,
                onClose = { viewModel.show(Screen.ASK) },
            )
            Screen.GEMINI -> GeminiScreen(state.gemini, viewModel::saveGeminiKey, viewModel::skipGemini)
            Screen.MICROPHONE -> MicrophoneScreen(
                onAllow = { microphone.ask { viewModel.microphoneAsked() } },
                onSkip = viewModel::microphoneAsked,
            )
            Screen.SETTINGS -> SettingsScreen(
                gemini = state.gemini,
                channels = state.channels,
                onKey = viewModel::saveGeminiKey,
                onRemoveKey = viewModel::skipGemini,
                youTube = state.youTube,
                onYouTubeKey = viewModel::saveYouTubeKey,
                onRemoveYouTubeKey = viewModel::removeYouTubeKey,
                onChannels = viewModel::saveChannels,
                onDevices = { viewModel.show(Screen.SETUP) },
                update = update,
                onCheck = { viewModel.updater?.check() },
                onUpdate = { viewModel.updater?.install() },
                onClose = { viewModel.show(Screen.ASK) },
            )
            Screen.SETUP -> SetupScreen(
                state = state.setup,
                device = viewModel.device,
                cubeName = viewModel.cubeName,
                onFind = viewModel::findDevices,
                onCube = viewModel::chooseCube,
                onPin = viewModel::enterPin,
                onApprove = viewModel::approve,
                onHub = viewModel::useHub,
                onFindHubs = viewModel::findHubs,
                onDone = viewModel::finishSetup,
                onClose = if (state.ready) ({ viewModel.show(Screen.ASK) }) else null,
            )
        }
    }
    // Never over the settings or the setup, where the person may be entering something.
    if (update?.ready != null && !update.dismissed && state.ready && state.screen in listOf(Screen.REMOTE, Screen.ASK)) {
        UpdateOverlay(update, onUpdate = { viewModel.updater?.install() }, onDismiss = { viewModel.updater?.dismiss() })
    }
}
