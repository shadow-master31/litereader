package app.litereader.api

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import java.io.File

/*
 * The contract between the LiteReader app and its reader extensions.
 *
 * An extension is a separate Android package (APK) that contains a reader for some document
 * types. The app finds installed extensions, checks that they are signed with the same key
 * as the app itself, loads their code and asks them for a [DocumentEngine].
 *
 * Extensions compile against this module with `compileOnly`, so the classes below always
 * come from the app. Changing anything here that an old extension relies on requires
 * bumping [API_VERSION].
 */

/** Bump when this API changes in a way old extensions cannot work with. */
const val API_VERSION = 1

/** Intent action every extension declares on a service in its manifest, so the app can find it. */
const val EXTENSION_ACTION = "app.litereader.EXTENSION"

/** <meta-data> names an extension declares inside <application> in its manifest. */
const val META_API = "litereader.api"            // Int: the API_VERSION it was built for
const val META_CLASS = "litereader.class"        // String: class implementing ReaderExtension
const val META_FORMATS = "litereader.formats"    // String: file extensions it is the reader for, "docx,docm"
const val META_FALLBACK = "litereader.fallback"  // String: file extensions it only handles if no better reader works
const val META_TITLE = "litereader.title"        // String: human readable name

/** Entry point of an extension. Needs a public no-argument constructor. */
interface ReaderExtension {
    fun createEngine(host: ExtensionHost): DocumentEngine
}

/** What the app hands to an extension. */
class ExtensionHost(
    /** The app's context (use for cache dirs, not for the extension's own resources). */
    val hostContext: Context,
    /** The extension's own assets (fonts and such). */
    val assets: AssetManager,
)

/**
 * Everything the UI needs from a document, with no rendering library leaking through.
 *
 * All calls on one [ReaderDocument] come from the same thread; the app guarantees that by
 * funnelling them through a single-thread dispatcher.
 */
interface ReaderDocument : AutoCloseable {
    val title: String?

    /** True for flowing text (EPUB, MOBI, FB2) where font size can change. */
    val isReflowable: Boolean

    val pageCount: Int

    /** Height / width for every page, used to reserve space before a page is drawn. */
    fun aspects(): FloatArray

    /** Draws one page so that it is [targetWidthPx] wide. */
    fun renderPage(index: Int, targetWidthPx: Int): Bitmap

    /** Re-flows a reflowable document. Page count and aspects change afterwards. */
    fun relayout(fontSizePt: Float)
}

sealed interface OpenResult {
    class Ok(val doc: ReaderDocument) : OpenResult
    data object NeedsPassword : OpenResult
    class Failed(val reason: String) : OpenResult
}

interface DocumentEngine {
    fun open(file: File, password: String?, fontSizePt: Float): OpenResult
}
