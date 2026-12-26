package tvremote.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException

/** [folder] belongs to the Windows account of the person who uses the app. */
class DesktopPlatform(private val folder: File, lock: Lock = WindowsLock) : Platform {
    override val device = "computer"
    override val storage = LockedFile(File(folder, "config"), lock)
    override val scratch get() = folder.apply { mkdirs() }
    override val mirrorHelp = "For your phone, open Smart View or Cast. For this computer, press Windows and K. Then pick the Cube"

    /** The Windows app doesn't update itself yet. */
    override val installer = null

    override val microphone = LineIn
    override val asksForMicrophone = false
    override val speech = null

    override fun playCue(start: Boolean) = playSound(Dictation.cue(start))

    /** What the command line opened last. */
    val recent = LockedFile(File(folder, "recent"), lock)

    override fun localAddress(): Inet4Address? = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.isVirtual && it.hardwareAddress != null }
        .flatMap { network -> network.inetAddresses.asSequence().filterIsInstance<Inet4Address>().map { network to it } }
        .filter { (_, address) -> address.isSiteLocalAddress }
        // Home routers mostly use 192.168 addresses, and other software mostly doesn't.
        .sortedWith(compareBy({ (network, _) -> network.isExtra }, { (_, address) -> !address.hostAddress.startsWith("192.168.") }))
        .map { it.second }
        .firstOrNull()

    companion object {
        /** VPNs and virtual machines add networks of their own, so these are only tried last. */
        private val NOT_HOME = listOf(
            "tap-", "tap0", "wintun", "wireguard", "openvpn", "ipvanish", "vpn", "hyper-v", "vethernet", "vmware", "virtualbox", "wsl", "bluetooth",
        )

        private val NetworkInterface.isExtra
            get() = "$name $displayName".lowercase().let { text -> NOT_HOME.any(text::contains) }

        fun open() = DesktopPlatform(File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "TV Remote"))
    }
}

interface Lock {
    fun close(data: ByteArray): ByteArray

    @Throws(GeneralSecurityException::class)
    fun open(data: ByteArray): ByteArray
}

/** Windows keeps the key itself, and gives it only to the account that locked the data. */
object WindowsLock : Lock {
    override fun close(data: ByteArray): ByteArray = Crypt32Util.cryptProtectData(data)

    override fun open(data: ByteArray): ByteArray = try {
        Crypt32Util.cryptUnprotectData(data)
    } catch (e: Win32Exception) {
        throw GeneralSecurityException(e)
    }
}

class LockedFile(private val file: File, private val lock: Lock) : Storage {
    override fun read(): String? = if (file.exists()) lock.open(file.readBytes()).decodeToString() else null

    /** The window and the command line can both be running, so neither may see half a file. */
    override fun write(text: String) {
        file.parentFile.mkdirs()
        val new = File.createTempFile(file.name, null, file.parentFile)
        try {
            new.writeBytes(lock.close(text.toByteArray()))
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            new.delete()
        }
    }
}

/** What Escape does now. The newest one goes first. */
class BackStack {
    private val actions = mutableListOf<() -> Unit>()

    fun add(action: () -> Unit) = actions.add(action)
    fun remove(action: () -> Unit) = actions.remove(action)
    fun goBack(): Boolean = actions.lastOrNull()?.invoke() != null
}

val LocalBackStack = staticCompositionLocalOf { BackStack() }

@Composable
fun OnBack(enabled: Boolean = true, onBack: () -> Unit) {
    val stack = LocalBackStack.current
    val current by rememberUpdatedState(onBack)
    DisposableEffect(stack, enabled) {
        val action = { current() }
        if (enabled) stack.add(action)
        onDispose { stack.remove(action) }
    }
}

/** Windows has one switch for all desktop apps and doesn't ask about each one. */
@Composable
fun microphoneAccess() = MicrophoneAccess(allowed = true, help = "") { it(true) }

/** A mouse click can be felt already. */
@Composable
fun pressFeedback(): () -> Unit = {}

/** Opens a web page, and gives false if there is no browser. */
@Composable
fun pageOpener(): (String) -> Boolean = { page ->
    try {
        Desktop.getDesktop().browse(URI(page))
        true
    } catch (e: IOException) {
        false
    } catch (e: UnsupportedOperationException) {
        false
    }
}

@Suppress("DEPRECATION")
@Composable
fun painter(picture: Picture): Painter = painterResource("drawable/ic_${picture.name.lowercase()}.xml")
