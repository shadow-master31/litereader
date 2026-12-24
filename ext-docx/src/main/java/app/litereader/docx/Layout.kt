package app.litereader.docx

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a [DocxDocument] into pages of [DrawOp]s. Knows nothing about Android: text
 * measurement comes from a [TextMeasurer], output is plain data.
 *
 * Supported: paragraph spacing/indents/alignment (incl. justify), line spacing rules,
 * tabs with leaders, lists, character formatting, inline images, tables (spans, vertical
 * merge, borders, shading, repeated header rows), page breaks, keep-with-next,
 * widow/orphan control, multiple sections.
 * Not supported yet: headers/footers, footnotes, floating-image wrapping, columns,
 * text boxes, fields, right-to-left text.
 */
fun layoutDocx(doc: DocxDocument, measurer: TextMeasurer): List<PageContent> =
    Layouter(doc, measurer).run()

// ---------------------------------------------------------------------------------------
// atoms: the unbreakable pieces a paragraph is made of
// ---------------------------------------------------------------------------------------

private data class Style(
    val font: FontSpec,
    val color: Int,
    val underline: Boolean,
    val strike: Boolean,
    val highlight: Int?,
    /** vertical shift of the baseline in points, negative = up */
    val shift: Float,
    val spacing: Float = 0f,
)

private class Frag(val text: String, val style: Style)

private sealed interface Atom
private class WordAtom(val frags: List<Frag>, val widths: FloatArray) : Atom {
    val width: Float = widths.sum()
}
private class SpaceAtom(val style: Style, val width: Float) : Atom
private class TabAtom(val style: Style) : Atom
private class BreakAtom(val kind: String) : Atom
private class ImgAtom(val path: String, val w: Float, val h: Float) : Atom

private class Piece(
    val x: Float,
    val text: String,
    val style: Style?,
    val w: Float,
    val isSpace: Boolean,
    val img: ImgAtom? = null,
    val imgW: Float = 0f,
    val imgH: Float = 0f,
)

// ---------------------------------------------------------------------------------------
// results of laying out blocks
// ---------------------------------------------------------------------------------------

private class LineOut(val height: Float, val ops: List<DrawOp>, val pageBreakAfter: Boolean)

private class ParaLayout(val para: Para, val lines: List<LineOut>, val width: Float) {
    val pp: PP get() = para.p
    val totalHeight: Float get() = lines.sumOf { it.height.toDouble() }.toFloat()
}

private class TableUnit(val height: Float, val ops: List<DrawOp>, val isHeader: Boolean)

private class TableLayout(val units: List<TableUnit>) {
    val totalHeight: Float get() = units.sumOf { it.height.toDouble() }.toFloat()
}

/** A stack of blocks laid out without pagination (table cell contents). */
private class Flow(val height: Float, val ops: List<DrawOp>)

private const val DEFAULT_FONT = "Times New Roman"
private const val DEFAULT_SIZE = 10f
private const val BLACK = 0xFF000000.toInt()

private class Layouter(private val doc: DocxDocument, private val m: TextMeasurer) {

    /** Text substituted for PAGE / NUMPAGES fields (headers and footers set these per page). */
    private var fieldPage = "1"
    private var fieldTotal = "1"

    private val metricsCache = HashMap<FontSpec, FontMetricsPt>()
    private fun metrics(f: FontSpec): FontMetricsPt = metricsCache.getOrPut(f) { m.metrics(f) }

    // ---------------- styles / atoms ----------------

    private fun styleOf(r: RProps): Style {
        val base = r.size ?: DEFAULT_SIZE
        val vert = r.vertAlign ?: 0
        val size = if (vert != 0) base * 0.65f else base
        val font = FontSpec(r.font ?: DEFAULT_FONT, size, r.bold == true, r.italic == true)
        val shift = when (vert) {
            1 -> -base * 0.33f
            -1 -> base * 0.14f
            else -> 0f
        }
        return Style(font, r.color ?: BLACK, r.underline == true, r.strike == true, r.highlight?.takeIf { it != 0 }, shift, r.spacing ?: 0f)
    }

    private fun textWidth(text: String, st: Style): Float =
        m.width(text, st.font) + st.spacing * text.length

    private fun isCjk(c: Char): Boolean {
        val x = c.code
        return x in 0x2E80..0x9FFF || x in 0xAC00..0xD7AF || x in 0xF900..0xFAFF || x in 0xFF00..0xFFEF
    }

    private fun makeWord(frags: List<Frag>): WordAtom =
        WordAtom(frags, FloatArray(frags.size) { textWidth(frags[it].text, frags[it].style) })

    private fun buildAtoms(p: Para): MutableList<Atom> {
        val atoms = ArrayList<Atom>()
        val word = ArrayList<Frag>()
        fun flush() {
            if (word.isNotEmpty()) {
                atoms.add(makeWord(ArrayList(word)))
                word.clear()
            }
        }

        fun addText(raw: String, r: RProps) {
            val st = styleOf(r)
            val text = if (r.caps == true || r.smallCaps == true) raw.uppercase() else raw
            val seg = StringBuilder()
            fun endSeg() {
                if (seg.isNotEmpty()) {
                    word.add(Frag(seg.toString(), st))
                    seg.setLength(0)
                }
            }
            for (ch in text) {
                when {
                    ch == ' ' -> {
                        endSeg(); flush()
                        atoms.add(SpaceAtom(st, textWidth(" ", st)))
                    }
                    ch == '\n' || ch == '\r' -> {
                        endSeg(); flush()
                        atoms.add(BreakAtom("line"))
                    }
                    ch == '\t' -> {
                        endSeg(); flush()
                        atoms.add(TabAtom(st))
                    }
                    isCjk(ch) -> {
                        endSeg(); flush()
                        word.add(Frag(ch.toString(), st))
                        flush()
                    }
                    else -> seg.append(ch)
                }
            }
            endSeg()
        }

        p.label?.let { lbl ->
            if (lbl.text.isNotEmpty()) {
                addText(lbl.text, lbl.r)
                flush()
                val st = styleOf(lbl.r)
                when (lbl.suffix) {
                    "tab" -> atoms.add(TabAtom(st))
                    "space" -> atoms.add(SpaceAtom(st, textWidth(" ", st)))
                }
            }
        }
        for (inl in p.inlines) {
            when (inl) {
                is TextRun -> addText(inl.text, inl.r)
                is TabRun -> { flush(); atoms.add(TabAtom(styleOf(inl.r))) }
                is BreakRun -> { flush(); atoms.add(BreakAtom(inl.kind)) }
                is ImageRun -> { flush(); atoms.add(ImgAtom(inl.path, inl.widthPt, inl.heightPt)) }
                is FieldRun -> addText(if (inl.kind == "page") fieldPage else fieldTotal, inl.r)
            }
        }
        flush()
        return atoms
    }

    /** Splits a word that is wider than a whole line: returns the part that fits and the rest. */
    private fun splitWord(a: WordAtom, avail: Float): Pair<WordAtom, WordAtom?> {
        var used = 0f
        val head = ArrayList<Frag>()
        for ((fi, f) in a.frags.withIndex()) {
            val w = a.widths[fi]
            if (used + w <= avail) {
                head.add(f); used += w
                continue
            }
            // find how many characters of this fragment still fit (always at least one overall)
            var k = 0
            while (k < f.text.length) {
                val next = if (Character.isHighSurrogate(f.text[k]) && k + 1 < f.text.length) k + 2 else k + 1
                val ww = textWidth(f.text.substring(0, next), f.style)
                if (used + ww > avail && (head.isNotEmpty() || k > 0)) break
                k = next
            }
            if (k == 0 && head.isEmpty()) k = min(f.text.length, if (f.text.length > 1 && Character.isHighSurrogate(f.text[0])) 2 else 1)
            val tail = ArrayList<Frag>()
            if (k > 0) head.add(Frag(f.text.substring(0, k), f.style))
            if (k < f.text.length) tail.add(Frag(f.text.substring(k), f.style))
            for (r in fi + 1 until a.frags.size) tail.add(a.frags[r])
            return makeWord(head) to (if (tail.isEmpty()) null else makeWord(tail))
        }
        return a to null
    }

    // ---------------- one paragraph ----------------

    private fun layoutPara(p: Para, width: Float): ParaLayout {
        val pp = p.p
        val atoms = buildAtoms(p)
        val lines = ArrayList<LineOut>()
        val limitX = max(width - pp.indRight, 30f)
        val markFont = FontSpec(p.mark.font ?: DEFAULT_FONT, p.mark.size ?: DEFAULT_SIZE, p.mark.bold == true, p.mark.italic == true)

        if (atoms.isEmpty()) {
            val mt = metrics(markFont)
            val h = lineHeight(pp, mt.ascent, mt.descent, mt.leading)
            lines.add(LineOut(h.first, emptyList(), false))
            return ParaLayout(p, lines, width)
        }

        var i = 0
        var lineIdx = 0
        while (i < atoms.size) {
            val startX = max(0f, pp.indLeft + (if (lineIdx == 0) pp.first else 0f))
            var x = startX
            val pieces = ArrayList<Piece>()
            var asc = 0f
            var desc = 0f
            var lead = 0f
            var content = false
            var forced = false
            var pageBreak = false
            var hasTab = false

            fun grow(f: FontSpec) {
                val mt = metrics(f)
                if (mt.ascent > asc) asc = mt.ascent
                if (mt.descent > desc) desc = mt.descent
                if (mt.leading > lead) lead = mt.leading
            }

            line@ while (i < atoms.size) {
                when (val a = atoms[i]) {
                    is WordAtom -> {
                        var word = a
                        val fits = x + word.width <= limitX + 0.01f
                        if (!fits && content) break@line
                        var endAfter = false
                        if (!fits && word.width > limitX - startX) {
                            val (head, tail) = splitWord(word, limitX - x)
                            word = head
                            if (tail != null) { atoms[i] = tail; endAfter = true } else i++
                            if (tail == null) { /* consumed fully */ }
                        } else {
                            i++
                        }
                        for ((fi, f) in word.frags.withIndex()) {
                            pieces.add(Piece(x, f.text, f.style, word.widths[fi], false))
                            x += word.widths[fi]
                            grow(f.style.font)
                        }
                        content = true
                        if (endAfter) break@line
                    }
                    is SpaceAtom -> {
                        pieces.add(Piece(x, " ", a.style, a.width, true))
                        x += a.width
                        grow(a.style.font)
                        i++
                    }
                    is TabAtom -> {
                        val (adv, leader) = tabAdvance(x, pp, lineIdx, atoms, i, limitX, a.style)
                        grow(a.style.font)
                        if (leader.isNotEmpty() && adv > 0.5f) {
                            val cw = m.width(leader, a.style.font)
                            val n = if (cw > 0f) floor(adv / cw).toInt() else 0
                            if (n > 0) pieces.add(Piece(x + adv - n * cw, leader.repeat(n), a.style, n * cw, false))
                        }
                        x += adv
                        hasTab = true
                        i++
                    }
                    is BreakAtom -> {
                        i++
                        forced = true
                        if (a.kind != "line") pageBreak = true
                        break@line
                    }
                    is ImgAtom -> {
                        var w = a.w
                        var h = a.h
                        val room = limitX - startX
                        if (w > room && room > 1f) { h *= room / w; w = room }
                        if (x + w > limitX + 0.01f && content) break@line
                        pieces.add(Piece(x, "", null, w, false, a, w, h))
                        x += w
                        if (h > asc) asc = h
                        content = true
                        i++
                    }
                }
            }

            // trailing spaces hang in the margin: they take no part in alignment
            while (pieces.isNotEmpty() && pieces.last().isSpace) {
                x -= pieces.last().w
                pieces.removeAt(pieces.size - 1)
            }
            if (asc + desc == 0f) {
                val mt = metrics(markFont)
                asc = mt.ascent; desc = mt.descent; lead = mt.leading
            }
            val (h, baseline) = lineHeight(pp, asc, desc, lead)

            val free = limitX - x
            var offset = 0f
            var extra = 0f
            when (pp.align) {
                "center" -> offset = max(0f, free / 2f)
                "right" -> offset = max(0f, free)
                "both" -> if (i < atoms.size && !forced && !hasTab && free > 0.01f) {
                    val gaps = pieces.count { it.isSpace }
                    if (gaps > 0) extra = free / gaps
                }
            }
            lines.add(LineOut(h, emitLine(pieces, offset, extra, baseline), pageBreak))
            lineIdx++
        }
        return ParaLayout(p, lines, width)
    }

    /** (line height, baseline distance from the line top) for a line with the given font extents. */
    private fun lineHeight(pp: PP, asc: Float, desc: Float, lead: Float): Pair<Float, Float> {
        val natural = asc + desc + lead
        return when (pp.lineRule) {
            "exact" -> pp.lineValue to (pp.lineValue - desc)
            "atLeast" -> {
                val h = max(pp.lineValue, natural)
                h to (asc + (h - natural))
            }
            else -> {
                // LibreOffice (verified against its renders) keeps the text at the top of a
                // proportional line and puts the extra space below it.
                val h = natural * pp.lineValue
                h to (if (pp.lineValue >= 1f) asc else asc + (h - natural))
            }
        }
    }

    private fun tabAdvance(
        x: Float, pp: PP, lineIdx: Int, atoms: List<Atom>, i: Int, limitX: Float, st: Style,
    ): Pair<Float, String> {
        var stop: TabStop? = null
        for (t in pp.tabs) {
            if (t.kind != "bar" && t.posPt > x + 0.5f) { stop = t; break }
        }
        if (lineIdx == 0 && pp.first < 0f && pp.indLeft > x + 0.5f && (stop == null || pp.indLeft < stop.posPt)) {
            stop = TabStop(pp.indLeft, "left", "")
        }
        val pos: Float
        val kind: String
        val leader: String
        if (stop != null) {
            pos = stop.posPt; kind = stop.kind; leader = stop.leader
        } else {
            val step = max(doc.defaultTabPt, 6f)
            var next = (floor(x / step) + 1f) * step
            if (next - x < 1f) next += step
            pos = next; kind = "left"; leader = ""
        }
        if (kind == "left") return max(0f, pos - x) to leader

        var segW = 0f
        var decW = -1f
        var j = i + 1
        while (j < atoms.size) {
            val b = atoms[j]
            if (b is TabAtom || b is BreakAtom) break
            when (b) {
                is WordAtom -> {
                    if (kind == "decimal" && decW < 0f) {
                        var acc = 0f
                        for ((fi, f) in b.frags.withIndex()) {
                            val dot = f.text.indexOfFirst { it == '.' || it == ',' }
                            if (dot >= 0) {
                                decW = segW + acc + textWidth(f.text.substring(0, dot), f.style)
                                break
                            }
                            acc += b.widths[fi]
                        }
                    }
                    segW += b.width
                }
                is SpaceAtom -> segW += b.width
                is ImgAtom -> segW += b.w
                else -> {}
            }
            j++
        }
        val adv = when (kind) {
            "right" -> pos - x - segW
            "center" -> pos - x - segW / 2f
            else -> pos - x - (if (decW >= 0f) decW else segW)
        }
        return max(0f, adv) to leader
    }

    private fun emitLine(pieces: List<Piece>, offset: Float, extra: Float, baseline: Float): List<DrawOp> {
        if (pieces.isEmpty()) return emptyList()
        // lay out final x positions (justification stretches spaces)
        class Placed(val x: Float, val w: Float, val piece: Piece)
        val placed = ArrayList<Placed>(pieces.size)
        var shift = 0f
        for (pc in pieces) {
            val w = pc.w + if (pc.isSpace) extra else 0f
            placed.add(Placed(pc.x + offset + shift, w, pc))
            if (pc.isSpace) shift += extra
        }
        // merge neighbours that share a style so the renderer draws whole runs (keeps kerning)
        val merged = ArrayList<Placed>()
        for (pl in placed) {
            val last = merged.lastOrNull()
            if (extra == 0f && last != null && last.piece.img == null && pl.piece.img == null &&
                last.piece.style == pl.piece.style && abs(last.x + last.w - pl.x) < 0.01f
            ) {
                merged[merged.size - 1] = Placed(last.x, last.w + pl.w, Piece(last.x, last.piece.text + pl.piece.text, last.piece.style, last.w + pl.w, false))
            } else merged.add(pl)
        }

        val ops = ArrayList<DrawOp>()
        for (pl in merged) {
            val pc = pl.piece
            if (pc.img != null) {
                ops.add(DrawOp.Image(pl.x, baseline - pc.imgH, pc.imgW, pc.imgH, pc.img.path))
                continue
            }
            val st = pc.style ?: continue
            val by = baseline + st.shift
            val asc = metrics(st.font).ascent
            val desc = metrics(st.font).descent
            st.highlight?.let { ops.add(DrawOp.Rect(pl.x, by - asc, pl.w, asc + desc, it)) }
            if (pc.text.isNotBlank() || st.underline || st.strike) {
                ops.add(DrawOp.Text(pl.x, by, pc.text, st.font, st.color, width = pl.w, letterSpacing = st.spacing))
            }
            val thick = max(0.5f, st.font.sizePt * 0.055f)
            if (st.underline) ops.add(DrawOp.Line(pl.x, by + st.font.sizePt * 0.12f, pl.x + pl.w, by + st.font.sizePt * 0.12f, thick, st.color))
            if (st.strike) ops.add(DrawOp.Line(pl.x, by - st.font.sizePt * 0.28f, pl.x + pl.w, by - st.font.sizePt * 0.28f, thick, st.color))
        }
        return ops
    }

    // ---------------- tables ----------------

    private class CellBox(
        val row: Int,
        val col: Int,
        val span: Int,
        var rowSpan: Int,
        val cell: Cell,
        val flow: Flow,
    )

    private fun layoutTable(t: Tbl, availWidth: Float): TableLayout {
        // grid
        val maxCols = t.rows.maxOfOrNull { r -> r.cells.sumOf { it.gridSpan } } ?: 0
        if (maxCols == 0) return TableLayout(emptyList())
        val grid = FloatArray(maxCols)
        for (k in 0 until maxCols) grid[k] = t.grid.getOrNull(k)?.takeIf { it > 0f } ?: Float.NaN
        if (grid.any { it.isNaN() }) {
            val known = grid.filter { !it.isNaN() }.sum()
            val missing = grid.count { it.isNaN() }
            val each = max(20f, (availWidth - t.indent - known) / missing)
            for (k in grid.indices) if (grid[k].isNaN()) grid[k] = each
        }
        val total = grid.sum()
        val xs = FloatArray(maxCols + 1)
        for (k in 0 until maxCols) xs[k + 1] = xs[k] + grid[k]
        val legacyShift = if (doc.compatMode < 15) -t.marginLeft else 0f
        val originX = t.indent + legacyShift + when (t.align) {
            "center" -> (availWidth - total) / 2f
            "right", "end" -> availWidth - total
            else -> 0f
        }

        val nRows = t.rows.size
        // 1. cell boxes with laid-out content
        val boxes = ArrayList<CellBox>()
        val byRowCol = HashMap<Long, CellBox>()
        for ((ri, row) in t.rows.withIndex()) {
            var col = 0
            for (cell in row.cells) {
                val span = min(cell.gridSpan, maxCols - col).coerceAtLeast(1)
                if (cell.vMerge == 2) {
                    byRowCol[ri.toLong() * 1000 + col]?.let { }
                    // continuation: extend the box that started above
                    val above = byRowCol[(ri - 1).toLong() * 1000 + col]
                    if (above != null) {
                        above.rowSpan++
                        byRowCol[ri.toLong() * 1000 + col] = above
                    }
                    col += span
                    continue
                }
                val cw = xs[col + span] - xs[col]
                val inner = max(10f, cw - t.marginLeft - t.marginRight)
                val flow = layoutFlow(cell.blocks, inner)
                val box = CellBox(ri, col, span, 1, cell, flow)
                boxes.add(box)
                byRowCol[ri.toLong() * 1000 + col] = box
                col += span
            }
        }

        // 2. row heights
        val rowH = FloatArray(nRows)
        for ((ri, row) in t.rows.withIndex()) {
            var h = 0f
            for (b in boxes) if (b.row == ri && b.rowSpan == 1) {
                h = max(h, b.flow.height + t.marginTop + t.marginBottom)
            }
            row.heightPt?.let { rh -> h = if (row.exactHeight) rh else max(h, rh) }
            if (h <= 0f && row.cells.isEmpty()) h = 0f
            rowH[ri] = h
        }
        for (b in boxes) if (b.rowSpan > 1) {
            val last = min(nRows - 1, b.row + b.rowSpan - 1)
            var have = 0f
            for (r in b.row..last) have += rowH[r]
            val need = b.flow.height + t.marginTop + t.marginBottom
            if (need > have) rowH[last] += need - have
        }
        val rowTop = FloatArray(nRows + 1)
        for (r in 0 until nRows) rowTop[r + 1] = rowTop[r] + rowH[r]

        // 3. units: rows tied together by vertical merges are placed as one
        val unitOf = IntArray(nRows) { it }
        for (b in boxes) if (b.rowSpan > 1) {
            val last = min(nRows - 1, b.row + b.rowSpan - 1)
            for (r in b.row..last) unitOf[r] = unitOf[b.row]
        }
        // normalise so units are contiguous
        for (r in 1 until nRows) if (unitOf[r] != r && unitOf[r] > unitOf[r - 1]) unitOf[r] = unitOf[r - 1]

        val units = ArrayList<TableUnit>()
        var r0 = 0
        while (r0 < nRows) {
            var r1 = r0
            while (r1 + 1 < nRows && unitOf[r1 + 1] == unitOf[r0]) r1++
            val top = rowTop[r0]
            val ops = ArrayList<DrawOp>()
            val unitBoxes = boxes.filter { it.row in r0..r1 }
            val lineOps = ArrayList<DrawOp>()
            for (b in unitBoxes) {
                val last = min(nRows - 1, b.row + b.rowSpan - 1)
                val bx = originX + xs[b.col]
                val by = rowTop[b.row] - top
                val bw = xs[b.col + b.span] - xs[b.col]
                val bh = rowTop[last + 1] - rowTop[b.row]
                b.cell.shade?.let { ops.add(DrawOp.Rect(bx, by, bw, bh, it)) }
                val avail = bh - t.marginTop - t.marginBottom
                val off = when (b.cell.vAlign) {
                    "center" -> max(0f, (avail - b.flow.height) / 2f)
                    "bottom" -> max(0f, avail - b.flow.height)
                    else -> 0f
                }
                for (op in b.flow.ops) ops.add(op.shifted(bx + t.marginLeft, by + t.marginTop + off))

                val tb = t.borders
                val cb = b.cell.borders
                val left = cb.left ?: if (b.col == 0) tb.left else tb.insideV
                val right = cb.right ?: if (b.col + b.span >= maxCols) tb.right else tb.insideV
                val topB = cb.top ?: if (b.row == 0) tb.top else tb.insideH
                val bottomB = cb.bottom ?: if (last >= nRows - 1) tb.bottom else tb.insideH
                fun edge(bd: Border?, x1: Float, y1: Float, x2: Float, y2: Float) {
                    if (bd != null && bd.visible) lineOps.add(DrawOp.Line(x1, y1, x2, y2, bd.widthPt, bd.color))
                }
                edge(topB, bx, by, bx + bw, by)
                edge(bottomB, bx, by + bh, bx + bw, by + bh)
                edge(left, bx, by, bx, by + bh)
                edge(right, bx + bw, by, bx + bw, by + bh)
            }
            ops.addAll(lineOps)
            var header = true
            for (r in r0..r1) if (!t.rows[r].isHeader) header = false
            units.add(TableUnit(rowTop[r1 + 1] - top, ops, header))
            r0 = r1 + 1
        }
        return TableLayout(units)
    }

    // ---------------- unpaginated flow (cells) ----------------

    private fun layoutFlow(blocks: List<Block>, width: Float): Flow {
        val ops = ArrayList<DrawOp>()
        var y = 0f
        var prev: ParaLayout? = null
        // Word/LibreOffice: the gap between two paragraphs is the LARGER of the first one's
        // "space after" and the second one's "space before", not their sum.
        var pendingAfter = 0f
        for ((bi, b) in blocks.withIndex()) {
            when (b) {
                is Para -> {
                    val pl = layoutPara(b, width)
                    val next = (blocks.getOrNull(bi + 1) as? Para)
                    y += max(pendingAfter, spaceBefore(pl, prev))
                    val startY = y
                    for (ln in pl.lines) {
                        for (op in ln.ops) ops.add(op.shifted(0f, y))
                        y += ln.height
                    }
                    paraDecor(pl, ops, startY, y, true, true)
                    pendingAfter = spaceAfter(pl, next)
                    prev = pl
                }
                is Tbl -> {
                    y += pendingAfter
                    pendingAfter = 0f
                    val tl = layoutTable(b, width)
                    for (u in tl.units) {
                        for (op in u.ops) ops.add(op.shifted(0f, y))
                        y += u.height
                    }
                    prev = null
                }
            }
        }
        return Flow(y + pendingAfter, ops)
    }

    private fun spaceBefore(pl: ParaLayout, prev: ParaLayout?): Float =
        if (pl.pp.contextual && prev != null && prev.para.styleId == pl.para.styleId) 0f else pl.pp.before

    private fun spaceAfter(pl: ParaLayout, next: Para?): Float =
        if (pl.pp.contextual && next != null && next.styleId == pl.para.styleId) 0f else pl.pp.after

    /** Shading and borders of a paragraph (or the part of it on this page). Inserted BEFORE the text ops. */
    private fun paraDecor(pl: ParaLayout, ops: MutableList<DrawOp>, y0: Float, y1: Float, firstPart: Boolean, lastPart: Boolean, at: Int = -1, dx: Float = 0f, dy: Float = 0f) {
        val pp = pl.pp
        val x0 = dx + pp.indLeft
        val x1 = dx + pl.width - pp.indRight
        val extra = ArrayList<DrawOp>()
        pp.shade?.let { extra.add(DrawOp.Rect(x0, y0 + dy, x1 - x0, y1 - y0, it)) }
        val b = pp.borders
        if (firstPart) b.top?.takeIf { it.visible }?.let { extra.add(DrawOp.Line(x0, y0 + dy, x1, y0 + dy, it.widthPt, it.color)) }
        if (lastPart) b.bottom?.takeIf { it.visible }?.let { extra.add(DrawOp.Line(x0, y1 + dy, x1, y1 + dy, it.widthPt, it.color)) }
        b.left?.takeIf { it.visible }?.let { extra.add(DrawOp.Line(x0, y0 + dy, x0, y1 + dy, it.widthPt, it.color)) }
        b.right?.takeIf { it.visible }?.let { extra.add(DrawOp.Line(x1, y0 + dy, x1, y1 + dy, it.widthPt, it.color)) }
        if (extra.isEmpty()) return
        if (at < 0) ops.addAll(extra) else ops.addAll(at, extra)
    }

    // ---------------- pagination ----------------

    private val pages = ArrayList<PageContent>()
    private var ops = ArrayList<DrawOp>()
    private var cur = SectProps(612f, 792f, 72f, 72f, 72f, 72f, "nextPage")
    private var y = 0f
    private var skipBefore = false
    private var pageOpen = false
    /** "space after" of the previous paragraph, not yet added to [y] (it merges with the next "space before"). */
    private var pendingAfter = 0f

    private val top get() = cur.marTop
    private val bottom get() = cur.pageH - cur.marBottom
    private val left get() = cur.marLeft
    private val contentWidth get() = max(50f, cur.pageW - cur.marLeft - cur.marRight)

    private fun beginPage(props: SectProps) {
        cur = props
        ops = ArrayList()
        y = top
        pageOpen = true
        skipBefore = false
        pendingAfter = 0f
    }

    private fun endPage() {
        if (!pageOpen) return
        pages.add(PageContent(cur.pageW, cur.pageH, ops))
        pageOpen = false
    }

    private fun newPage(soft: Boolean) {
        endPage()
        beginPage(cur)
        skipBefore = soft
    }

    fun run(): List<PageContent> {
        for ((si, sec) in doc.sections.withIndex()) {
            val continuing = si > 0 && sec.props.type == "continuous" && pageOpen &&
                sec.props.pageW == cur.pageW && sec.props.pageH == cur.pageH
            if (continuing) {
                cur = SectProps(cur.pageW, cur.pageH, cur.marTop, sec.props.marBottom, sec.props.marLeft, sec.props.marRight, "continuous")
            } else {
                endPage()
                beginPage(sec.props)
            }
            placeSection(sec)
        }
        endPage()
        if (pages.isEmpty()) pages.add(PageContent(612f, 792f, emptyList()))
        return pages
    }

    private fun placeSection(sec: Section) {
        val width = contentWidth
        val laid = ArrayList<Any>(sec.blocks.size)
        for (b in sec.blocks) {
            laid.add(
                when (b) {
                    is Para -> layoutPara(b, width)
                    is Tbl -> layoutTable(b, width)
                }
            )
        }
        var prev: ParaLayout? = null
        for ((bi, item) in laid.withIndex()) {
            when (item) {
                is ParaLayout -> {
                    val next = (laid.getOrNull(bi + 1) as? ParaLayout)?.para
                    placePara(item, prev, next, laid.getOrNull(bi + 1))
                    prev = item
                }
                is TableLayout -> {
                    placeTable(item)
                    prev = null
                }
            }
        }
    }

    private fun firstHeightOf(item: Any?): Float = when (item) {
        is ParaLayout -> item.pp.before + (item.lines.firstOrNull()?.height ?: 0f) + (if (item.lines.size > 1) item.lines[1].height else 0f)
        is TableLayout -> item.units.firstOrNull()?.height ?: 0f
        else -> 0f
    }

    private fun placePara(pl: ParaLayout, prev: ParaLayout?, nextPara: Para?, nextItem: Any?) {
        val pp = pl.pp
        val lines = pl.lines
        val n = lines.size
        if (pp.pageBreakBefore && y > top + 0.5f) newPage(false)

        val after = spaceAfter(pl, nextPara)
        fun gap(): Float = if (skipBefore && y <= top + 0.5f) 0f else max(pendingAfter, spaceBefore(pl, prev))

        if (pp.keepNext && nextItem != null) {
            val need = gap() + lines.sumOf { it.height.toDouble() }.toFloat() + firstHeightOf(nextItem)
            if (y + need > bottom && y > top + 0.5f && need < bottom - top) newPage(true)
        }

        var idx = 0
        var firstPart = true
        var pendingBefore = gap()
        while (idx < n) {
            val atTop = y <= top + 0.5f
            val avail = bottom - y - pendingBefore
            var cnt = 0
            var h = 0f
            var forced = false
            while (idx + cnt < n && h + lines[idx + cnt].height <= avail + 0.01f) {
                h += lines[idx + cnt].height
                cnt++
                if (lines[idx + cnt - 1].pageBreakAfter) { forced = true; break }
            }
            val remaining = n - idx
            if (!forced && cnt < remaining) {
                if (cnt == 0) {
                    if (!atTop) { newPage(true); pendingBefore = 0f; continue }
                    cnt = 1; h = lines[idx].height
                } else {
                    if (pp.keepLines && idx == 0 && !atTop) { newPage(true); pendingBefore = 0f; continue }
                    if (pp.widowControl) {
                        if (idx == 0 && cnt < 2 && remaining >= 2 && !atTop) { newPage(true); pendingBefore = 0f; continue }
                        if (remaining - cnt < 2 && remaining >= 3) {
                            cnt = remaining - 2
                            if (idx == 0 && cnt < 2 && !atTop) { newPage(true); pendingBefore = 0f; continue }
                        }
                    }
                    h = 0f
                    for (k in 0 until cnt) h += lines[idx + k].height
                }
            }
            y += pendingBefore
            val y0 = y
            val textStart = ops.size
            for (k in 0 until cnt) {
                for (op in lines[idx + k].ops) ops.add(op.shifted(left, y))
                y += lines[idx + k].height
            }
            val lastPart = idx + cnt >= n
            paraDecor(pl, ops, y0, y, firstPart, lastPart, at = textStart, dx = left)
            firstPart = false
            idx += cnt
            pendingBefore = 0f
            if (forced) {
                newPage(false)
            } else if (idx < n) {
                newPage(true)
            }
        }
        pendingAfter = after
    }

    private fun placeTable(tl: TableLayout) {
        y += pendingAfter
        pendingAfter = 0f
        val headers = ArrayList<TableUnit>()
        for ((ui, u) in tl.units.withIndex()) {
            if (y + u.height > bottom + 0.01f && y > top + 0.5f) {
                newPage(true)
                if (!u.isHeader) for (hd in headers) place(hd)
            }
            place(u)
            if (u.isHeader && ui == headers.size) headers.add(u)
        }
    }

    private fun place(u: TableUnit) {
        for (op in u.ops) ops.add(op.shifted(left, y))
        y += u.height
    }
}
