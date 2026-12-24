package app.litereader.docx

/**
 * Maps the font names found in Word files onto the bundled metric-compatible fonts
 * (see tools/make-fonts.py). "Metric-compatible" means every glyph has the same width as
 * the Microsoft original, so lines break exactly where they do in Word.
 *
 * Fonts with no bundled twin are mapped to the closest one by style; their widths will
 * differ slightly from Word.
 */
object FontMap {

    private val CALIBRI = setOf(
        "calibri", "calibri light", "candara", "corbel", "segoe ui", "segoe ui light", "segoe ui semibold",
        "trebuchet ms", "gill sans mt", "franklin gothic book", "lucida sans", "carlito",
    )
    private val CAMBRIA = setOf("cambria", "cambria math", "constantia", "caladea")
    private val ARIAL = setOf(
        "arial", "arial narrow", "arial black", "helvetica", "verdana", "tahoma", "microsoft sans serif",
        "century gothic", "impact", "comic sans ms", "liberation sans",
    )
    private val TIMES = setOf(
        "times new roman", "times", "georgia", "garamond", "book antiqua", "palatino linotype", "palatino",
        "bookman old style", "century schoolbook", "baskerville old face", "liberation serif",
    )
    private val COURIER = setOf(
        "courier new", "courier", "consolas", "lucida console", "monaco", "andale mono", "liberation mono",
    )

    /** One of "calibri", "cambria", "arial", "times", "courier". */
    fun key(family: String): String {
        val f = family.lowercase().trim()
        return when {
            f in CALIBRI -> "calibri"
            f in CAMBRIA -> "cambria"
            f in ARIAL -> "arial"
            f in TIMES -> "times"
            f in COURIER -> "courier"
            "mono" in f || "courier" in f || "consol" in f || "typewriter" in f -> "courier"
            "sans" in f || "gothic" in f || "grotesk" in f -> "arial"
            "serif" in f || "roman" in f || "mincho" in f || "song" in f -> "times"
            else -> "calibri"
        }
    }

    /** File name inside assets/fonts for a family and style. */
    fun fileName(family: String, bold: Boolean, italic: Boolean): String {
        val style = when {
            bold && italic -> "bolditalic"
            bold -> "bold"
            italic -> "italic"
            else -> "regular"
        }
        return "${key(family)}_metric_$style.ttf"
    }
}
