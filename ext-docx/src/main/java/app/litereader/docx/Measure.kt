package app.litereader.docx

/*
 * Platform-neutral drawing vocabulary. The layout engine produces pages made of these
 * operations; an Android Canvas renderer (and a desktop preview tool) draw them.
 * Everything is in points (1/72 inch). Colors are 0xAARRGGBB.
 */

data class FontSpec(
    val family: String,
    val sizePt: Float,
    val bold: Boolean,
    val italic: Boolean,
)

class FontMetricsPt(val ascent: Float, val descent: Float, val leading: Float) {
    val height: Float get() = ascent + descent + leading
}

/** Supplied by the platform: how wide is this text, and how tall is a line of this font. */
interface TextMeasurer {
    fun width(text: String, font: FontSpec): Float
    fun metrics(font: FontSpec): FontMetricsPt
}

sealed interface DrawOp {
    fun shifted(dx: Float, dy: Float): DrawOp

    data class Text(
        val x: Float,
        val baseline: Float,
        val text: String,
        val font: FontSpec,
        val color: Int,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val highlight: Int? = null,
        /** Advance width as measured during layout, so renderers can draw decorations exactly. */
        val width: Float = 0f,
        /** extra advance after every character, in points */
        val letterSpacing: Float = 0f,
    ) : DrawOp {
        override fun shifted(dx: Float, dy: Float) = copy(x = x + dx, baseline = baseline + dy)
    }

    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float, val fill: Int) : DrawOp {
        override fun shifted(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)
    }

    data class Line(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val widthPt: Float, val color: Int,
    ) : DrawOp {
        override fun shifted(dx: Float, dy: Float) = copy(x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy)
    }

    /** [path] is the entry name inside the .docx zip, for example "word/media/image1.png". */
    data class Image(val x: Float, val y: Float, val w: Float, val h: Float, val path: String) : DrawOp {
        override fun shifted(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)
    }
}

class PageContent(val widthPt: Float, val heightPt: Float, val ops: List<DrawOp>)
