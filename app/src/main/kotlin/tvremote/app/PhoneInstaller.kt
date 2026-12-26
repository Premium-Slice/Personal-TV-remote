package tvremote.app

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android lets an app update itself without a question, once the person has allowed it to install apps. */
class PhoneInstaller(private val context: Context) : Installer {
    override val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    override val kind = "android"
    override val allowed get() = context.packageManager.canRequestPackageInstalls()

    override fun askToAllow() {
        val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        try {
            context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override suspend fun install(files: List<File>, quiet: Boolean): NotInstalled {
        val answer = CompletableDeferred<NotInstalled>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        // Android doesn't let an app that is out of sight open its question.
                        if (quiet || question == null) answer.complete(NotInstalled(null))
                        else context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PackageInstaller.STATUS_SUCCESS -> Unit
                    PackageInstaller.STATUS_FAILURE_ABORTED -> answer.complete(NotInstalled(null))
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> answer.complete(NotInstalled("Your phone blocked the update. On a Samsung phone, turn off Auto Blocker"))
                    PackageInstaller.STATUS_FAILURE_STORAGE -> answer.complete(NotInstalled("There isn't enough room on the phone for the update"))
                    else -> answer.complete(NotInstalled("The update didn't install. ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}".trim()))
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(RESULT), ContextCompat.RECEIVER_NOT_EXPORTED)
        var session: Int? = null
        try {
            session = withContext(Dispatchers.IO) { start(files.single()) }
            return answer.await()
        } catch (e: IOException) {
            return NotInstalled("The update didn't install. ${e.message.orEmpty()}".trim())
        } catch (e: SecurityException) {
            return NotInstalled("Your phone didn't allow the update")
        } catch (e: IllegalStateException) {
            return NotInstalled("The update didn't install. ${e.message.orEmpty()}".trim())
        } finally {
            context.unregisterReceiver(receiver)
            // A session that waits for an answer that never comes would stay behind.
            session?.let(::abandon)
        }
    }

    private fun start(file: File): Int {
        val installer = context.packageManager.packageInstaller
        val wanted = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(wanted)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Android adds its answer to this, so it has to be changeable.
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(RESULT).setPackage(context.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            abandon(id)
            throw e
        }
        return id
    }

    private fun abandon(id: Int) = try {
        context.packageManager.packageInstaller.abandonSession(id)
    } catch (e: SecurityException) {
        // It is finished already.
    }

    private companion object {
        const val RESULT = "tvremote.app.UPDATE_RESULT"
    }
}
