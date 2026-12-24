package app.litereader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class LocalDoc(val file: File, val displayName: String)

/**
 * Copies a document the system hands us (a content:// Uri) into the app cache so the
 * rendering engine can open it by path. The copy is streamed, so memory use stays flat
 * whatever the file size. Copies are reused and the cache is trimmed to [MAX_CACHE_BYTES].
 */
class DocumentStore(private val context: Context) {

    private val dir = File(context.cacheDir, "docs").apply { mkdirs() }

    fun materialize(uri: Uri, nameHint: String? = null, preferCache: Boolean = false): LocalDoc {
        val hash = sha1(uri.toString()).take(16)

        if (preferCache) {
            val hit = dir.listFiles()?.firstOrNull { it.name.startsWith("${hash}_") && it.length() > 0 }
            if (hit != null) {
                hit.setLastModified(System.currentTimeMillis())
                return LocalDoc(hit, nameHint ?: hit.name)
            }
        }

        val (queriedName, size) = query(uri)
        val display = queriedName ?: nameHint ?: uri.lastPathSegment ?: "document"
        val ext = extensionOf(display) ?: extensionFromMime(uri) ?: "bin"
        val target = File(dir, "${hash}_${size}.$ext")

        if (size < 0 || !target.exists() || target.length() == 0L) {
            val tmp = File(dir, "${target.name}.part")
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open this file any more. Pick it again.")
            stream.use { input -> tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) } }
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Could not store a working copy of the file.")
        }
        target.setLastModified(System.currentTimeMillis())
        trim(keep = target)
        return LocalDoc(target, display)
    }

    private fun query(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val s = c.getColumnIndex(OpenableColumns.SIZE)
                        if (n >= 0) name = c.getString(n)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    }
                }
        } catch (e: Exception) {
            // Some providers refuse the query; fall back to hints.
        }
        return name to size
    }

    private fun extensionOf(name: String): String? =
        name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 6 }

    private fun extensionFromMime(uri: Uri): String? {
        val mime = context.contentResolver.getType(uri) ?: return null
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    }

    private fun trim(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES) break
            if (f == keep) continue
            total -= f.length()
            f.delete()
        }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CACHE_BYTES = 256L * 1024 * 1024
    }
}
