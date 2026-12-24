package app.litereader.docx

/* The parsed document: styles are already applied, so layout never has to look them up. */

sealed interface Inline

class TextRun(val text: String, val r: RProps) : Inline
class TabRun(val r: RProps) : Inline
class BreakRun(val kind: String, val r: RProps) : Inline // "line" | "page" | "column"
class ImageRun(val path: String, val widthPt: Float, val heightPt: Float) : Inline
/** A PAGE or NUMPAGES field: [kind] is "page" or "numpages". */
class FieldRun(val kind: String, val r: RProps) : Inline

sealed interface Block

class ListLabel(val text: String, val r: RProps, val suffix: String)

class Para(
    val styleId: String?,
    val p: PP,
    /** Fully resolved run properties of the paragraph mark; sizes empty paragraphs. */
    val mark: RProps,
    val inlines: List<Inline>,
    val label: ListLabel?,
) : Block

class Cell(
    val blocks: List<Block>,
    val gridSpan: Int,
    /** 0 = none, 1 = starts a vertical merge, 2 = continues one. */
    val vMerge: Int,
    val borders: Borders,
    val shade: Int?,
    val vAlign: String,
)

class Row(
    val cells: List<Cell>,
    val heightPt: Float?,
    val exactHeight: Boolean,
    val isHeader: Boolean,
)

class Tbl(
    val grid: List<Float>,
    val rows: List<Row>,
    val borders: Borders,
    val marginLeft: Float,
    val marginRight: Float,
    val marginTop: Float,
    val marginBottom: Float,
    val indent: Float,
    val align: String,
) : Block

class SectProps(
    val pageW: Float,
    val pageH: Float,
    val marTop: Float,
    val marBottom: Float,
    val marLeft: Float,
    val marRight: Float,
    /** "nextPage" (default) or "continuous" */
    val type: String,
    val header: List<Block>? = null,
    val headerFirst: List<Block>? = null,
    val footer: List<Block>? = null,
    val footerFirst: List<Block>? = null,
    /** "different first page" */
    val titlePg: Boolean = false,
    val headerDist: Float = 36f,
    val footerDist: Float = 36f,
) {
    /** Word: a section without its own header/footer shows the previous section's. */
    fun inheritFrom(prev: SectProps) = SectProps(
        pageW, pageH, marTop, marBottom, marLeft, marRight, type,
        header ?: prev.header, headerFirst ?: prev.headerFirst,
        footer ?: prev.footer, footerFirst ?: prev.footerFirst,
        titlePg, headerDist, footerDist,
    )
}

class Section(val props: SectProps, val blocks: List<Block>)

class DocxDocument(
    val sections: List<Section>,
    val defaultTabPt: Float,
    val title: String?,
    /** Word compatibility mode (15 = Word 2013+). Older files position tables differently. */
    val compatMode: Int,
)
