package app.litereader.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.litereader.data.DocumentStore
import app.litereader.data.RecentItem
import app.litereader.data.RecentsRepository
import app.litereader.api.OpenResult
import app.litereader.api.ReaderDocument
import app.litereader.ext.ExtensionManager
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

sealed interface UiState {
    data object Home : UiState
    data class Loading(val name: String?) : UiState
    data class Password(val uri: Uri, val wrong: Boolean) : UiState
    data class Error(val message: String) : UiState
    /** No installed reader can open this kind of file. */
    data class NeedsReader(val extension: String) : UiState
    class Reader(
        val name: String,
        val pageCount: Int,
        val aspects: FloatArray,
        val reflowable: Boolean,
        val startPage: Int,
        /** Bumps whenever the page set changes (open, re-flow) so the UI starts fresh. */
        val version: Int,
    ) : UiState
}

class ReaderViewModel(app: Application) : AndroidViewModel(app) {

    private val store = DocumentStore(app)
    private val recentsRepo = RecentsRepository(app)
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val extensions = ExtensionManager.get(app)

    /** File extensions the installed readers can open; shown on the home screen. */
    var readerFormats by mutableStateOf(extensions.supportedFormats())
        private set

    fun refreshReaders() {
        extensions.refresh()
        readerFormats = extensions.supportedFormats()
    }

    // MuPDF documents are not thread-safe: every engine call runs on this one thread.
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "reader-engine", 8L * 1024 * 1024)
    }
    private val engineDispatcher = executor.asCoroutineDispatcher()

    var state by mutableStateOf<UiState>(UiState.Home)
        private set

    val recents = mutableStateListOf<RecentItem>()

    var fontSize by mutableStateOf(prefs.getFloat("font", DEFAULT_FONT))
        private set

    var invert by mutableStateOf(prefs.getBoolean("invert", false))
        private set

    // Only touched on the engine thread.
    private var doc: ReaderDocument? = null
    private var version = 0

    private var currentUri: String? = null

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 6).toInt().coerceAtLeast(8 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    init {
        refreshRecents()
    }

    fun open(uri: Uri, password: String? = null, fromRecents: Boolean = false, nameHint: String? = null) {
        state = UiState.Loading(nameHint)
        viewModelScope.launch {
            val outcome = withContext(engineDispatcher) {
                openBlocking(uri, password, fromRecents, nameHint)
            }
            state = outcome
            refreshRecents()
        }
    }

    fun openRecent(item: RecentItem) =
        open(Uri.parse(item.uri), fromRecents = true, nameHint = item.name)

    private fun openBlocking(uri: Uri, password: String?, fromRecents: Boolean, nameHint: String?): UiState {
        return try {
            releaseBlocking()
            val local = store.materialize(uri, nameHint, preferCache = fromRecents)
            val fileExt = local.file.extension.lowercase()
            extensions.refresh() // pick up readers installed since the last file
            readerFormats = extensions.supportedFormats()
            val engine = extensions.engineFor(fileExt) ?: return UiState.NeedsReader(fileExt)
            when (val result = engine.open(local.file, password, fontSize)) {
                is OpenResult.Ok -> {
                    doc = result.doc
                    version++
                    cache.evictAll()
                    val key = uri.toString()
                    currentUri = key
                    val start = recentsRepo.pageFor(key).coerceIn(0, result.doc.pageCount - 1)
                    recentsRepo.touch(key, local.displayName, start)
                    UiState.Reader(
                        name = local.displayName,
                        pageCount = result.doc.pageCount,
                        aspects = result.doc.aspects(),
                        reflowable = result.doc.isReflowable,
                        startPage = start,
                        version = version,
                    )
                }
                OpenResult.NeedsPassword -> UiState.Password(uri, wrong = password != null)
                is OpenResult.Failed -> UiState.Error(result.reason)
            }
        } catch (e: SecurityException) {
            UiState.Error("Access to this file was lost. Open it again with the file picker.")
        } catch (e: UnsatisfiedLinkError) {
            UiState.Error("The rendering library does not support this device's CPU.")
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            UiState.Error("This file is too large for the memory available.")
        } catch (e: Exception) {
            UiState.Error(e.message ?: "Could not open this file.")
        }
    }

    fun close() {
        state = UiState.Home
        viewModelScope.launch(engineDispatcher) {
            releaseBlocking()
            cache.evictAll()
        }
        refreshRecents()
    }

    private fun releaseBlocking() {
        try {
            doc?.close()
        } catch (e: Exception) {
            // Nothing useful to do if closing fails.
        }
        doc = null
    }

    /** Returns a bitmap for one page, from cache when possible. Null if cancelled or stale. */
    suspend fun renderPage(index: Int, widthPx: Int, forVersion: Int): Bitmap? {
        val key = "$forVersion:$index:$widthPx"
        cache.get(key)?.let { return it }
        return withContext(engineDispatcher) {
            cache.get(key) ?: run {
                val d = doc
                if (d == null || forVersion != version || index !in 0 until d.pageCount) {
                    null
                } else {
                    try {
                        d.renderPage(index, widthPx).also { cache.put(key, it) }
                    } catch (e: OutOfMemoryError) {
                        cache.evictAll()
                        null
                    } catch (e: Exception) {
                        null
                    }
                }
            }
        }
    }

    /** Re-flows text documents with a new font size, keeping roughly the same place. */
    fun changeFont(delta: Float, progress: Float) {
        val current = state as? UiState.Reader ?: return
        if (!current.reflowable) return
        val newSize = (fontSize + delta).coerceIn(MIN_FONT, MAX_FONT)
        if (newSize == fontSize) return

        viewModelScope.launch {
            val next = withContext(engineDispatcher) {
                val d = doc ?: return@withContext null
                d.relayout(newSize)
                version++
                cache.evictAll()
                UiState.Reader(
                    name = current.name,
                    pageCount = d.pageCount,
                    aspects = d.aspects(),
                    reflowable = true,
                    startPage = (progress * d.pageCount).toInt().coerceIn(0, d.pageCount - 1),
                    version = version,
                )
            }
            if (next != null) {
                fontSize = newSize
                prefs.edit().putFloat("font", newSize).apply()
                state = next
            }
        }
    }

    fun toggleInvert() {
        invert = !invert
        prefs.edit().putBoolean("invert", invert).apply()
    }

    fun savePage(page: Int) {
        val key = currentUri ?: return
        recentsRepo.updatePage(key, page)
    }

    fun removeRecent(item: RecentItem) {
        recentsRepo.remove(item.uri)
        refreshRecents()
    }

    private fun refreshRecents() {
        val fresh = recentsRepo.load()
        recents.clear()
        recents.addAll(fresh)
    }

    override fun onCleared() {
        executor.execute { releaseBlocking() }
        executor.shutdown()
    }

    private companion object {
        const val DEFAULT_FONT = 12f
        const val MIN_FONT = 8f
        const val MAX_FONT = 28f
    }
}
