package app.litereader.ext

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/** Outcome of an install, delivered by [InstallResultReceiver]. */
sealed interface InstallOutcome {
    val packageName: String
    class Success(override val packageName: String) : InstallOutcome
    class Failure(override val packageName: String, val message: String) : InstallOutcome
}

/** Hands install results from the receiver to whoever is listening (the extensions screen). */
object InstallEvents {
    @Volatile
    var listener: ((InstallOutcome) -> Unit)? = null
}

/**
 * Installs downloaded extension APKs with Android's PackageInstaller. Android itself shows
 * its normal "Do you want to install this?" confirmation, so nothing is installed silently.
 */
class ExtensionInstaller(private val context: Context) {

    fun canInstall(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Opens the system page where the user allows this app to install packages. */
    fun openInstallPermissionSettings() {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }

    /** Streams [apk] into an install session and commits it. The result arrives via [InstallEvents]. */
    fun install(apk: File, packageName: String) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("extension.apk", 0, apk.length()).use { out ->
                    input.copyTo(out, 64 * 1024)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
            // the system adds extras to this intent, so on Android 12+ it must be mutable
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, id, intent, flags)
            session.commit(pending.intentSender)
        }
    }

    /** Asks Android to remove an extension (the user confirms in a system dialog). */
    fun uninstall(packageName: String) {
        val i = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }

    companion object {
        const val EXTRA_PACKAGE = "app.litereader.extra.PACKAGE"
    }
}

/** Receives the PackageInstaller status: asks the user to confirm, or reports the result. */
class InstallResultReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra(ExtensionInstaller.EXTRA_PACKAGE) ?: return
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants the user to confirm: show its dialog
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirm)
                    } catch (e: Exception) {
                        InstallEvents.listener?.invoke(InstallOutcome.Failure(pkg, "Could not show the install dialog."))
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                InstallEvents.listener?.invoke(InstallOutcome.Success(pkg))
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                InstallEvents.listener?.invoke(InstallOutcome.Failure(pkg, "Installation was cancelled."))
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Installation failed (code $status)."
                InstallEvents.listener?.invoke(InstallOutcome.Failure(pkg, msg))
            }
        }
    }
}
