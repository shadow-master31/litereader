package app.litereader.docx

/*
 * Formatting properties exactly as they appear in the file: every field is nullable,
 * "null" means "not specified here, inherit". Styles are merged with [over].
 */

class Border(val widthPt: Float, val color: Int, val spacePt: Float) {
    val visible: Boolean get() = widthPt > 0f
}

class Borders(
    val top: Border? = null,
    val bottom: Border? = null,
    val left: Border? = null,
    val right: Border? = null,
    val insideH: Border? = null,
    val insideV: Border? = null,
) {
    fun over(o: Borders?): Borders = if (o == null) this else Borders(
        o.top ?: top, o.bottom ?: bottom, o.left ?: left, o.right ?: right,
        o.insideH ?: insideH, o.insideV ?: insideV,
    )

    companion object {
        val NONE = Borders()
    }
}

class TabStop(val posPt: Float, val kind: String, val leader: String)

data class RProps(
    val font: String? = null,
    val size: Float? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strike: Boolean? = null,
    val color: Int? = null,
    val highlight: Int? = null,
    /** 1 superscript, -1 subscript, 0 baseline */
    val vertAlign: Int? = null,
    val caps: Boolean? = null,
    val smallCaps: Boolean? = null,
    val vanish: Boolean? = null,
    /** extra space after every character, in points (w:spacing in a run) */
    val spacing: Float? = null,
) {
    /** This with every field set in [o] replaced. */
    fun over(o: RProps?): RProps = if (o == null) this else RProps(
        o.font ?: font, o.size ?: size, o.bold ?: bold, o.italic ?: italic,
        o.underline ?: underline, o.strike ?: strike, o.color ?: color, o.highlight ?: highlight,
        o.vertAlign ?: vertAlign, o.caps ?: caps, o.smallCaps ?: smallCaps, o.vanish ?: vanish,
        o.spacing ?: spacing,
    )
}

data class PProps(
    val styleId: String? = null,
    val align: String? = null,
    val indLeft: Float? = null,
    val indRight: Float? = null,
    /** Positive = first-line indent, negative = hanging indent. */
    val first: Float? = null,
    val before: Float? = null,
    val after: Float? = null,
    val line: Float? = null,
    val lineRule: String? = null,
    val contextual: Boolean? = null,
    val keepNext: Boolean? = null,
    val keepLines: Boolean? = null,
    val pageBreakBefore: Boolean? = null,
    val widowControl: Boolean? = null,
    val tabs: List<TabStop>? = null,
    val shade: Int? = null,
    val borders: Borders? = null,
    val numId: Int? = null,
    val ilvl: Int? = null,
) {
    fun over(o: PProps?): PProps = if (o == null) this else PProps(
        styleId = o.styleId ?: styleId,
        align = o.align ?: align,
        indLeft = o.indLeft ?: indLeft,
        indRight = o.indRight ?: indRight,
        first = o.first ?: first,
        before = o.before ?: before,
        after = o.after ?: after,
        line = o.line ?: line,
        lineRule = o.lineRule ?: lineRule,
        contextual = o.contextual ?: contextual,
        keepNext = o.keepNext ?: keepNext,
        keepLines = o.keepLines ?: keepLines,
        pageBreakBefore = o.pageBreakBefore ?: pageBreakBefore,
        widowControl = o.widowControl ?: widowControl,
        tabs = mergeTabs(tabs, o.tabs),
        shade = o.shade ?: shade,
        borders = if (borders == null) o.borders else borders.over(o.borders),
        numId = o.numId ?: numId,
        ilvl = o.ilvl ?: ilvl,
    )

    private fun mergeTabs(a: List<TabStop>?, b: List<TabStop>?): List<TabStop>? {
        if (b == null) return a
        val out = ArrayList<TabStop>(a ?: emptyList())
        for (t in b) {
            out.removeAll { kotlin.math.abs(it.posPt - t.posPt) < 0.5f }
            if (t.kind != "clear") out.add(t)
        }
        return out
    }

    fun resolve(): PP = PP(
        align = align ?: "left",
        indLeft = indLeft ?: 0f,
        indRight = indRight ?: 0f,
        first = first ?: 0f,
        before = before ?: 0f,
        after = after ?: 0f,
        lineRule = lineRule ?: "auto",
        lineValue = line ?: 1f,
        contextual = contextual ?: false,
        keepNext = keepNext ?: false,
        keepLines = keepLines ?: false,
        pageBreakBefore = pageBreakBefore ?: false,
        widowControl = widowControl ?: true,
        tabs = (tabs ?: emptyList()).sortedBy { it.posPt },
        shade = shade,
        borders = borders ?: Borders.NONE,
    )
}

/** Paragraph properties with every default filled in. */
class PP(
    val align: String,
    val indLeft: Float,
    val indRight: Float,
    val first: Float,
    val before: Float,
    val after: Float,
    /** "auto": [lineValue] is a multiplier (1.0 = single). "exact"/"atLeast": [lineValue] is points. */
    val lineRule: String,
    val lineValue: Float,
    val contextual: Boolean,
    val keepNext: Boolean,
    val keepLines: Boolean,
    val pageBreakBefore: Boolean,
    val widowControl: Boolean,
    val tabs: List<TabStop>,
    val shade: Int?,
    val borders: Borders,
)
