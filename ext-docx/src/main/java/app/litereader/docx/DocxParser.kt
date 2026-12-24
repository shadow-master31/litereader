package app.litereader.docx

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

class DocxParseException(message: String) : Exception(message)

/**
 * Reads a .docx (an OPC zip of XML parts) into a [DocxDocument] with styles, numbering
 * and theme fonts already resolved. Pure Kotlin/JDK, so it also runs in desktop tests.
 */
object DocxParser {
    fun parse(zip: ZipFile): DocxDocument = Parser(zip).parse()
}

private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
private const val R_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val BLACK = 0xFF000000.toInt()

// ---------- small DOM helpers ----------

private val Element.name: String get() = localName ?: nodeName.substringAfter(':')

private fun Element.kids(): List<Element> {
    val out = ArrayList<Element>()
    var n: Node? = firstChild
    while (n != null) {
        if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element)
        n = n.nextSibling
    }
    return out
}

private fun Element.kid(name: String): Element? = kids().firstOrNull { it.name == name }

/** A WordprocessingML attribute (w:val and friends), or null if absent. */
private fun Element.w(attr: String): String? {
    val v = getAttributeNS(W_NS, attr)
    if (v.isNotEmpty()) return v
    val v2 = getAttribute("w:$attr")
    return v2.ifEmpty { null }
}

/** On/off elements such as <w:b/> or <w:b w:val="false"/>. */
private fun Element.on(): Boolean {
    val v = w("val")?.lowercase()
    return !(v == "0" || v == "false" || v == "off")
}

private fun Element.twipsPt(attr: String): Float? = w(attr)?.toFloatOrNull()?.div(20f)

private fun findDescendant(e: Element, name: String, depth: Int = 0): Element? {
    if (depth > 12) return null
    for (c in e.kids()) {
        if (c.name == name) return c
        findDescendant(c, name, depth + 1)?.let { return it }
    }
    return null
}

private fun hexColor(v: String?): Int? {
    if (v == null) return null
    if (v == "auto") return null
    return v.toIntOrNull(16)?.let { it or BLACK }
}

private val HIGHLIGHTS = mapOf(
    "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
    "magenta" to 0xFFFF00FF.toInt(), "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(),
    "darkBlue" to 0xFF000080.toInt(), "darkCyan" to 0xFF008080.toInt(), "darkGreen" to 0xFF008000.toInt(),
    "darkMagenta" to 0xFF800080.toInt(), "darkRed" to 0xFF800000.toInt(), "darkYellow" to 0xFF808000.toInt(),
    "darkGray" to 0xFF808080.toInt(), "lightGray" to 0xFFC0C0C0.toInt(), "black" to 0xFF000000.toInt(),
    "white" to 0xFFFFFFFF.toInt(), "none" to 0,
)

private class Rel(val type: String, val target: String, val external: Boolean)

private class StyleDef(
    val id: String,
    val type: String,
    val basedOn: String?,
    val isDefault: Boolean,
    val p: PProps,
    val r: RProps,
    val tblBorders: Borders?,
    /** top, left, bottom, right in points */
    val cellMar: FloatArray?,
)

private class LvlDef(
    val start: Int,
    val fmt: String,
    val text: String,
    val suff: String,
    val p: PProps?,
    val r: RProps?,
)

private class NumDef(
    val abstractId: Int,
    val startOverrides: Map<Int, Int>,
    val lvlOverrides: Map<Int, LvlDef>,
)

private class FieldCtx {
    var inInstr = true
    var special = false
    val instr = StringBuilder()
}

private class Parser(private val zip: ZipFile) {

    private val factory: DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        // Hardening against XML bombs and external entities. Not every platform supports
        // every feature, so each is attempted independently.
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )) {
            try { setFeature(feature, value) } catch (e: Exception) { /* unsupported here */ }
        }
        try { isExpandEntityReferences = false } catch (e: Exception) { }
    }
    private val builder: DocumentBuilder = factory.newDocumentBuilder()

    private var rels: Map<String, Rel> = emptyMap()
    private val styles = HashMap<String, StyleDef>()
    private var docDefP = PProps()
    private var docDefR = RProps()
    private var defaultParaStyle: String? = null
    private var defaultTableStyle: String? = null

    private var themeMajor: String? = null
    private var themeMinor: String? = null

    private val abstractNums = HashMap<Int, Map<Int, LvlDef>>()
    private val nums = HashMap<Int, NumDef>()
    private val counters = HashMap<Int, IntArray>()

    private var defaultTabPt = 36f
    private var compatMode = 12

    // paragraph/run defaults contributed by the table style of the table being parsed
    private var tblP: PProps = PProps()
    private var tblR: RProps = RProps()

    // complex fields (fldChar begin/separate/end) currently open
    private val fieldStack = ArrayList<FieldCtx>()
    private val partCache = HashMap<String, List<Block>?>()

    // ---------- package level ----------

    private fun xml(path: String): Element? {
        val entry = zip.getEntry(path) ?: return null
        return zip.getInputStream(entry).use { builder.parse(it).documentElement }
    }

    private fun normalize(path: String): String {
        val out = ArrayList<String>()
        for (seg in path.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(seg)
            }
        }
        return out.joinToString("/")
    }

    private fun readRels(relsPath: String, baseDir: String): Map<String, Rel> {
        val root = xml(relsPath) ?: return emptyMap()
        val map = HashMap<String, Rel>()
        for (e in root.kids()) {
            if (e.name != "Relationship") continue
            val id = e.getAttribute("Id")
            val target = e.getAttribute("Target")
            val external = e.getAttribute("TargetMode") == "External"
            val resolved = when {
                external -> target
                target.startsWith("/") -> normalize(target)
                else -> normalize("$baseDir/$target")
            }
            map[id] = Rel(e.getAttribute("Type"), resolved, external)
        }
        return map
    }

    private fun findMainPart(): String {
        val rootRels = readRels("_rels/.rels", "")
        rootRels.values.firstOrNull { it.type.endsWith("/officeDocument") }?.let { return it.target }
        return "word/document.xml"
    }

    private fun partByType(suffix: String, fallback: String): String =
        rels.values.firstOrNull { it.type.endsWith(suffix) && !it.external }?.target ?: fallback

    fun parse(): DocxDocument {
        val mainPath = findMainPart()
        val root = xml(mainPath) ?: throw DocxParseException("This is not a Word document (no main part).")
        val dir = mainPath.substringBeforeLast('/', "")
        val file = mainPath.substringAfterLast('/')
        rels = readRels((if (dir.isEmpty()) "" else "$dir/") + "_rels/$file.rels", dir)

        xml(partByType("/theme", "word/theme/theme1.xml"))?.let { parseTheme(it) }
        xml(partByType("/settings", "word/settings.xml"))?.let { s ->
            s.kid("defaultTabStop")?.twipsPt("val")?.let { if (it > 0f) defaultTabPt = it }
            s.kid("compat")?.kids()?.firstOrNull { it.name == "compatSetting" && it.w("name") == "compatibilityMode" }
                ?.w("val")?.toIntOrNull()?.let { compatMode = it }
        }
        xml(partByType("/styles", "word/styles.xml"))?.let { parseStyles(it) }
        xml(partByType("/numbering", "word/numbering.xml"))?.let { parseNumbering(it) }

        val body = root.kid("body") ?: throw DocxParseException("The document has no body.")
        val sections = ArrayList<Section>()
        var current = ArrayList<Block>()
        var finalSect: SectProps? = null

        fun walk(parent: Element, depth: Int) {
            for (e in parent.kids()) {
                when (e.name) {
                    "p" -> {
                        val (para, sect) = parseParagraph(e)
                        current.add(para)
                        if (sect != null) {
                            sections.add(Section(sect, current))
                            current = ArrayList()
                        }
                    }
                    "tbl" -> current.add(parseTable(e, 0))
                    "sdt" -> e.kid("sdtContent")?.let { if (depth < 6) walk(it, depth + 1) }
                    "sectPr" -> finalSect = parseSectPr(e)
                }
            }
        }
        walk(body, 0)

        if (current.isNotEmpty() || sections.isEmpty()) {
            sections.add(Section(finalSect ?: defaultSect(), current))
        }

        // a section without its own header/footer shows the previous section's
        for (i in 1 until sections.size) {
            sections[i] = Section(sections[i].props.inheritFrom(sections[i - 1].props), sections[i].blocks)
        }

        val title = xml("docProps/core.xml")?.kids()?.firstOrNull { it.name == "title" }
            ?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        return DocxDocument(sections, defaultTabPt, title, compatMode)
    }

    private fun defaultSect() = SectProps(612f, 792f, 72f, 72f, 72f, 72f, "nextPage")

    private fun parseSectPr(e: Element): SectProps {
        val d = defaultSect()
        val sz = e.kid("pgSz")
        val mar = e.kid("pgMar")
        val refs = HashMap<String, String>()
        for (h in e.kids()) {
            if (h.name == "headerReference" || h.name == "footerReference") {
                val rid = h.getAttributeNS(R_NS, "id")
                if (rid.isNotEmpty()) refs[h.name.take(6) + ":" + (h.w("type") ?: "default")] = rid
            }
        }
        return SectProps(
            pageW = sz?.twipsPt("w") ?: d.pageW,
            pageH = sz?.twipsPt("h") ?: d.pageH,
            marTop = mar?.twipsPt("top")?.let { Math.abs(it) } ?: d.marTop,
            marBottom = mar?.twipsPt("bottom")?.let { Math.abs(it) } ?: d.marBottom,
            marLeft = mar?.twipsPt("left") ?: d.marLeft,
            marRight = mar?.twipsPt("right") ?: d.marRight,
            type = e.kid("type")?.w("val") ?: "nextPage",
            header = refs["header:default"]?.let { partBlocks(it) },
            headerFirst = refs["header:first"]?.let { partBlocks(it) },
            footer = refs["footer:default"]?.let { partBlocks(it) },
            footerFirst = refs["footer:first"]?.let { partBlocks(it) },
            titlePg = e.kid("titlePg") != null,
            headerDist = mar?.twipsPt("header") ?: d.headerDist,
            footerDist = mar?.twipsPt("footer") ?: d.footerDist,
        )
    }

    /** Header/footer part: its own relationships (images!) apply while it is parsed. */
    private fun partBlocks(relId: String): List<Block>? = partCache.getOrPut(relId) {
        val rel = rels[relId] ?: return@getOrPut null
        val root = xml(rel.target) ?: return@getOrPut null
        val dir = rel.target.substringBeforeLast('/', "")
        val file = rel.target.substringAfterLast('/')
        val saved = rels
        val savedFields = ArrayList(fieldStack)
        fieldStack.clear()
        rels = readRels((if (dir.isEmpty()) "" else "$dir/") + "_rels/$file.rels", dir)
        try {
            val out = ArrayList<Block>()
            simpleBlocks(root, out, 0)
            out
        } finally {
            rels = saved
            fieldStack.clear()
            fieldStack.addAll(savedFields)
        }
    }

    private fun simpleBlocks(parent: Element, out: MutableList<Block>, depth: Int) {
        for (e in parent.kids()) {
            when (e.name) {
                "p" -> out.add(parseParagraph(e).first)
                "tbl" -> out.add(parseTable(e, 0))
                "sdt" -> e.kid("sdtContent")?.let { if (depth < 6) simpleBlocks(it, out, depth + 1) }
            }
        }
    }

    // ---------- theme ----------

    private fun parseTheme(root: Element) {
        val fonts = findDescendant(root, "fontScheme") ?: return
        themeMajor = fonts.kid("majorFont")?.kid("latin")?.getAttribute("typeface")?.ifEmpty { null }
        themeMinor = fonts.kid("minorFont")?.kid("latin")?.getAttribute("typeface")?.ifEmpty { null }
    }

    // ---------- styles ----------

    private fun parseStyles(root: Element) {
        for (e in root.kids()) {
            when (e.name) {
                "docDefaults" -> {
                    e.kid("rPrDefault")?.kid("rPr")?.let { docDefR = parseRPr(it) }
                    e.kid("pPrDefault")?.kid("pPr")?.let { docDefP = parsePPr(it) }
                }
                "style" -> {
                    val id = e.w("styleId") ?: continue
                    val type = e.w("type") ?: "paragraph"
                    val isDefault = e.w("default") == "1" || e.w("default") == "true"
                    val tblPr = e.kid("tblPr")
                    val def = StyleDef(
                        id = id,
                        type = type,
                        basedOn = e.kid("basedOn")?.w("val"),
                        isDefault = isDefault,
                        p = parsePPr(e.kid("pPr")),
                        r = parseRPr(e.kid("rPr")),
                        tblBorders = tblPr?.kid("tblBorders")?.let { parseBorders(it) },
                        cellMar = tblPr?.kid("tblCellMar")?.let { parseMargins(it) },
                    )
                    styles[id] = def
                    if (isDefault && type == "paragraph") defaultParaStyle = id
                    if (isDefault && type == "table") defaultTableStyle = id
                }
            }
        }
    }

    private fun chainP(id: String?): PProps {
        var depth = 0
        fun go(i: String?): PProps {
            val s = styles[i ?: return PProps()] ?: return PProps()
            if (++depth > 24) return s.p
            return go(s.basedOn).over(s.p)
        }
        return go(id)
    }

    private fun chainR(id: String?): RProps {
        var depth = 0
        fun go(i: String?): RProps {
            val s = styles[i ?: return RProps()] ?: return RProps()
            if (++depth > 24) return s.r
            return go(s.basedOn).over(s.r)
        }
        return go(id)
    }

    private fun chainTable(id: String?): Pair<Borders, FloatArray?> {
        var depth = 0
        fun go(i: String?): Pair<Borders, FloatArray?> {
            val s = styles[i ?: return Borders.NONE to null] ?: return Borders.NONE to null
            if (++depth > 24) return (s.tblBorders ?: Borders.NONE) to s.cellMar
            val (b, m) = go(s.basedOn)
            return b.over(s.tblBorders) to (s.cellMar ?: m)
        }
        return go(id)
    }

    // ---------- property parsing ----------

    private fun parseFont(e: Element): String? {
        val theme = e.w("asciiTheme") ?: e.w("hAnsiTheme")
        if (theme != null) {
            val f = if (theme.startsWith("major")) themeMajor else themeMinor
            if (f != null) return f
        }
        return e.w("ascii") ?: e.w("hAnsi")
    }

    private fun parseRPr(e: Element?): RProps {
        if (e == null) return RProps()
        var font: String? = null
        var size: Float? = null
        var bold: Boolean? = null
        var italic: Boolean? = null
        var underline: Boolean? = null
        var strike: Boolean? = null
        var color: Int? = null
        var highlight: Int? = null
        var vert: Int? = null
        var caps: Boolean? = null
        var small: Boolean? = null
        var vanish: Boolean? = null
        var spacing: Float? = null
        for (c in e.kids()) {
            when (c.name) {
                "rFonts" -> font = parseFont(c) ?: font
                "b" -> bold = c.on()
                "i" -> italic = c.on()
                "u" -> underline = (c.w("val") ?: "single") != "none"
                "strike", "dstrike" -> strike = c.on()
                "color" -> color = hexColor(c.w("val")) ?: BLACK
                "sz" -> size = c.w("val")?.toFloatOrNull()?.div(2f)
                "highlight" -> highlight = HIGHLIGHTS[c.w("val")]
                "shd" -> if (highlight == null) highlight = hexColor(c.w("fill"))
                "vertAlign" -> vert = when (c.w("val")) {
                    "superscript" -> 1
                    "subscript" -> -1
                    else -> 0
                }
                "caps" -> caps = c.on()
                "smallCaps" -> small = c.on()
                "vanish" -> vanish = c.on()
                "spacing" -> spacing = c.twipsPt("val")
            }
        }
        return RProps(font, size, bold, italic, underline, strike, color, highlight, vert, caps, small, vanish, spacing)
    }

    private fun parseBorder(e: Element): Border {
        val v = e.w("val") ?: "single"
        if (v == "nil" || v == "none") return Border(0f, BLACK, 0f)
        val sz = e.w("sz")?.toFloatOrNull() ?: 4f
        return Border(
            widthPt = (sz / 8f).coerceAtLeast(0.25f),
            color = hexColor(e.w("color")) ?: BLACK,
            spacePt = e.w("space")?.toFloatOrNull() ?: 0f,
        )
    }

    private fun parseBorders(e: Element): Borders {
        var top: Border? = null; var bottom: Border? = null; var left: Border? = null
        var right: Border? = null; var ih: Border? = null; var iv: Border? = null
        for (c in e.kids()) {
            when (c.name) {
                "top" -> top = parseBorder(c)
                "bottom" -> bottom = parseBorder(c)
                "left", "start" -> left = parseBorder(c)
                "right", "end" -> right = parseBorder(c)
                "insideH" -> ih = parseBorder(c)
                "insideV" -> iv = parseBorder(c)
            }
        }
        return Borders(top, bottom, left, right, ih, iv)
    }

    private fun parseMargins(e: Element): FloatArray {
        val m = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        for (c in e.kids()) {
            val v = c.twipsPt("w") ?: continue
            when (c.name) {
                "top" -> m[0] = v
                "left", "start" -> m[1] = v
                "bottom" -> m[2] = v
                "right", "end" -> m[3] = v
            }
        }
        return m
    }

    private fun parsePPr(e: Element?): PProps {
        if (e == null) return PProps()
        var styleId: String? = null; var align: String? = null
        var indL: Float? = null; var indR: Float? = null; var first: Float? = null
        var before: Float? = null; var after: Float? = null; var line: Float? = null; var rule: String? = null
        var contextual: Boolean? = null; var keepNext: Boolean? = null; var keepLines: Boolean? = null
        var pbb: Boolean? = null; var widow: Boolean? = null
        var tabs: List<TabStop>? = null; var shade: Int? = null; var borders: Borders? = null
        var numId: Int? = null; var ilvl: Int? = null
        for (c in e.kids()) {
            when (c.name) {
                "pStyle" -> styleId = c.w("val")
                "jc" -> align = when (c.w("val")) {
                    "center" -> "center"
                    "right", "end" -> "right"
                    "both", "distribute", "justify" -> "both"
                    else -> "left"
                }
                "ind" -> {
                    c.twipsPt("left")?.let { indL = it }
                    c.twipsPt("start")?.let { indL = it }
                    c.twipsPt("right")?.let { indR = it }
                    c.twipsPt("end")?.let { indR = it }
                    val hanging = c.twipsPt("hanging")
                    val firstLine = c.twipsPt("firstLine")
                    if (hanging != null) first = -hanging else if (firstLine != null) first = firstLine
                }
                "spacing" -> {
                    c.twipsPt("before")?.let { before = it }
                    c.twipsPt("after")?.let { after = it }
                    val lv = c.w("line")?.toFloatOrNull()
                    if (lv != null) {
                        val r = c.w("lineRule") ?: "auto"
                        rule = r
                        line = if (r == "auto") lv / 240f else lv / 20f
                    }
                }
                "contextualSpacing" -> contextual = c.on()
                "keepNext" -> keepNext = c.on()
                "keepLines" -> keepLines = c.on()
                "pageBreakBefore" -> pbb = c.on()
                "widowControl" -> widow = c.on()
                "shd" -> shade = hexColor(c.w("fill"))
                "pBdr" -> borders = parseBorders(c)
                "numPr" -> {
                    c.kid("numId")?.w("val")?.toIntOrNull()?.let { numId = it }
                    c.kid("ilvl")?.w("val")?.toIntOrNull()?.let { ilvl = it }
                }
                "tabs" -> {
                    val list = ArrayList<TabStop>()
                    for (t in c.kids()) {
                        if (t.name != "tab") continue
                        val pos = t.twipsPt("pos") ?: continue
                        val kind = when (t.w("val")) {
                            "center" -> "center"
                            "right", "end" -> "right"
                            "decimal" -> "decimal"
                            "clear" -> "clear"
                            "bar", "num" -> "bar"
                            else -> "left"
                        }
                        val leader = when (t.w("leader")) {
                            "dot" -> "."
                            "hyphen" -> "-"
                            "underscore", "heavy" -> "_"
                            "middleDot" -> "\u00B7"
                            else -> ""
                        }
                        list.add(TabStop(pos, kind, leader))
                    }
                    tabs = list
                }
            }
        }
        return PProps(
            styleId, align, indL, indR, first, before, after, line, rule, contextual, keepNext,
            keepLines, pbb, widow, tabs, shade, borders, numId, ilvl,
        )
    }

    // ---------- numbering ----------

    private fun parseNumbering(root: Element) {
        for (e in root.kids()) {
            when (e.name) {
                "abstractNum" -> {
                    val id = e.w("abstractNumId")?.toIntOrNull() ?: continue
                    val levels = HashMap<Int, LvlDef>()
                    for (l in e.kids()) {
                        if (l.name != "lvl") continue
                        val ilvl = l.w("ilvl")?.toIntOrNull() ?: continue
                        levels[ilvl] = parseLvl(l)
                    }
                    abstractNums[id] = levels
                }
                "num" -> {
                    val id = e.w("numId")?.toIntOrNull() ?: continue
                    val abs = e.kid("abstractNumId")?.w("val")?.toIntOrNull() ?: continue
                    val starts = HashMap<Int, Int>()
                    val lvls = HashMap<Int, LvlDef>()
                    for (o in e.kids()) {
                        if (o.name != "lvlOverride") continue
                        val il = o.w("ilvl")?.toIntOrNull() ?: continue
                        o.kid("startOverride")?.w("val")?.toIntOrNull()?.let { starts[il] = it }
                        o.kid("lvl")?.let { lvls[il] = parseLvl(it) }
                    }
                    nums[id] = NumDef(abs, starts, lvls)
                }
            }
        }
    }

    private fun parseLvl(l: Element) = LvlDef(
        start = l.kid("start")?.w("val")?.toIntOrNull() ?: 1,
        fmt = l.kid("numFmt")?.w("val") ?: "decimal",
        text = l.kid("lvlText")?.w("val") ?: "",
        suff = l.kid("suff")?.w("val") ?: "tab",
        p = l.kid("pPr")?.let { parsePPr(it) },
        r = l.kid("rPr")?.let { parseRPr(it) },
    )

    private fun lvlDef(numId: Int, ilvl: Int): LvlDef? {
        val n = nums[numId] ?: return null
        return n.lvlOverrides[ilvl] ?: abstractNums[n.abstractId]?.get(ilvl)
    }

    private fun mapBullet(text: String): String {
        if (text.isEmpty()) return "\u2022"
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(
                when {
                    ch.code in 0xF000..0xF0FF -> when (ch.code) {
                        0xF0B7 -> '\u2022'
                        0xF0A7 -> '\u25AA'
                        0xF0A8 -> '\u25E6'
                        0xF0D8 -> '\u27A2'
                        0xF0FC -> '\u2713'
                        0xF076 -> '\u2756'
                        else -> '\u2022'
                    }
                    ch == 'o' -> '\u25E6'
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    private fun roman(n: Int): String {
        if (n <= 0 || n >= 4000) return n.toString()
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var x = n
        val sb = StringBuilder()
        for (i in v.indices) while (x >= v[i]) { sb.append(s[i]); x -= v[i] }
        return sb.toString()
    }

    private fun letters(n: Int, upper: Boolean): String {
        if (n <= 0) return n.toString()
        val sb = StringBuilder()
        var x = n
        while (x > 0) {
            x--
            sb.insert(0, ('a' + x % 26))
            x /= 26
        }
        return if (upper) sb.toString().uppercase() else sb.toString()
    }

    private fun formatNumber(v: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> letters(v, false)
        "upperLetter" -> letters(v, true)
        "lowerRoman" -> roman(v).lowercase()
        "upperRoman" -> roman(v)
        "decimalZero" -> v.toString().padStart(2, '0')
        "none" -> ""
        else -> v.toString()
    }

    private fun makeLabel(numId: Int, ilvl: Int, mark: RProps): ListLabel? {
        val num = nums[numId] ?: return null
        val d = lvlDef(numId, ilvl) ?: return null
        val cnt = counters.getOrPut(numId) { IntArray(9) { Int.MIN_VALUE } }
        val lv = ilvl.coerceIn(0, 8)
        fun startOf(l: Int) = num.startOverrides[l] ?: lvlDef(numId, l)?.start ?: 1
        if (cnt[lv] == Int.MIN_VALUE) cnt[lv] = startOf(lv) else cnt[lv]++
        for (l in lv + 1 until 9) cnt[l] = Int.MIN_VALUE

        val isBullet = d.fmt == "bullet"
        val text = if (isBullet) {
            mapBullet(d.text)
        } else {
            var t = d.text
            for (l in 0 until 9) {
                val token = "%${l + 1}"
                if (t.contains(token)) {
                    val value = if (cnt[l] == Int.MIN_VALUE) startOf(l) else cnt[l]
                    t = t.replace(token, formatNumber(value, lvlDef(numId, l)?.fmt ?: "decimal"))
                }
            }
            t
        }
        var r = mark
        d.r?.let { lr -> r = r.over(if (isBullet) lr.copy(font = null) else lr) }
        return ListLabel(text, r, d.suff)
    }

    // ---------- paragraphs and runs ----------

    private fun parseParagraph(p: Element): Pair<Para, SectProps?> {
        val pPr = p.kid("pPr")
        val direct = parsePPr(pPr)
        val sect = pPr?.kid("sectPr")?.let { parseSectPr(it) }
        val styleId = direct.styleId ?: defaultParaStyle

        // precedence: document defaults < table style < paragraph style < direct formatting
        var eff = docDefP.over(tblP).over(chainP(styleId))
        val numId = direct.numId ?: eff.numId
        val ilvl = (direct.ilvl ?: eff.ilvl ?: 0).coerceIn(0, 8)
        val hasNumbering = numId != null && numId > 0
        if (hasNumbering) lvlDef(numId!!, ilvl)?.p?.let { eff = eff.over(it) }
        eff = eff.over(direct)

        val runBase = docDefR.over(tblR).over(chainR(styleId))
        val mark = runBase.over(parseRPr(pPr?.kid("rPr")))
        val label = if (hasNumbering) makeLabel(numId!!, ilvl, mark) else null

        val inlines = ArrayList<Inline>()
        parseInlines(p, runBase, inlines, 0)
        return Para(styleId, eff.resolve(), mark, inlines, label) to sect
    }

    private fun parseInlines(parent: Element, base: RProps, out: MutableList<Inline>, depth: Int) {
        if (depth > 10) return
        for (c in parent.kids()) {
            when (c.name) {
                "r" -> parseRun(c, base, out)
                "fldSimple" -> {
                    val kind = fieldKind(c.w("instr") ?: "")
                    if (kind != null) out.add(FieldRun(kind, base.over(parseRPr(c.kid("r")?.kid("rPr")))))
                    else parseInlines(c, base, out, depth + 1)
                }
                "hyperlink", "smartTag", "ins", "moveTo", "customXml", "sdtContent" ->
                    parseInlines(c, base, out, depth + 1)
                "sdt" -> c.kid("sdtContent")?.let { parseInlines(it, base, out, depth + 1) }
                "AlternateContent" -> {
                    val choice = c.kid("Choice") ?: c.kid("Fallback")
                    if (choice != null) parseInlines(choice, base, out, depth + 1)
                }
            }
        }
    }

    private fun parseRun(r: Element, base: RProps, out: MutableList<Inline>) {
        val rPr = r.kid("rPr")
        var rp = base
        rPr?.kid("rStyle")?.w("val")?.let { rp = rp.over(chainR(it)) }
        rp = rp.over(parseRPr(rPr))
        if (rp.vanish == true) return
        runChildren(r, rp, out, 0)
    }

    private fun fieldKind(instr: String): String? =
        when (instr.trim().substringBefore(' ').uppercase()) {
            "PAGE" -> "page"
            "NUMPAGES", "SECTIONPAGES" -> "numpages"
            else -> null
        }

    /** True while inside a field's instruction, or inside the cached result of PAGE/NUMPAGES. */
    private fun suppressed(): Boolean = fieldStack.any { it.inInstr || it.special }

    private fun runChildren(r: Element, rp: RProps, out: MutableList<Inline>, depth: Int) {
        if (depth > 6) return
        for (c in r.kids()) {
            when (c.name) {
                "fldChar" -> when (c.w("fldCharType")) {
                    "begin" -> fieldStack.add(FieldCtx())
                    "separate" -> fieldStack.lastOrNull()?.let { f ->
                        f.inInstr = false
                        val kind = fieldKind(f.instr.toString())
                        if (kind != null) {
                            f.special = true
                            out.add(FieldRun(kind, rp))
                        }
                    }
                    "end" -> if (fieldStack.isNotEmpty()) fieldStack.removeAt(fieldStack.size - 1)
                }
                "instrText" -> fieldStack.lastOrNull()?.let { if (it.inInstr) it.instr.append(c.textContent) }
                else -> if (!suppressed()) runChild(c, rp, out, depth)
            }
        }
    }

    private fun runChild(c: Element, rp: RProps, out: MutableList<Inline>, depth: Int) {
        when (c.name) {
            "t" -> {
                val t = c.textContent
                if (t.isNotEmpty()) out.add(TextRun(t, rp))
            }
            "tab" -> out.add(TabRun(rp))
            "br" -> out.add(
                BreakRun(
                    when (c.w("type")) {
                        "page" -> "page"
                        "column" -> "column"
                        else -> "line"
                    }, rp
                )
            )
            "cr" -> out.add(BreakRun("line", rp))
            "noBreakHyphen" -> out.add(TextRun("-", rp))
            "drawing" -> parseDrawing(c)?.let { out.add(it) }
            "AlternateContent" -> {
                val choice = c.kid("Choice") ?: c.kid("Fallback")
                if (choice != null) runChildren(choice, rp, out, depth + 1)
            }
        }
    }

    private fun parseDrawing(d: Element): ImageRun? {
        val holder = d.kids().firstOrNull { it.name == "inline" || it.name == "anchor" } ?: return null
        if (holder.name == "anchor" && holder.getAttribute("behindDoc") == "1") return null
        val ext = holder.kid("extent")
        val cx = ext?.getAttribute("cx")?.toLongOrNull() ?: 0L
        val cy = ext?.getAttribute("cy")?.toLongOrNull() ?: 0L
        val blip = findDescendant(holder, "blip") ?: return null
        val rid = blip.getAttributeNS(R_NS, "embed").ifEmpty { blip.getAttributeNS(R_NS, "link") }
        val rel = rels[rid] ?: return null
        if (rel.external) return null
        val w = if (cx > 0) cx / 12700f else 100f
        val h = if (cy > 0) cy / 12700f else 100f
        return ImageRun(rel.target, w, h)
    }

    // ---------- tables ----------

    private fun parseTable(t: Element, depth: Int): Tbl {
        val tblPr = t.kid("tblPr")
        val styleId = tblPr?.kid("tblStyle")?.w("val") ?: defaultTableStyle
        val (styleBorders, styleMar) = chainTable(styleId)
        val borders = styleBorders.over(tblPr?.kid("tblBorders")?.let { parseBorders(it) })
        val direct = tblPr?.kid("tblCellMar")?.let { parseMargins(it) }
        fun mar(i: Int, fallback: Float): Float {
            val d = direct?.get(i)
            if (d != null && !d.isNaN()) return d
            val s = styleMar?.get(i)
            if (s != null && !s.isNaN()) return s
            return fallback
        }

        val savedP = tblP
        val savedR = tblR
        tblP = chainP(styleId)
        tblR = chainR(styleId)

        val grid = ArrayList<Float>()
        t.kid("tblGrid")?.kids()?.forEach { g ->
            if (g.name == "gridCol") grid.add(g.twipsPt("w") ?: 0f)
        }

        val rows = ArrayList<Row>()
        for (tr in t.kids()) {
            if (tr.name != "tr") continue
            val trPr = tr.kid("trPr")
            val hEl = trPr?.kid("trHeight")
            val cells = ArrayList<Cell>()
            for (tc in tr.kids()) {
                if (tc.name != "tc") continue
                val tcPr = tc.kid("tcPr")
                val vm = tcPr?.kid("vMerge")
                val blocks = ArrayList<Block>()
                fun walk(parent: Element, d: Int) {
                    for (e in parent.kids()) {
                        when (e.name) {
                            "p" -> blocks.add(parseParagraph(e).first)
                            "tbl" -> if (depth < 4) blocks.add(parseTable(e, depth + 1))
                            "sdt" -> e.kid("sdtContent")?.let { if (d < 6) walk(it, d + 1) }
                        }
                    }
                }
                walk(tc, 0)
                cells.add(
                    Cell(
                        blocks = blocks,
                        gridSpan = tcPr?.kid("gridSpan")?.w("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                        vMerge = when {
                            vm == null -> 0
                            vm.w("val") == "restart" -> 1
                            else -> 2
                        },
                        borders = tcPr?.kid("tcBorders")?.let { parseBorders(it) } ?: Borders.NONE,
                        shade = tcPr?.kid("shd")?.w("fill")?.let { hexColor(it) },
                        vAlign = tcPr?.kid("vAlign")?.w("val") ?: "top",
                    )
                )
            }
            rows.add(
                Row(
                    cells = cells,
                    heightPt = hEl?.twipsPt("val"),
                    exactHeight = hEl?.w("hRule") == "exact",
                    isHeader = trPr?.kid("tblHeader") != null,
                )
            )
        }

        tblP = savedP
        tblR = savedR
        return Tbl(
            grid = grid,
            rows = rows,
            borders = borders,
            marginLeft = mar(1, 5.4f),
            marginRight = mar(3, 5.4f),
            marginTop = mar(0, 0f),
            marginBottom = mar(2, 0f),
            indent = tblPr?.kid("tblInd")?.twipsPt("w") ?: 0f,
            align = tblPr?.kid("jc")?.w("val") ?: "left",
        )
    }
}
