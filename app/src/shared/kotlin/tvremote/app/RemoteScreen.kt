package tvremote.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tvremote.core.Action
import tvremote.core.Button
import tvremote.core.Choice
import tvremote.core.VpnState

private val keyShape = RoundedCornerShape(16.dp)
/** One tap. Holding the key changes the volume one at a time, so that it can stop anywhere. */
private const val VOLUME_STEP = 2
private const val HOLD_DELAY_MILLIS = 450L
private const val HOLD_INTERVAL_MILLIS = 220L

/** Each source has its own color, so it is clear which Home button is showing. */
private val Watching.color
    get() = when (this) {
        Watching.FIRE_TV -> Color(0xFFFFB074)
        Watching.LIVE_TV -> Color(0xFF8AB8FF)
        Watching.HDMI_3 -> Color(0xFFCBB2FF)
    }
private val Watching.label
    get() = when (this) {
        Watching.FIRE_TV -> "Fire TV"
        Watching.LIVE_TV -> "Live TV"
        Watching.HDMI_3 -> "HDMI 3"
    }
private val Watching.action
    get() = when (this) {
        Watching.FIRE_TV -> Action.WatchFireTv
        Watching.LIVE_TV -> Action.WatchLiveTv
        Watching.HDMI_3 -> Action.WatchHdmi3
    }

private enum class Panel { NONE, KEYBOARD, NUMBERS }

@Composable
fun RemoteScreen(
    state: UiState,
    update: UpdateState?,
    onUpdate: () -> Unit,
    onAction: (Action) -> Unit,
    onRepeat: (Action) -> Unit,
    onTyping: (Boolean) -> Unit,
    onType: (String) -> Unit,
    onClearText: () -> Unit,
    onFinishTyping: () -> Unit,
    onRunAgain: () -> Unit,
    onDismissVpn: () -> Unit,
    onCancelSearch: () -> Unit,
    onChoice: (Choice) -> Unit,
    onClose: () -> Unit,
) {
    var panel by rememberSaveable { mutableStateOf(Panel.NONE) }
    val press = { button: Button -> onAction(Action.Press(button)) }
    val hold = { button: Button -> onRepeat(Action.Press(button)) }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                ChatCorner(onClose)
                Text(
                    state.status,
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    color = if (state.statusFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.size(28.dp))
            }
            if (update?.ready != null && update.needsTap) UpdateNotice(update, onUpdate)
            state.searchingFor?.let { SearchNotice(it, onCancelSearch) }
            if (state.choices.isNotEmpty()) {
                Keys {
                    for (choice in state.choices) {
                        val label = if (state.choices.size == 1) choice.label else choice.label.replace("Watch on ", "Watch on\n")
                        val colors = MaterialTheme.colorScheme
                        val icon = if (state.choices.size < 3) Picture.PLAY else null
                        Key(icon, choice.label, label, showLabel = true, color = colors.onPrimaryContainer, background = colors.primaryContainer) { onChoice(choice) }
                    }
                }
            }
            state.vpnStop?.let { VpnNotice(state.vpn, onRunAgain, onDismissVpn) }
            Keys {
                Key(Picture.POWER, "Power On", showLabel = true) { onAction(Action.PowerOn) }
                Key(Picture.POWER, "Power Off", showLabel = true) { onAction(Action.PowerOff) }
            }
            SourceSwitch(state.watching) { onAction(it.action) }
            if (state.watching == Watching.FIRE_TV) {
                Keys {
                    Key(null, "Stremio", showLabel = true) { onAction(Action.WatchStremio) }
                    Key(null, "YouTube", showLabel = true) { onAction(Action.OpenSmartTube) }
                    VpnKey(state.vpn) { onAction(Action.OpenIpvanish) }
                }
            } else if (state.watching == Watching.LIVE_TV) {
                Keys {
                    Key(null, "Guide", showLabel = true) { press(Button.GUIDE) }
                    Key(null, "Channels", showLabel = true) { press(Button.CHANNEL_LIST) }
                    Key(null, "1 2 3", showLabel = true) { panel = Panel.NUMBERS }
                }
            }
            DirectionPad(state.watching.color, press, hold)
            Keys {
                Key(Picture.BACK, "Back") { press(Button.BACK) }
                val home = if (state.watching == Watching.FIRE_TV) Button.FIRE_TV_HOME else Button.TV_HOME
                val homeLabel = if (state.watching == Watching.FIRE_TV) "Fire TV Home" else "TV Home"
                Key(Picture.HOME, homeLabel, showLabel = true, stacked = true, color = state.watching.color) { press(home) }
                if (state.watching == Watching.FIRE_TV) {
                    Key(Picture.LIVE, "Fire TV live channels") { press(Button.FIRE_TV_LIVE) }
                    Key(Picture.MENU, "Menu") { press(Button.FIRE_TV_MENU) }
                } else {
                    Key(Picture.EXIT, "Exit TV menu") { press(Button.TV_EXIT) }
                }
            }
            if (state.watching == Watching.FIRE_TV) {
                Keys {
                    Key(Picture.SKIP_BACK, "Rewind") { onAction(Action.Skip(forward = false)) }
                    Key(Picture.PLAY_PAUSE, "Play or pause") { onAction(Action.PlayPause) }
                    Key(Picture.SKIP_AHEAD, "Fast forward") { onAction(Action.Skip(forward = true)) }
                }
            } else if (state.watching == Watching.LIVE_TV) {
                Keys {
                    Key(Picture.DOWN, "Channel down", "CH", showLabel = true) { press(Button.CHANNEL_DOWN) }
                    Key(Picture.UP, "Channel up", "CH", showLabel = true) { press(Button.CHANNEL_UP) }
                }
            }
            Keys {
                Key(Picture.VOLUME_DOWN, "Volume down", onRepeat = { hold(Button.VOLUME_DOWN) }) { onAction(Action.Press(Button.VOLUME_DOWN, VOLUME_STEP)) }
                Key(Picture.MUTE, "Mute") { press(Button.MUTE) }
                Key(Picture.VOLUME_UP, "Volume up", onRepeat = { hold(Button.VOLUME_UP) }) { onAction(Action.Press(Button.VOLUME_UP, VOLUME_STEP)) }
            }
            if (state.watching == Watching.FIRE_TV) {
                Keys { Key(Picture.KEYBOARD, "Type on the TV", showLabel = true) { panel = Panel.KEYBOARD } }
            }
            Spacer(Modifier.height(4.dp))
        }
        when (panel) {
            Panel.NONE -> Unit
            Panel.KEYBOARD -> BottomPanel("Type on the TV", { panel = Panel.NONE }) {
                TypingPanel(state.typingError, onTyping, onType, onClearText, onFinishTyping)
            }
            Panel.NUMBERS -> BottomPanel("Channel", { panel = Panel.NONE }) { NumberPad { onAction(Action.EnterChannel(it)) } }
        }
    }
}

/** Looks like the turned corner of the chat page underneath, and goes back to it. */
@Composable
private fun ChatCorner(onClick: () -> Unit) = Row(
    Modifier.offset(x = (-20).dp).fillMaxHeight()
        .clip(RoundedCornerShape(bottomEnd = 24.dp))
        .background(MaterialTheme.colorScheme.primary)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(start = 16.dp, end = 20.dp),
    Arrangement.spacedBy(8.dp),
    Alignment.CenterVertically,
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimary) {
        Icon(painter(Picture.CHAT), "Back to", Modifier.size(20.dp))
        Text("Chat", style = MaterialTheme.typography.titleSmall)
    }
}

/** Shows only when the update can't go in by itself. */
@Composable
private fun UpdateNotice(update: UpdateState, onUpdate: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, keyShape).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(update.message ?: "Version ${update.ready} is ready", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    TextButton(onUpdate, enabled = !update.working) { Text("Install") }
}

/** Stays above the remote, so that the keys below can connect IPVanish. */
@Composable
private fun VpnNotice(vpn: VpnState, onRunAgain: () -> Unit, onDismiss: () -> Unit) {
    val color = if (vpn == VpnState.ON) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    Column(
        Modifier.fillMaxWidth().border(1.dp, color, keyShape).padding(start = 16.dp, top = 12.dp, end = 8.dp),
    ) {
        Text(
            when (vpn) {
                VpnState.ON -> "IPVanish is connected"
                VpnState.OFF -> "IPVanish not connected!"
                VpnState.UNKNOWN -> "I couldn't check IPVanish"
            },
            color = color,
            style = MaterialTheme.typography.titleMedium,
        )
        Row(Modifier.align(Alignment.End)) {
            TextButton(onDismiss) { Text("Dismiss") }
            TextButton(onRunAgain) { Text("Run it again") }
        }
    }
}

@Composable
private fun SourceSwitch(selected: Watching, onSelect: (Watching) -> Unit) =
    Row(
        Modifier.fillMaxWidth().height(48.dp).background(MaterialTheme.colorScheme.surfaceVariant, keyShape).padding(4.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        for (source in Watching.entries) {
            val on = source == selected
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .semantics { this.selected = on }
                    .remoteKey("Watch ${source.label}", RoundedCornerShape(12.dp), if (on) source.color else Color.Transparent, null) {
                        onSelect(source)
                    },
                Alignment.Center,
            ) {
                Text(
                    source.label,
                    color = if (on) Color(0xFF101418) else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }

@Composable
private fun RowScope.VpnKey(vpn: VpnState, onPress: () -> Unit) = Key(
    null,
    "IPVanish",
    showLabel = true,
    detail = when (vpn) {
        VpnState.ON -> "VPN on"
        VpnState.OFF -> "VPN off"
        VpnState.UNKNOWN -> "VPN unknown"
    },
    detailColor = when (vpn) {
        VpnState.ON -> MaterialTheme.colorScheme.primary
        VpnState.OFF -> MaterialTheme.colorScheme.error
        VpnState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    },
    onPress = onPress,
)

/** Slides over the bottom of the remote. The arrow, Back or a tap outside closes it. */
@Composable
private fun BottomPanel(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    OnBack(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f))
                .pointerInput(onClose) { detectTapGestures { onClose() } },
        )
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 20.dp).padding(bottom = 16.dp),
            Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClose) { Icon(painter(Picture.DOWN), "Close") }
            }
            content()
        }
    }
}

@Composable
private fun TypingPanel(
    error: String?,
    onTyping: (Boolean) -> Unit,
    onType: (String) -> Unit,
    onClear: () -> Unit,
    onFinish: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    DisposableEffect(Unit) {
        onTyping(true)
        focus.requestFocus()
        onDispose { onTyping(false) }
    }
    OutlinedTextField(
        text,
        {
            text = it
            onType(it)
        },
        Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text("Open a text box on the TV first") },
        trailingIcon = {
            TextButton({
                text = ""
                onClear()
            }) { Text("Clear") }
        },
        singleLine = true,
        shape = keyShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onFinish() }),
    )
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

/** The number is typed here first, because the TV has no way to take back a digit. */
@Composable
private fun NumberPad(onEnter: (String) -> Unit) {
    var number by rememberSaveable { mutableStateOf("") }
    val background = MaterialTheme.colorScheme.background
    // Only keeps what can become a channel, so Go works for any number, listed or not.
    val add = { key: String -> if (Action.isChannel((number + key).removeSuffix("-"))) number += key }
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            number.ifEmpty { "Type a channel, like 10–2" },
            Modifier.weight(1f),
            color = if (number.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
            style = if (number.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.headlineMedium,
        )
        IconButton({ number = number.dropLast(1) }, enabled = number.isNotEmpty()) {
            Icon(painter(Picture.BACKSPACE), "Delete the last digit")
        }
    }
    for (row in listOf("123", "456", "789")) {
        Keys { for (digit in row) Key(null, "$digit", showLabel = true, background = background) { add("$digit") } }
    }
    val ready = number.isNotEmpty()
    Keys {
        Key(null, "Dash", "–", showLabel = true, background = background) { if ('-' !in number) add("-") }
        Key(null, "0", showLabel = true, background = background) { add("0") }
        Key(null, "Go", showLabel = true, color = if (ready) Watching.LIVE_TV.color else MaterialTheme.colorScheme.outline, background = background) {
            if (ready) {
                onEnter(number.removeSuffix("-"))
                number = ""
            }
        }
    }
}

@Composable
private fun Keys(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), content = content)

@Composable
private fun RowScope.Key(
    icon: Picture?,
    name: String,
    label: String = name,
    showLabel: Boolean = false,
    stacked: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onBackground,
    background: Color = MaterialTheme.colorScheme.surfaceVariant,
    detail: String? = null,
    detailColor: Color = Color.Unspecified,
    onRepeat: (() -> Unit)? = null,
    onPress: () -> Unit,
) {
    val modifier = Modifier.weight(1f).heightIn(min = 56.dp)
        .remoteKey(if (detail == null) name else "$name, $detail", keyShape, background, onRepeat, onPress)
        .padding(horizontal = 6.dp, vertical = 6.dp)
    val iconPart = @Composable { if (icon != null) Icon(painter(icon), null, Modifier.size(24.dp), tint = color) }
    val textPart = @Composable {
        if (showLabel) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val style = if (stacked) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall
                Text(label, color = color, style = style, textAlign = TextAlign.Center)
                if (detail != null) Text(detail, color = detailColor, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (stacked) {
        Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
            iconPart()
            textPart()
        }
    } else {
        Row(modifier, Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            iconPart()
            textPart()
        }
    }
}

@Composable
private fun DirectionPad(color: Color, press: (Button) -> Unit, hold: (Button) -> Unit) {
    @Composable
    fun Direction(icon: Picture, label: String, button: Button, modifier: Modifier) = Box(
        modifier.remoteKey(label, keyShape, Color.Transparent, { hold(button) }) { press(button) },
        Alignment.Center,
    ) {
        Icon(painter(icon), null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.onBackground)
    }
    Box(Modifier.size(200.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)) {
        Direction(Picture.UP, "Up", Button.UP, Modifier.align(Alignment.TopCenter).size(92.dp, 64.dp))
        Direction(Picture.DOWN, "Down", Button.DOWN, Modifier.align(Alignment.BottomCenter).size(92.dp, 64.dp))
        Direction(Picture.LEFT, "Left", Button.LEFT, Modifier.align(Alignment.CenterStart).size(64.dp, 92.dp))
        Direction(Picture.RIGHT, "Right", Button.RIGHT, Modifier.align(Alignment.CenterEnd).size(64.dp, 92.dp))
        Box(
            Modifier.align(Alignment.Center).size(80.dp)
                .remoteKey("OK", CircleShape, MaterialTheme.colorScheme.background, null) { press(Button.OK) },
            Alignment.Center,
        ) {
            Text("OK", color = color, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Acts on touch rather than release, so a press feels immediate. Holding repeats where it makes sense. */
private fun Modifier.remoteKey(
    label: String,
    shape: Shape,
    background: Color,
    onRepeat: (() -> Unit)?,
    onPress: () -> Unit,
): Modifier = composed {
    val feedback = pressFeedback()
    val scope = rememberCoroutineScope()
    val press by rememberUpdatedState(onPress)
    val repeat by rememberUpdatedState(onRepeat)
    var pressed by remember { mutableStateOf(false) }
    clip(shape)
        .background(background)
        .background(if (pressed) Color.White.copy(alpha = 0.16f) else Color.Transparent)
        .semantics {
            role = Role.Button
            contentDescription = label
            onClick { press(); true }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown().consume()
                pressed = true
                feedback()
                press()
                val holding = scope.launch {
                    delay(HOLD_DELAY_MILLIS)
                    while (true) {
                        repeat?.invoke() ?: break
                        delay(HOLD_INTERVAL_MILLIS)
                    }
                }
                try {
                    waitForUpOrCancellation()
                } finally {
                    holding.cancel()
                    pressed = false
                }
            }
        }
}
