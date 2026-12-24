package app.litereader.ext

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import app.litereader.api.API_VERSION
import app.litereader.api.DocumentEngine
import app.litereader.api.EXTENSION_ACTION
import app.litereader.api.ExtensionHost
import app.litereader.api.META_API
import app.litereader.api.META_CLASS
import app.litereader.api.META_FALLBACK
import app.litereader.api.META_FORMATS
import app.litereader.api.META_TITLE
import app.litereader.api.OpenResult
import app.litereader.api.ReaderExtension
import dalvik.system.PathClassLoader
import java.io.File
import java.security.MessageDigest

enum class ExtensionStatus {
    OK,

    /** Signed with a different key than the app: never loaded, never installed. */
    WRONG_SIGNATURE,

    /** Built for another version of the extension API: update the extension (or the app). */
    API_MISMATCH,
}

class InstalledExtension(
    val packageName: String,
    val title: String,
    val versionCode: Long,
    val versionName: String,
    val formats: Set<String>,
    val fallbackFormats: Set<String>,
    val status: ExtensionStatus,
)

/**
 * Finds the reader extensions installed on the phone and turns them into [DocumentEngine]s.
 *
 * Trust rule: an extension is only ever loaded if it is signed with exactly the same
 * certificate(s) as this app. Anybody can build an APK that claims to be a reader; only the
 * holder of the app's signing key can build one that is accepted.
 */
class ExtensionManager private constructor(context: Context) {

    private val app = context.applicationContext
    private val pm: PackageManager = app.packageManager

    @Volatile
    var installed: List<InstalledExtension> = emptyList()
        private set

    private val engines = HashMap<String, DocumentEngine>()
    private val failed = HashSet<String>()

    init {
        refresh()
    }

    /** Looks at what is installed right now. Cheap; call after installs, removals and on resume. */
    @Suppress("DEPRECATION")
    fun refresh(): List<InstalledExtension> {
        val mine = signersOf(packageInfo(app.packageName))
        val packages = try {
            pm.queryIntentServices(Intent(EXTENSION_ACTION), 0)
                .mapNotNull { it.serviceInfo?.packageName }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
        val list = packages.mapNotNull { describe(it, mine) }.sortedBy { it.title.lowercase() }
        installed = list
        // forget cached engines of packages that are gone or were updated
        synchronized(engines) {
            val live = list.map { key(it) }.toSet()
            engines.keys.retainAll(live)
            failed.retainAll(live)
        }
        return list
    }

    /** Every file extension some usable installed reader can open, sorted. */
    fun supportedFormats(): List<String> =
        installed.filter { it.status == ExtensionStatus.OK }
            .flatMap { it.formats + it.fallbackFormats }.toSortedSet().toList()

    /** Extensions that can open [fileExtension] directly (not counting fallbacks). */
    fun readersFor(fileExtension: String): List<InstalledExtension> =
        installed.filter { it.status == ExtensionStatus.OK && fileExtension.lowercase() in it.formats }

    /**
     * An engine for the given file extension, or null if no usable reader is installed.
     * Specialised readers come first; fallbacks (for example MuPDF's text view of Word files)
     * are tried only if those fail. Loads extension code, so call it off the main thread.
     */
    fun engineFor(fileExtension: String): DocumentEngine? {
        val ext = fileExtension.lowercase()
        val usable = installed.filter { it.status == ExtensionStatus.OK }
        val first = usable.filter { ext in it.formats }
        val second = usable.filter { ext in it.fallbackFormats && it !in first }
        val list = (first + second).mapNotNull { load(it) }
        return when (list.size) {
            0 -> null
            1 -> list[0]
            else -> ChainEngine(list)
        }
    }

    // ---------------------------------------------------------------------------------

    private fun key(e: InstalledExtension) = "${e.packageName}:${e.versionCode}"

    @Suppress("DEPRECATION")
    private fun packageInfo(pkg: String): PackageInfo? = try {
        val flags = PackageManager.GET_META_DATA or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        pm.getPackageInfo(pkg, flags)
    } catch (e: Exception) {
        null
    }

    private fun describe(pkg: String, mine: Set<String>): InstalledExtension? {
        val pi = packageInfo(pkg) ?: return null
        val md = pi.applicationInfo?.metaData ?: return null
        fun set(name: String) = md.getString(name).orEmpty().split(',')
            .map { it.trim().lowercase().removePrefix(".") }.filter { it.isNotEmpty() }.toSet()

        val status = when {
            mine.isEmpty() || signersOf(pi) != mine -> ExtensionStatus.WRONG_SIGNATURE
            md.getInt(META_API, -1) != API_VERSION -> ExtensionStatus.API_MISMATCH
            else -> ExtensionStatus.OK
        }
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        return InstalledExtension(
            packageName = pkg,
            title = md.getString(META_TITLE) ?: pkg,
            versionCode = code,
            versionName = pi.versionName ?: "",
            formats = set(META_FORMATS),
            fallbackFormats = set(META_FALLBACK),
            status = status,
        )
    }

    private fun load(e: InstalledExtension): DocumentEngine? {
        val k = key(e)
        synchronized(engines) {
            engines[k]?.let { return it }
            if (k in failed) return null
        }
        val engine = try {
            val pi = packageInfo(e.packageName) ?: return null
            // re-check at load time: the package could have been replaced since the last scan
            if (signersOf(pi) != signersOf(packageInfo(app.packageName))) return null
            val ai = pi.applicationInfo ?: return null
            val className = ai.metaData?.getString(META_CLASS) ?: return null
            val full = if (className.startsWith(".")) e.packageName + className else className
            val loader = PathClassLoader(ai.sourceDir, ai.nativeLibraryDir, app.classLoader)
            val ext = loader.loadClass(full).getDeclaredConstructor().newInstance() as ReaderExtension
            val assets = pm.getResourcesForApplication(ai).assets
            ext.createEngine(ExtensionHost(app, assets))
        } catch (t: Throwable) {
            null
        }
        synchronized(engines) {
            if (engine != null) engines[k] = engine else failed.add(k)
        }
        return engine
    }

    /** SHA-256 of every signing certificate of the package (empty if unknown). */
    @Suppress("DEPRECATION")
    private fun signersOf(pi: PackageInfo?): Set<String> = signersOfPackageInfo(pi)

    companion object {
        @Volatile
        private var instance: ExtensionManager? = null

        fun get(context: Context): ExtensionManager =
            instance ?: synchronized(this) {
                instance ?: ExtensionManager(context).also { instance = it }
            }

        /** Used by the manager and by the installer's pre-install check of a downloaded APK. */
        @Suppress("DEPRECATION")
        fun signersOfPackageInfo(pi: PackageInfo?): Set<String> {
            if (pi == null) return emptySet()
            val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
                pi.signingInfo?.apkContentsSigners
            } else {
                pi.signatures
            }
            if (sigs == null) return emptySet()
            return sigs.map { s ->
                MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.toSet()
        }

        fun signingFlag(): Int =
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    }
}

/** Tries each engine in turn; the first one that opens the file wins. */
class ChainEngine(private val engines: List<DocumentEngine>) : DocumentEngine {
    override fun open(file: File, password: String?, fontSizePt: Float): OpenResult {
        var last: OpenResult = OpenResult.Failed("No reader could open this file.")
        for (e in engines) {
            val r = try {
                e.open(file, password, fontSizePt)
            } catch (t: Throwable) {
                OpenResult.Failed(t.message ?: "A reader crashed while opening this file.")
            }
            when (r) {
                is OpenResult.Ok, OpenResult.NeedsPassword -> return r
                is OpenResult.Failed -> last = r
            }
        }
        return last
    }
}
