package tvremote.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import tvremote.core.Action
import tvremote.core.Button

fun main() {
    val viewModel = RemoteViewModel(DesktopPlatform.open())
    val room = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.height
    application {
        val back = remember(::BackStack)
        val state by viewModel.state.collectAsState()
        @Suppress("DEPRECATION")
        Window(
            onCloseRequest = ::exitApplication,
            state = rememberWindowState(position = WindowPosition(Alignment.Center), size = DpSize(400.dp, minOf(room, 800).dp)),
            title = "TV Remote",
            icon = painterResource("drawable/ic_launcher_foreground.xml"),
            onPreviewKeyEvent = { event ->
                val action = if (state.screen == Screen.REMOTE && !viewModel.isTyping) event.action else null
                when {
                    event.key == Key.Escape && event.type == KeyEventType.KeyDown && back.goBack() -> true
                    action == null -> false
                    else -> {
                        if (event.type == KeyEventType.KeyDown) viewModel.press(action)
                        true
                    }
                }
            },
        ) {
            window.minimumSize = Dimension(340, 480)
            CompositionLocalProvider(LocalBackStack provides back) {
                RemoteTheme { App(viewModel, openScreenPicker = { false }) }
            }
        }
    }
}

/** Keys that work while the remote is showing. */
private val KeyEvent.action: Action?
    get() = if (isCtrlPressed || isAltPressed || isMetaPressed) null else when (key) {
        Key.DirectionUp -> Action.Press(Button.UP)
        Key.DirectionDown -> Action.Press(Button.DOWN)
        Key.DirectionLeft -> Action.Press(Button.LEFT)
        Key.DirectionRight -> Action.Press(Button.RIGHT)
        Key.Enter, Key.NumPadEnter -> Action.Press(Button.OK)
        Key.Backspace -> Action.Press(Button.BACK)
        Key.Spacebar -> Action.PlayPause
        Key.Equals, Key.Plus, Key.NumPadAdd -> Action.Press(Button.VOLUME_UP)
        Key.Minus, Key.NumPadSubtract -> Action.Press(Button.VOLUME_DOWN)
        Key.M -> Action.Press(Button.MUTE)
        else -> null
    }

/** A key that is held down repeats, and those repeats must not queue up. */
private fun RemoteViewModel.press(action: Action) = repeat(action)
