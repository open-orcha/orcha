package io.openorcha.mobile.domain

/* The collapsed preview of a plan or a result on the task page cards (parity rows 441 and 442).
   The preview is inline text, so block Markdown marks would show as raw characters. The full
   review sheet keeps the formatted Markdown. */

object PreviewText {
    private val TABLE_RULE = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?$")

    /**
     * Drops leading "#" heading marks. A table line shows its cell text without pipes, the cells
     * joined by " · ". The "|---|---|" rule line under a table header is dropped.
     */
    fun clean(body: String): String = body.lines().mapNotNull { raw ->
        val line = raw.trimStart().trimStart('#').trimStart()
        val trimmed = line.trimEnd()
        when {
            trimmed.startsWith("|") && TABLE_RULE.matches(trimmed) -> null
            trimmed.startsWith("|") -> trimmed.removePrefix("|").removeSuffix("|")
                .split("|").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")
            else -> line
        }
    }.joinToString("\n")
}
