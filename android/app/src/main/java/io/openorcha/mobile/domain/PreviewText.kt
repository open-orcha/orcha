package io.openorcha.mobile.domain

/* The collapsed preview of a plan or a result on the task page cards (parity rows 441 and 442).
   The preview is inline text, so block Markdown marks would show as raw characters. The full
   review sheet keeps the formatted Markdown. */

object PreviewText {
    /**
     * Drops a heading mark: 1 to 6 "#" and a space. "#42 is fixed" stays. A table shows its cell text without pipes, the cells
     * joined by " · ", and its rule line ("|---|---|") is dropped. A table is found with the
     * same rule as the review sheet (MarkdownLite): a line with a pipe over a rule line, then
     * the following lines that have a pipe. Other lines with a pipe stay as they are.
     */
    fun clean(body: String): String {
        val lines = body.lines()
        val out = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val next = lines.getOrNull(i + 1)
            if (line.contains("|") && next != null && MarkdownLite.DELIM_ROW.matches(next)) {
                out.add(cells(line))
                var j = i + 2
                while (j < lines.size && lines[j].contains("|") && lines[j].isNotBlank()) {
                    out.add(cells(lines[j]))
                    j++
                }
                i = j
            } else {
                out.add(HEADING.replace(line.trimStart(), ""))
                i++
            }
        }
        return out.joinToString("\n")
    }

    private val HEADING = Regex("^#{1,6}(\\s+|$)")

    private fun cells(line: String): String =
        MarkdownLite.splitRow(HEADING.replace(line.trimStart(), "")).filter { it.isNotEmpty() }.joinToString(" · ")
}
