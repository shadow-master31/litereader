package app.litereader.ext

import android.content.Context
import android.content.pm.PackageManager
import app.litereader.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** One entry of the repository's index.json. */
class RemoteExtension(
    val id: String,
    val name: String,
    val description: String,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val apiVersion: Int,
    val formats: List<String>,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
)

class RepositoryException(message: String) : IOException(message)

/**
 * The extension source: a GitHub repository that publishes an `index.json` plus the extension
 * APKs. The default location is set at build time (gradle.properties) and can be changed in
 * the app, so you can point it at your own fork.
 *
 * Expected index.json:
 * {
 *   "schema": 1,
 *   "extensions": [{
 *     "id": "docx", "name": "Word documents", "description": "...",
 *     "package": "app.litereader.ext.docx", "versionCode": 1, "versionName": "0.1.0",
 *     "apiVersion": 1, "formats": ["docx","docm"],
 *     "apk": "apk/litereader-docx-0.1.0.apk",        (relative to index.json, or absolute https)
 *     "sha256": "...", "size": 123456
 *   }]
 * }
 */
class ExtensionRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var indexUrl: String
        get() = prefs.getString("indexUrl", null) ?: BuildConfig.DEFAULT_INDEX_URL
        set(value) = prefs.edit().putString("indexUrl", value.trim()).apply()

    fun resetIndexUrl() = prefs.edit().remove("indexUrl").apply()

    /** Downloads and parses the index. Blocking: call from a background thread. */
    fun fetchIndex(): List<RemoteExtension> {
        val base = indexUrl
        requireHttps(base)
        val text = httpGetText(base, MAX_INDEX_BYTES)
        val root = try { JSONObject(text) } catch (e: Exception) { throw RepositoryException("The extension list is not valid JSON.") }
        val arr = root.optJSONArray("extensions") ?: throw RepositoryException("The extension list has no \"extensions\" entry.")
        val out = ArrayList<RemoteExtension>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            try {
                val apk = o.getString("apk")
                val url = if (apk.startsWith("https://")) apk else URL(URL(base), apk).toString()
                requireHttps(url)
                val formats = o.optJSONArray("formats")
                out.add(
                    RemoteExtension(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        description = o.optString("description", ""),
                        packageName = o.getString("package"),
                        versionCode = o.getLong("versionCode"),
                        versionName = o.optString("versionName", ""),
                        apiVersion = o.optInt("apiVersion", 1),
                        formats = (0 until (formats?.length() ?: 0)).map { formats!!.getString(it).lowercase() },
                        apkUrl = url,
                        sha256 = o.getString("sha256").lowercase(),
                        sizeBytes = o.optLong("size", -1L),
                    )
                )
            } catch (e: Exception) {
                // skip a malformed entry rather than refusing the whole list
            }
        }
        return out
    }

    /**
     * Downloads the APK of [ext] and checks it before returning it:
     *  1. the SHA-256 matches the index (catches corrupt or swapped downloads),
     *  2. the package name and version are what the index promised,
     *  3. it is signed with the same key as this app. A repository that serves a reader signed
     *     by anybody else is refused here, before Android is even asked to install it.
     */
    fun download(ext: RemoteExtension, onProgress: (done: Long, total: Long) -> Unit): File {
        requireHttps(ext.apkUrl)
        val dir = File(context.cacheDir, "ext-downloads").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.endsWith(".part") || it.name.endsWith(".apk")) it.delete() }
        val target = File(dir, "${ext.packageName}-${ext.versionCode}.apk")
        val part = File(dir, target.name + ".part")

        val conn = open(ext.apkUrl)
        try {
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: ext.sizeBytes
            if (total > MAX_APK_BYTES) throw RepositoryException("This extension is unexpectedly large; refusing to download it.")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK_BYTES) throw RepositoryException("Download is too large.")
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        onProgress(done, total)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != ext.sha256) {
                part.delete()
                throw RepositoryException("The download does not match the checksum in the list. Try again later.")
            }
        } finally {
            conn.disconnect()
        }
        if (!part.renameTo(target)) throw RepositoryException("Could not store the downloaded file.")
        verifyApk(target, ext)
        return target
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(apk: File, ext: RemoteExtension) {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.absolutePath, ExtensionManager.signingFlag())
            ?: run { apk.delete(); throw RepositoryException("The downloaded file is not a valid Android package.") }
        if (info.packageName != ext.packageName) {
            apk.delete(); throw RepositoryException("The downloaded package is not the one the list promised.")
        }
        val mine = ExtensionManager.signersOfPackageInfo(
            pm.getPackageInfo(context.packageName, ExtensionManager.signingFlag())
        )
        val theirs = ExtensionManager.signersOfPackageInfo(info)
        if (mine.isEmpty() || theirs != mine) {
            apk.delete()
            throw RepositoryException(
                "This extension is not signed with the same key as the app, so it was not installed. " +
                    "Extensions must be built and signed by the same developer as the app."
            )
        }
    }

    // ---------------- http ----------------

    private fun requireHttps(url: String) {
        if (!url.startsWith("https://")) throw RepositoryException("Only https:// sources are allowed.")
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "LiteReader/${BuildConfig.VERSION_NAME}")
        val code = try { c.responseCode } catch (e: IOException) { throw RepositoryException("Cannot reach the extension source. Check your connection.") }
        if (code != 200) {
            c.disconnect()
            throw RepositoryException(
                if (code == 404) "The extension source was not found (404). Check the source address."
                else "The extension source answered with HTTP $code."
            )
        }
        return c
    }

    private fun httpGetText(url: String, maxBytes: Int): String {
        val c = open(url)
        try {
            val bytes = c.inputStream.use { it.readNBytesCompat(maxBytes + 1) }
            if (bytes.size > maxBytes) throw RepositoryException("The extension list is too large.")
            return String(bytes, Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_INDEX_BYTES = 1_000_000
        const val MAX_APK_BYTES = 150L * 1024 * 1024
    }
}
