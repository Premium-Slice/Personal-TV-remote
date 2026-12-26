package tvremote.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

private const val YOUTUBE_HELP = "Optional and free. Videos and channels open without it, but it lets you play an exact live stream, " +
    "say “go 1 minute into the video” or “go to the part where he talks about batteries”."
private const val MAX_LIST = 40_000
private const val KEY_PAGE = "https://aistudio.google.com/apikey"
private const val YOUTUBE_PAGE = "https://console.cloud.google.com/apis/library/youtube.googleapis.com"
private const val CREDENTIALS_PAGE = "https://console.cloud.google.com/apis/credentials"

/** An optional step of setup. The remote works without it. */
@Composable
fun GeminiScreen(state: KeyState, onKey: (String) -> Unit, onSkip: () -> Unit) = Page("Setup") {
    Step(
        "Ask in your own words",
        "Google's Gemini can fix typos and handle longer requests, like “watch The Office and turn it down”. " +
            "It's optional, and the free plan needs only a Google account.",
    ) {
        GeminiKey(state, onKey)
        TextButton(onSkip, Modifier.fillMaxWidth(), enabled = !state.checking) { Text("Skip for now") }
    }
}

@Composable
fun MicrophoneScreen(onAllow: () -> Unit, onSkip: () -> Unit) = Page("Setup") {
    Step(
        "Talk to the remote",
        "Hold the microphone button in the chat, say what you want, and let go. It records only while you hold it.",
    ) {
        Main("Allow the microphone", true, onAllow)
        TextButton(onSkip, Modifier.fillMaxWidth()) { Text("Skip for now") }
    }
}

@Composable
fun SettingsScreen(
    gemini: KeyState,
    channels: String,
    onKey: (String) -> Unit,
    onRemoveKey: () -> Unit,
    youTube: KeyState,
    onYouTubeKey: (String) -> Unit,
    onRemoveYouTubeKey: () -> Unit,
    onChannels: (String) -> Unit,
    onDevices: () -> Unit,
    update: UpdateState?,
    onCheck: () -> Unit,
    onUpdate: () -> Unit,
    onClose: () -> Unit,
) = Page("Settings", onClose) {
    if (gemini.connected) {
        Step("Gemini is connected", "Requests that the app doesn't know by itself go to Gemini.") {
            Secondary("Remove the key", onRemoveKey)
        }
    } else {
        Step("Connect Gemini", "It fixes typos and handles longer requests.") { GeminiKey(gemini, onKey) }
    }
    if (youTube.connected) {
        Step("YouTube search is connected", "The app can find exact videos and jump to times in them.") {
            Secondary("Remove the YouTube key", onRemoveYouTubeKey)
        }
    } else {
        Step(
            "Connect YouTube search",
            YOUTUBE_HELP,
        ) { YouTubeKey(youTube, onYouTubeKey) }
    }
    var typed by remember { mutableStateOf(channels) }
    Step("Live TV channels", "Put one on each line, with its name and number. Then you can ask for it by name. " +
        "To get the built-in list back, clear this and save.") {
        OutlinedTextField(
            typed,
            { typed = it.take(MAX_LIST) },
            Modifier.fillMaxWidth(),
            placeholder = { Text("FOX 31-1\nCBS 4-1") },
            minLines = 3,
            maxLines = 10,
            shape = RoundedCornerShape(16.dp),
        )
        Main(if (typed.trim() == channels) "Saved" else "Save channels", typed.trim() != channels) { onChannels(typed) }
    }
    Step("Devices", "Find the Cube and hub again if they moved or were replaced.") { Secondary("Set up devices", onDevices) }
    if (update != null) {
        Step("Version ${update.version}", update.message ?: "New versions install by themselves when you leave the app.") {
            when {
                update.ready != null -> Main("Install version ${update.ready}", !update.working, onUpdate)
                else -> Secondary("Check for updates", onCheck)
            }
        }
    }
}

@Composable
private fun GeminiKey(state: KeyState, onKey: (String) -> Unit) = KeyEntry(
    "Gemini",
    state,
    listOf("Get a free key" to KEY_PAGE),
    "This opens Google's page. Tap Create API key, copy it, then come back and paste it here. " +
        "Google can use free requests to improve its products.",
    onKey,
)

/** Google's search needs its own key, because the service has to be turned on first. */
@Composable
private fun YouTubeKey(state: KeyState, onKey: (String) -> Unit) = KeyEntry(
    "YouTube",
    state,
    listOf("1. Turn on YouTube search" to YOUTUBE_PAGE, "2. Create a key" to CREDENTIALS_PAGE),
    "On the first page, tap Enable. Google may ask you to accept its terms and create a project first. " +
        "On the second, tap Create credentials, then API key. Under API restrictions, tick only YouTube Data API v3, " +
        "and leave the application restriction on None. Tap Create, then copy the key and paste it here.",
    onKey,
)

@Composable
private fun KeyEntry(
    name: String,
    state: KeyState,
    pages: List<Pair<String, String>>,
    help: String,
    onKey: (String) -> Unit,
) {
    val openPage = pageOpener()
    var key by remember { mutableStateOf("") }
    var failedPage by remember { mutableStateOf<String?>(null) }
    for ((label, page) in pages) {
        Secondary(label) {
            failedPage = page.takeUnless(openPage)
        }
    }
    Text(help, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        key,
        { key = it.take(300) },
        Modifier.fillMaxWidth(),
        enabled = !state.checking,
        label = { Text("$name key") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, keyboardType = KeyboardType.Password),
        shape = RoundedCornerShape(16.dp),
    )
    val error = failedPage?.let { "I couldn't open a browser. Go to $it" } ?: state.error
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Main(if (state.checking) "Checking the key…" else "Connect $name", key.isNotBlank() && !state.checking) { onKey(key) }
}

@Composable
private fun Page(title: String, onClose: (() -> Unit)? = null, content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (onClose != null) TextButton(onClose) { Text("Close") }
    }
    content()
}

@Composable
private fun Secondary(label: String, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)) { Text(label) }
