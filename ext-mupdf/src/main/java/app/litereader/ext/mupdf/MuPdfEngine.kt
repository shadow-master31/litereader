package app.litereader.ext.mupdf

import android.graphics.Bitmap
import app.litereader.api.DocumentEngine
import app.litereader.api.OpenResult
import app.litereader.api.ReaderDocument
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import java.io.File

/**
 * The only file that touches MuPDF. If a MuPDF version changes a method name,
 * this is the one place to fix.
 *
 * Opens PDF, XPS/OXPS, EPUB, MOBI, FB2, CBZ, SVG, HTML, plain text and common
 * image formats, and (as reflowed text, layout NOT preserved) DOCX/XLSX/PPTX.
 */
class MuPdfEngine : DocumentEngine {

    override fun open(file: File, password: String?, fontSizePt: Float): OpenResult {
        val doc: Document = try {
            Document.openDocument(file.absolutePath)
        } catch (e: Exception) {
            return OpenResult.Failed(e.message ?: "This file is damaged or its format is not supported.")
        }

        try {
            if (doc.needsPassword()) {
                if (password == null || !doc.authenticatePassword(password)) {
                    doc.destroy()
                    return OpenResult.NeedsPassword
                }
            }
            val wrapped = MuPdfDocument(doc, fontSizePt)
            if (wrapped.pageCount == 0) {
                wrapped.close()
                return OpenResult.Failed("The file opened but contains no pages.")
            }
            return OpenResult.Ok(wrapped)
        } catch (e: Exception) {
            doc.destroy()
            return OpenResult.Failed(e.message ?: "Could not read this file.")
        }
    }
}

private class MuPdfDocument(
    private val doc: Document,
    initialFontSizePt: Float,
) : ReaderDocument {

    override val isReflowable: Boolean = doc.isReflowable()

    override val title: String? = try {
        doc.getMetaData("info:Title")?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    private var aspectList = FloatArray(0)

    override val pageCount: Int get() = aspectList.size

    init {
        if (isReflowable) doc.layout(LAYOUT_W, LAYOUT_H, initialFontSizePt)
        rebuildAspects()
    }

    override fun aspects(): FloatArray = aspectList

    override fun relayout(fontSizePt: Float) {
        if (!isReflowable) return
        doc.layout(LAYOUT_W, LAYOUT_H, fontSizePt)
        rebuildAspects()
    }

    override fun renderPage(index: Int, targetWidthPx: Int): Bitmap {
        val page = doc.loadPage(index)
        try {
            val ctm = AndroidDrawDevice.fitPageWidth(page, targetWidthPx)
            return AndroidDrawDevice.drawPage(page, ctm)
        } finally {
            page.destroy()
        }
    }

    override fun close() {
        doc.destroy()
    }

    private fun rebuildAspects() {
        val n = doc.countPages()
        val result = FloatArray(n)
        var last = A4_ASPECT
        for (i in 0 until n) {
            result[i] = try {
                val page = doc.loadPage(i)
                try {
                    val b = page.bounds
                    val w = b.x1 - b.x0
                    val h = b.y1 - b.y0
                    if (w > 0f && h > 0f) h / w else last
                } finally {
                    page.destroy()
                }
            } catch (e: Exception) {
                last
            }
            last = result[i]
            // Reflowed documents have one page size; no need to load every page.
            if (isReflowable && i == 0) {
                result.fill(result[0])
                break
            }
        }
        aspectList = result
    }

    private companion object {
        const val LAYOUT_W = 400f
        const val LAYOUT_H = 600f
        const val A4_ASPECT = 1.414f
    }
}
