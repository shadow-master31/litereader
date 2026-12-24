package app.litereader.docx.preview

import app.litereader.docx.*
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.Line2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/**
 * Desktop preview of the DOCX engine: renders every page of a .docx to PNG using Java2D.
 * Not part of the Android build. See tools/preview/run.sh.
 *
 * usage: Preview <file.docx> <outPrefix> [pixelsPerPoint] [fontDir]
 * fontDir defaults to ext-docx/src/main/assets/fonts (run from the project root).
 */
class AwtMeasurer(private val fontDir: String) : TextMeasurer {
    private val frc = FontRenderContext(null, true, true)
    private val files = HashMap<String, Font>()
    private val derived = HashMap<FontSpec, Font>()

    fun awt(spec: FontSpec): Font = derived.getOrPut(spec) {
        val name = FontMap.fileName(spec.family, spec.bold, spec.italic)
        val base = files.getOrPut(name) {
            val f = File(fontDir, name)
            if (f.exists()) Font.createFont(Font.TRUETYPE_FONT, f) else Font("Serif", Font.PLAIN, 12)
        }
        base.deriveFont(spec.sizePt)
    }

    override fun width(text: String, font: FontSpec): Float =
        awt(font).getStringBounds(text, frc).width.toFloat()

    override fun metrics(font: FontSpec): FontMetricsPt {
        val lm = awt(font).getLineMetrics("Hxg", frc)
        return FontMetricsPt(lm.ascent, lm.descent, lm.leading)
    }

    val context get() = frc
}

fun main(args: Array<String>) {
    val file = args[0]
    val prefix = args[1]
    val scale = args.getOrNull(2)?.toFloat() ?: 1.5f
    val measurer = AwtMeasurer(args.getOrNull(3) ?: "ext-docx/src/main/assets/fonts")
    val zip = ZipFile(file)
    val t0 = System.nanoTime()
    val doc = DocxParser.parse(zip)
    val t1 = System.nanoTime()
    val pages = layoutDocx(doc, measurer)
    val t2 = System.nanoTime()
    println("parsed in ${(t1 - t0) / 1_000_000} ms, laid out ${pages.size} pages in ${(t2 - t1) / 1_000_000} ms")

    if (System.getenv("DUMP") != null) {
        // one line per word: page, x, baseline, family, size, word
        File("$prefix.ops.txt").printWriter().use { w ->
            for ((pi, page) in pages.withIndex()) for (op in page.ops) if (op is DrawOp.Text) {
                var i = 0
                val t = op.text
                while (i < t.length) {
                    while (i < t.length && t[i] == ' ') i++
                    var j = i
                    while (j < t.length && t[j] != ' ') j++
                    if (j > i) {
                        val x = op.x + measurer.width(t.substring(0, i), op.font) + op.letterSpacing * i
                        w.println("${pi + 1}\t$x\t${op.baseline}\t${op.font.family}\t${op.font.sizePt}\t${t.substring(i, j)}")
                    }
                    i = j
                }
            }
        }
    }
    val images = HashMap<String, BufferedImage?>()
    for ((pi, page) in pages.withIndex()) {
        val img = BufferedImage((page.widthPt * scale).toInt(), (page.heightPt * scale).toInt(), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.color = Color.WHITE
        g.fillRect(0, 0, img.width, img.height)
        g.scale(scale.toDouble(), scale.toDouble())
        for (op in page.ops) {
            when (op) {
                is DrawOp.Rect -> { g.color = Color(op.fill, true); g.fill(Rectangle2D.Float(op.x, op.y, op.w, op.h)) }
                is DrawOp.Line -> {
                    g.color = Color(op.color, true)
                    g.stroke = java.awt.BasicStroke(op.widthPt)
                    g.draw(Line2D.Float(op.x1, op.y1, op.x2, op.y2))
                }
                is DrawOp.Text -> {
                    g.color = Color(op.color, true)
                    val f = measurer.awt(op.font).let { base ->
                        if (op.letterSpacing != 0f) base.deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to op.letterSpacing / op.font.sizePt)) else base
                    }
                    g.drawGlyphVector(f.createGlyphVector(measurer.context, op.text), op.x, op.baseline)
                }
                is DrawOp.Image -> {
                    val bi = images.getOrPut(op.path) {
                        zip.getEntry(op.path)?.let { e -> zip.getInputStream(e).use { ImageIO.read(it) } }
                    }
                    if (bi != null) g.drawImage(bi, op.x.toInt(), op.y.toInt(), op.w.toInt(), op.h.toInt(), null)
                }
            }
        }
        g.dispose()
        ImageIO.write(img, "png", File("$prefix-${pi + 1}.png"))
    }
}
