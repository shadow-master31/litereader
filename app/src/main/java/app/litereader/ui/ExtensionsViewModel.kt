package app.litereader.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.litereader.api.API_VERSION
import app.litereader.ext.ExtensionInstaller
import app.litereader.ext.ExtensionManager
import app.litereader.ext.ExtensionRepository
import app.litereader.ext.InstallEvents
import app.litereader.ext.InstallOutcome
import app.litereader.ext.InstalledExtension
import app.litereader.ext.RemoteExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Busy {
    data class Downloading(val done: Long, val total: Long) : Busy
    data object Installing : Busy
}

/** One line of the extensions screen: what the repository offers and/or what is installed. */
class ExtensionRow(val remote: RemoteExtension?, val installed: InstalledExtension?) {
    val packageName: String get() = remote?.packageName ?: installed!!.packageName
    val title: String get() = remote?.name ?: installed!!.title
    val formats: List<String> get() = remote?.formats ?: installed!!.formats.toList().sorted()
    val updateAvailable: Boolean
        get() = remote != null && installed != null && remote.versionCode > installed.versionCode
    val needsNewerApp: Boolean get() = remote != null && remote.apiVersion != API_VERSION
}

class ExtensionsViewModel(app: Application) : AndroidViewModel(app) {

    private val manager = ExtensionManager.get(app)
    private val repo = ExtensionRepository(app)
    private val installer = ExtensionInstaller(app)

    var remote by mutableStateOf<List<RemoteExtension>>(emptyList())
        private set
    var installed by mutableStateOf<List<InstalledExtension>>(manager.installed)
        private set
    var loading by mutableStateOf(false)
        private set
    var indexError by mutableStateOf<String?>(null)
        private set
    var indexUrl by mutableStateOf(repo.indexUrl)
        private set
    var canInstall by mutableStateOf(installer.canInstall())
        private set

    val busy = mutableStateMapOf<String, Busy>()
    val errors = mutableStateMapOf<String, String>()
    val notes = mutableStateListOf<String>()

    init {
        InstallEvents.listener = { outcome -> onInstallOutcome(outcome) }
        refreshInstalled()
        loadIndex()
    }

    val rows: List<ExtensionRow>
        get() {
            val byPkg = installed.associateBy { it.packageName }
            val out = ArrayList<ExtensionRow>()
            for (r in remote) out.add(ExtensionRow(r, byPkg[r.packageName]))
            val remotePkgs = remote.map { it.packageName }.toSet()
            for (i in installed) if (i.packageName !in remotePkgs) out.add(ExtensionRow(null, i))
            return out
        }

    fun refreshInstalled() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { manager.refresh() }
            installed = list
            canInstall = installer.canInstall()
        }
    }

    fun loadIndex() {
        loading = true
        indexError = null
        viewModelScope.launch {
            try {
                remote = withContext(Dispatchers.IO) { repo.fetchIndex() }
            } catch (e: Exception) {
                indexError = e.message ?: "Could not load the extension list."
            } finally {
                loading = false
            }
        }
    }

    fun changeSource(url: String?) {
        if (url == null || url.isBlank()) repo.resetIndexUrl() else repo.indexUrl = url
        indexUrl = repo.indexUrl
        remote = emptyList()
        loadIndex()
    }

    fun install(ext: RemoteExtension) {
        if (busy.containsKey(ext.packageName)) return
        errors.remove(ext.packageName)
        if (!installer.canInstall()) {
            canInstall = false
            errors[ext.packageName] = "Allow LiteReader to install apps first (see the banner above), then try again."
            return
        }
        busy[ext.packageName] = Busy.Downloading(0, ext.sizeBytes)
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    repo.download(ext) { done, total ->
                        // progress callbacks arrive on the IO thread; state writes are thread-safe
                        busy[ext.packageName] = Busy.Downloading(done, total)
                    }
                }
                busy[ext.packageName] = Busy.Installing
                withContext(Dispatchers.IO) { installer.install(file, ext.packageName) }
                // the result (or the system's confirmation dialog) arrives via InstallEvents
            } catch (e: Exception) {
                busy.remove(ext.packageName)
                errors[ext.packageName] = e.message ?: "Installation failed."
            }
        }
    }

    fun uninstall(pkg: String) = installer.uninstall(pkg)

    fun openInstallSettings() = installer.openInstallPermissionSettings()

    private fun onInstallOutcome(o: InstallOutcome) {
        busy.remove(o.packageName)
        when (o) {
            is InstallOutcome.Success -> {
                errors.remove(o.packageName)
                refreshInstalled()
            }
            is InstallOutcome.Failure -> errors[o.packageName] = o.message
        }
    }

    override fun onCleared() {
        InstallEvents.listener = null
    }
}
