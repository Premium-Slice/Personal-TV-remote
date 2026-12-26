package tvremote.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import tvremote.core.HubInfo

@Composable
fun SetupScreen(
    state: SetupState,
    device: String,
    cubeName: String,
    onFind: () -> Unit,
    onCube: (String) -> Unit,
    onPin: (String) -> Unit,
    onApprove: () -> Unit,
    onHub: (HubInfo) -> Unit,
    onFindHubs: () -> Unit,
    onDone: (String) -> Unit,
    onClose: (() -> Unit)?,
) {
    val idle = state.working == null
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Setup", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (onClose != null && idle) TextButton(onClose) { Text("Close") }
        }
        when (state.step) {
            SetupStep.FIND -> Step(
                "Find your devices",
                "Turn on the TV and Cube, plug in the Broadlink hub, and connect this $device to the same network.",
            ) { Main("Find devices", idle, onFind) }

            SetupStep.CHOOSE_CUBE -> Step(
                "Choose your Cube",
                "A PIN will appear on that TV. If it shows up on the wrong TV, tap Start over and pick the other one.",
            ) {
                state.cubes.forEachIndexed { index, cube ->
                    Choice(cube.name ?: "Fire TV ${index + 1}", cube.host, idle) { onCube(cube.host) }
                }
            }

            SetupStep.PIN -> {
                var pin by remember { mutableStateOf("") }
                Step("Enter the PIN", "Type the 4 digits shown on the TV.") {
                    OutlinedTextField(
                        pin,
                        { pin = it.filter(Char::isDigit).take(8) },
                        Modifier.fillMaxWidth(),
                        enabled = idle,
                        label = { Text("PIN") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Main("Pair", idle && pin.length >= 4) { onPin(pin) }
                    if (idle) TextButton(onFind) { Text("Start over") }
                }
            }

            SetupStep.APPROVE -> Step(
                "Allow this $device on the Cube",
                "ADB Debugging must be on. Tap Continue, then on the TV tick “Always allow” and choose OK.",
            ) { Main("Continue", idle, onApprove) }

            SetupStep.HUB -> Step(
                "Connect the Broadlink hub",
                if (state.hubs.isEmpty()) "I didn't find the hub. Check that it's plugged in and on the same Wi-Fi."
                else "Choose the hub that faces your TV.",
            ) {
                state.hubs.forEach { hub -> Choice(hub.name, hub.host, idle) { onHub(hub) } }
                Main("Look again", idle, onFindHubs)
            }

            SetupStep.DONE -> {
                var name by remember { mutableStateOf(cubeName) }
                Step("Everything is connected", "This $device can now control the Cube, the TV and the soundbar.") {
                    OutlinedTextField(
                        name,
                        { name = it.take(40) },
                        Modifier.fillMaxWidth(),
                        label = { Text("Name for this TV") },
                        singleLine = true,
                    )
                    Main("Start using the remote", idle) { onDone(name) }
                }
            }
        }
        state.working?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text(it, Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun Step(title: String, body: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.headlineSmall)
    Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant)
    content()
}

@Composable
internal fun Main(label: String, enabled: Boolean, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().height(56.dp), enabled, shape = RoundedCornerShape(16.dp)) { Text(label) }

@Composable
private fun Choice(title: String, detail: String, enabled: Boolean, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().height(64.dp), enabled, shape = RoundedCornerShape(16.dp)) {
        Text(title, Modifier.weight(1f))
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
