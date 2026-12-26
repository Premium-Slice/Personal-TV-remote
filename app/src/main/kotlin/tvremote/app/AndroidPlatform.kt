package tvremote.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.net.Inet4Address
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidPlatform(private val context: Context) : Platform {
    override val device = "phone"
    override val storage = KeystoreStorage(context)
    override val scratch get() = context.cacheDir
    override val mirrorHelp = "Open Smart View or Cast in your phone's quick settings, then pick the Cube"

    override val installer = PhoneInstaller(context)

    override val microphone = PhoneMicrophone
    override val asksForMicrophone get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !mayRecord(context)
    override val speech = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) PhoneSpeech(context) else NoSpeech

    override fun playCue(start: Boolean) = playSound(Dictation.cue(start))

    override fun localAddress(): Inet4Address? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return manager.allNetworks.firstNotNullOfOrNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            val local = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            if (!local) return@firstNotNullOfOrNull null
            manager.getLinkProperties(network)?.linkAddresses?.map { it.address }
                ?.filterIsInstance<Inet4Address>()?.firstOrNull()
        }
    }
}

/** Encrypts with a key that Android's Keystore holds. */
class KeystoreStorage(context: Context) : Storage {
    private val preferences = context.getSharedPreferences("config", Context.MODE_PRIVATE)

    override fun read(): String? = preferences.getString("config", null)?.let(::decrypt)

    override fun write(text: String) = preferences.edit().putString("config", encrypt(text)).apply()

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return encode(cipher.iv) + ":" + encode(cipher.doFinal(text.toByteArray()))
    }

    private fun decrypt(text: String): String {
        val (iv, data) = text.split(":").map(::decode)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return cipher.doFinal(data).decodeToString()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private fun encode(data: ByteArray) = Base64.encodeToString(data, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val KEY = "config"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}

/** Opens Samsung's Smart View, or Android's own list of screens on other phones. Only the person can start sharing. */
fun openScreenPicker(context: Context): Boolean = listOf(
    Intent().setClassName("com.samsung.android.smartmirroring", "com.samsung.android.smartmirroring.CastingActivity"),
    Intent(Settings.ACTION_CAST_SETTINGS),
).any { intent ->
    try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}

private fun mayRecord(context: Context) =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
fun microphoneAccess(): MicrophoneAccess {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(mayRecord(context)) }
    var answer by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        answer?.invoke(it)
        answer = null
    }
    // It can also be changed in the phone's settings.
    LifecycleResumeEffect(Unit) {
        allowed = mayRecord(context)
        onPauseOrDispose {}
    }
    return MicrophoneAccess(allowed, "Allow the microphone for TV Remote in your phone's settings, under Apps") {
        answer = it
        question.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
fun OnBack(enabled: Boolean = true, onBack: () -> Unit) = BackHandler(enabled, onBack)

@Composable
fun pressFeedback(): () -> Unit {
    val view = LocalView.current
    return { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
}

/** Opens a web page, and gives false if there is no browser. */
@Composable
fun pageOpener(): (String) -> Boolean {
    val links = LocalUriHandler.current
    return { page ->
        try {
            links.openUri(page)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }
}

@Composable
fun painter(picture: Picture): Painter = painterResource(
    when (picture) {
        Picture.BACK -> R.drawable.ic_back
        Picture.BACKSPACE -> R.drawable.ic_backspace
        Picture.CHAT -> R.drawable.ic_chat
        Picture.DOWN -> R.drawable.ic_down
        Picture.EXIT -> R.drawable.ic_exit
        Picture.HOME -> R.drawable.ic_home
        Picture.KEYBOARD -> R.drawable.ic_keyboard
        Picture.LEFT -> R.drawable.ic_left
        Picture.LIVE -> R.drawable.ic_live
        Picture.MENU -> R.drawable.ic_menu
        Picture.MIC -> R.drawable.ic_mic
        Picture.MUTE -> R.drawable.ic_mute
        Picture.PLAY -> R.drawable.ic_play
        Picture.PLAY_PAUSE -> R.drawable.ic_play_pause
        Picture.POWER -> R.drawable.ic_power
        Picture.REMOTE -> R.drawable.ic_remote
        Picture.RIGHT -> R.drawable.ic_right
        Picture.SEND -> R.drawable.ic_send
        Picture.SETUP -> R.drawable.ic_setup
        Picture.SKIP_AHEAD -> R.drawable.ic_skip_ahead
        Picture.SKIP_BACK -> R.drawable.ic_skip_back
        Picture.UP -> R.drawable.ic_up
        Picture.VOLUME_DOWN -> R.drawable.ic_volume_down
        Picture.VOLUME_UP -> R.drawable.ic_volume_up
    },
)
