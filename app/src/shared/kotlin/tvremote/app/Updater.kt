package tvremote.app

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tvremote.core.Updates

/** How this kind of device puts a new version in place. */
interface Installer {
    /** The version that is running. */
    val version: String

    /** The name of this kind of device in the list of files. */
    val kind: String

    /** Whether the person has allowed this app to install updates. */
    val allowed: Boolean

    /** Opens the setting that [allowed] depends on. */
    fun askToAllow()

    /** Replaces the app, which ends it. Comes back only if that didn't happen. A [quiet] one never shows a question. */
    suspend fun install(files: List<File>, quiet: Boolean): NotInstalled
}

/** [problem] is null if the system only wants the person to confirm. */
data class NotInstalled(val problem: String?)

data class UpdateState(
    val version: String = "",
    /** The new version that has been downloaded and checked. */
    val ready: String? = null,
    /** True if it can't go in without the person. */
    val needsTap: Boolean = false,
    val working: Boolean = false,
    /** The person closed the notice. It comes back with the next check. */
    val dismissed: Boolean = false,
    val message: String? = null,
)

/** Downloads new versions by itself, and installs them once the app is out of sight. */
class Updater(
    private val scope: CoroutineScope,
    private val installer: Installer,
    private val folder: File,
    private val updates: Updates = Updates(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var files = emptyList<File>()
    private var checked: Long? = null

    /** The person chose to install, and first had to allow it in the settings. */
    private var wanted = false
    private val _state = MutableStateFlow(UpdateState(installer.version))
    val state: StateFlow<UpdateState> = _state

    /** Runs whenever the app comes into view. */
    fun appShown() {
        if (_state.value.ready != null) _state.update { it.copy(needsTap = it.needsTap || !installer.allowed) }
        if (wanted) {
            wanted = false
            if (installer.allowed) return install()
        }
        if (checked.let { it == null || now() - it > CHECK_MILLIS }) check(asked = false)
    }

    /** Only a check that the person asked for tells them that nothing was found or that it failed. */
    fun check(asked: Boolean = true) {
        if (_state.value.working) return
        checked = now()
        _state.update { it.copy(working = true, message = if (asked) "Checking for updates…" else null) }
        scope.launch {
            val message = try {
                val update = withContext(Dispatchers.IO) {
                    updates.find(installer.version, installer.kind)?.also { files = updates.download(it, folder) }
                }
                if (update != null) _state.update { it.copy(ready = update.version, needsTap = !installer.allowed, dismissed = false) }
                if (update == null) "This is the newest version" else null
            } catch (e: IOException) {
                "I couldn't check for updates. ${e.message ?: "Check your internet"}"
            }
            _state.update { it.copy(working = false, message = message.takeIf { asked }) }
        }
    }

    fun install() {
        if (_state.value.ready == null || _state.value.working) return
        if (!installer.allowed) {
            wanted = true
            return installer.askToAllow()
        }
        run(quiet = false)
    }

    fun dismiss() = _state.update { it.copy(dismissed = true) }

    /** Installing closes the app, so it waits until nobody is looking at it. */
    fun appHidden(idle: Boolean) {
        val state = _state.value
        if (idle && state.ready != null && !state.needsTap && !state.working && installer.allowed) run(quiet = true)
    }

    private fun run(quiet: Boolean) {
        _state.update { it.copy(working = true, message = "Installing…") }
        scope.launch {
            val result = installer.install(files, quiet)
            _state.update { it.copy(working = false, needsTap = true, message = result.problem) }
        }
    }

    private companion object {
        const val CHECK_MILLIS = 60 * 60 * 1000L
    }
}
