package tvremote.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Covers the whole screen. Touches stop here, so nothing behind it can be pressed by accident. */
@Composable
fun UpdateOverlay(update: UpdateState, onUpdate: () -> Unit, onDismiss: () -> Unit) {
    OnBack(onBack = onDismiss)
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.9f))
            .pointerInput(Unit) { detectTapGestures {} }
            .safeDrawingPadding()
            .padding(horizontal = 40.dp),
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Text("Update Required", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            update.message ?: "Version ${update.ready} is ready. The app closes to install it, and then you can open it again.",
            Modifier.padding(bottom = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Button(onUpdate, Modifier.fillMaxWidth().height(56.dp), enabled = !update.working, shape = RoundedCornerShape(16.dp)) {
            Text("Click to Download", style = MaterialTheme.typography.titleMedium)
        }
        OutlinedButton(onDismiss, Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)) {
            Text("Dismiss", style = MaterialTheme.typography.titleMedium)
        }
    }
}
