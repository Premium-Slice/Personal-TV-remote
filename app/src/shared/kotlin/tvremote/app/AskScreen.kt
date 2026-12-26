package tvremote.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import tvremote.core.Choice

@Composable
fun AskScreen(
    text: String,
    onText: (String) -> Unit,
    entries: List<Entry>,
    searchingFor: String?,
    onAsk: (String) -> Unit,
    voice: VoiceState,
    onTalk: () -> Unit,
    onTalked: () -> Unit,
    onCancelSearch: () -> Unit,
    onChoice: (Choice) -> Unit,
    onRemote: () -> Unit,
    onSettings: () -> Unit,
) {
    val send = {
        if (text.isNotBlank()) {
            onAsk(text.trim())
            onText("")
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("TV Remote", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onSettings) { Icon(painter(Picture.SETUP), "Settings") }
        }
        if (entries.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.Center) {
                Text("What do you want to watch or do?", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(16.dp))
                for (example in listOf("Search for Interstellar", "Volume up 5", "Turn everything off")) {
                    Text(
                        "“$example”",
                        Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(entries.asReversed(), key = { it.id }) { EntryRow(it, onChoice) }
            }
        }
        searchingFor?.let { SearchNotice(it, onCancelSearch, Modifier.padding(top = 16.dp)) }
        voice.problem?.let {
            Text(
                it,
                Modifier.padding(top = 16.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        // The graph takes the button's place, so nothing moves under the finger.
        Box(Modifier.fillMaxWidth().height(88.dp), Alignment.Center) {
            if (voice.listening) {
                AudioGraph(voice.levels, Modifier.fillMaxWidth().height(72.dp))
            } else {
                Button(onRemote, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(painter(Picture.REMOTE), null, Modifier.size(22.dp))
                    Text("Remote", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = onText,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        when {
                            voice.listening -> "Listening…"
                            voice.writing -> "Writing it out…"
                            else -> "Type, or hold the mic"
                        },
                        maxLines = 1,
                    )
                },
                trailingIcon = {
                    IconButton(send, enabled = text.isNotBlank()) { Icon(painter(Picture.SEND), "Send") }
                },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
            )
            TalkButton(voice.listening, onTalk, onTalked)
        }
    }
}

/** Records from touch to release, even if the finger slides off. */
@Composable
private fun TalkButton(listening: Boolean, onTalk: () -> Unit, onTalked: () -> Unit) {
    val feedback = pressFeedback()
    val talk by rememberUpdatedState(onTalk)
    val talked by rememberUpdatedState(onTalked)
    val isListening by rememberUpdatedState(listening)
    DisposableEffect(Unit) { onDispose { talked() } }
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(56.dp)
            .background(if (listening) RECORDING else colors.primary, RoundedCornerShape(16.dp))
            .semantics {
                role = Role.Button
                contentDescription = "Hold to talk"
                // A screen reader can't hold a button, so there it starts and stops.
                onClick { if (isListening) talked() else talk(); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    feedback()
                    talk()
                    try {
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        talked()
                    }
                }
            },
        Alignment.Center,
    ) {
        Icon(painter(Picture.MIC), null, Modifier.size(26.dp), tint = if (listening) Color.White else colors.onPrimary)
    }
}

/** Thin bars around a middle line. The newest is on the right. */
@Composable
fun AudioGraph(levels: List<Float>, modifier: Modifier = Modifier) = Canvas(
    modifier.background(GRAPH, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 8.dp)
        .semantics { contentDescription = "Recording" },
) {
    val step = 5.5.dp.toPx()
    val width = 2.dp.toPx()
    val count = (size.width / step).toInt()
    val shown = levels.takeLast(count)
    for (index in 0 until count) {
        val level = shown.getOrElse(index - (count - shown.size)) { 0f }
        val height = maxOf(size.height * level, width * 2)
        val x = size.width - (count - index - 0.5f) * step
        drawLine(BARS, Offset(x, (size.height - height) / 2), Offset(x, (size.height + height) / 2), width, StrokeCap.Round)
    }
}

private val RECORDING = Color(0xFFE5484D)
private val GRAPH = Color(0xFF001C2D)
private val BARS = Color(0xFFFDF8F1)

@Composable
fun SearchNotice(channel: String, onCancel: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
        .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text("Finding $channel", style = MaterialTheme.typography.titleSmall)
        Text(
            "The first time can take a few minutes. Keep this app open.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    TextButton(onCancel) { Text("Cancel") }
}

@Composable
private fun EntryRow(entry: Entry, onChoice: (Choice) -> Unit) = Column(Modifier.fillMaxWidth()) {
    Text(
        entry.command,
        Modifier.align(Alignment.End).padding(start = 48.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
    Text(
        entry.reply ?: "Working on it…",
        Modifier.padding(top = 8.dp, end = 48.dp),
        color = when {
            entry.reply == null -> MaterialTheme.colorScheme.onSurfaceVariant
            entry.failed -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onBackground
        },
    )
    if (entry.choices.isNotEmpty()) Choices(entry.choices, onChoice, Modifier.padding(top = 8.dp))
}

/** Buttons for what else the person may have meant. */
@Composable
private fun Choices(choices: List<Choice>, onChoice: (Choice) -> Unit, modifier: Modifier = Modifier) =
    FlowRow(modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        for (choice in choices) {
            ChoiceButton(choice.label) { onChoice(choice) }
        }
    }

/** Small, but it still has the full height for a finger. */
@Composable
private fun ChoiceButton(label: String, onClick: () -> Unit) = Button(
    onClick,
    Modifier.height(36.dp),
    shape = RoundedCornerShape(12.dp),
    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary),
    contentPadding = PaddingValues(start = 9.dp, end = 12.dp),
) {
    Icon(painter(Picture.PLAY), null, Modifier.size(16.dp))
    Text(label, Modifier.padding(start = 5.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
}
