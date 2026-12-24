package app.litereader.ext.docx

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import app.litereader.api.DocumentEngine
import app.litereader.api.OpenResult
import app.litereader.api.ReaderDocument
import app.litereader.docx.DocxDocument
import app.litereader.docx.DocxParseException
import app.litereader.docx.DocxParser
import app.litereader.docx.DrawOp
import app.litereader.docx.FontMap
import app.litereader.docx.FontMetricsPt
import app.litereader.docx.FontSpec
import app.litereader.docx.PageContent
import app.litereader.docx.TextMeasurer
import app.litereader.docx.layoutDocx
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Native Word renderer: parses the .docx, lays it out with Word-compatible fonts and draws
 * each page straight onto a Canvas. No WebView and no conversion to another format.
 *
 * Anything it cannot handle returns [OpenResult.Failed]; the app then tries the next reader
 * installed for this file type (for example MuPDF's text-only view of Word files).
 */
class DocxEngine(private val assets: AssetManager) : DocumentEngine {

    override fun open(file: File, password: String?, fontSizePt: Float): OpenResult {
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            // Not a zip: an old .doc, or a password-protected file (those are not zips).
            return OpenResult.Failed("Not a standard .docx file.")
        }
        return try {
            val measurer = AndroidMeasurer(assets)
            val doc = DocxParser.parse(zip)
            val pages = layoutDocx(doc, measurer)
            OpenResult.Ok(DocxReaderDocument(zip, doc, pages, measurer))
        } catch (e: DocxParseException) {
            zip.close()
            OpenResult.Failed(e.message ?: "Unsupported Word file.")
        } catch (e: OutOfMemoryError) {
            zip.close()
            OpenResult.Failed("Not enough memory to lay out this document.")
        } catch (e: Exception) {
            zip.close()
            OpenResult.Failed(e.message ?: "Could not read this Word file.")
        }
    }
}

/** Measures text with android.graphics.Paint, using the bundled metric-compatible fonts. */
class AndroidMeasurer(private val assets: AssetManager) : TextMeasurer {
    private val typefaces = HashMap<String, Typeface>()
    private val paints = HashMap<FontSpec, Paint>()

    private fun typefaceFor(spec: FontSpec): Typeface {
        val name = FontMap.fileName(spec.family, spec.bold, spec.italic)
        return typefaces.getOrPut(name) {
            try {
                Typeface.createFromAsset(assets, "fonts/$name")
            } catch (e: Exception) {
                // Font pack missing: use the system font of the nearest kind.
                val style = when {
                    spec.bold && spec.italic -> Typeface.BOLD_ITALIC
                    spec.bold -> Typeface.BOLD
                    spec.italic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                val generic = when (FontMap.key(spec.family)) {
                    "times", "cambria" -> "serif"
                    "courier" -> "monospace"
                    else -> "sans-serif"
                }
                Typeface.create(generic, style)
            }
        }
    }

    fun paint(spec: FontSpec): Paint = paints.getOrPut(spec) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = typefaceFor(spec)
            // Sizes are in points because the page canvas is scaled to points; linear text keeps
            // glyph advances proportional, so measuring and drawing agree at every zoom.
            textSize = spec.sizePt
            isLinearText = true
        }
    }

    override fun width(text: String, font: FontSpec): Float = paint(font).measureText(text)

    override fun metrics(font: FontSpec): FontMetricsPt {
        val fm = paint(font).fontMetrics
        return FontMetricsPt(-fm.ascent, fm.descent, fm.leading)
    }
}

private class DocxReaderDocument(
    private val zip: ZipFile,
    private val doc: DocxDocument,
    private val pages: List<PageContent>,
    private val measurer: AndroidMeasurer,
) : ReaderDocument {

    override val title: String? get() = doc.title
    override val isReflowable: Boolean get() = false
    override val pageCount: Int get() = pages.size

    private val aspectList = FloatArray(pages.size) { pages[it].heightPt / pages[it].widthPt }
    override fun aspects(): FloatArray = aspectList

    override fun relayout(fontSizePt: Float) {
        // fixed-layout: page geometry comes from the file
    }

    private val fill = Paint().apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()

    private val imageCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val brokenImages = HashSet<String>()

    override fun renderPage(index: Int, targetWidthPx: Int): Bitmap {
        val page = pages[index]
        val scale = targetWidthPx / page.widthPt
        val h = max(1, (page.heightPt * scale).roundToInt())
        val bmp = Bitmap.createBitmap(targetWidthPx, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        canvas.scale(scale, scale)

        for (op in page.ops) {
            when (op) {
                is DrawOp.Rect -> {
                    fill.color = op.fill
                    canvas.drawRect(op.x, op.y, op.x + op.w, op.y + op.h, fill)
                }
                is DrawOp.Line -> {
                    stroke.color = op.color
                    stroke.strokeWidth = op.widthPt
                    canvas.drawLine(op.x1, op.y1, op.x2, op.y2, stroke)
                }
                is DrawOp.Text -> {
                    val p = measurer.paint(op.font)
                    p.color = op.color
                    // Paint letter spacing is in em
                    p.letterSpacing = if (op.letterSpacing != 0f) op.letterSpacing / op.font.sizePt else 0f
                    canvas.drawText(op.text, op.x, op.baseline, p)
                }
                is DrawOp.Image -> drawImage(canvas, op, scale)
            }
        }
        return bmp
    }

    private fun drawImage(canvas: Canvas, op: DrawOp.Image, scale: Float) {
        val wantPx = max(1, (op.w * scale).roundToInt())
        val key = "${op.path}@${Integer.highestOneBit(wantPx)}"
        var bmp = imageCache.get(key)
        if (bmp == null && op.path !in brokenImages) {
            bmp = decodeImage(op.path, wantPx)
            if (bmp != null) imageCache.put(key, bmp) else brokenImages.add(op.path)
        }
        dst.set(op.x, op.y, op.x + op.w, op.y + op.h)
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
        } else {
            // formats Android cannot decode (EMF/WMF): show a quiet placeholder box
            fill.color = 0xFFEEEEEE.toInt()
            canvas.drawRect(dst, fill)
        }
    }

    private fun decodeImage(path: String, wantPx: Int): Bitmap? {
        val entry = zip.getEntry(path) ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= wantPx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            imageCache.evictAll()
            null
        }
    }

    override fun close() {
        imageCache.evictAll()
        try { zip.close() } catch (e: Exception) { }
    }
}
