package io.openorcha.mobile.domain

/**
 * The portal's safe inline-markdown subset (web `format.ts` `mdText`), as a pure
 * block/span parser — GitHub issue/PR bodies lean on exactly these forms. Rule
 * parity, in the web's application order: fenced code blocks, inline code, pipe
 * tables, `[named](links)`, bare URLs (trailing `)].,;:!?` stay outside the link),
 * `**`/`__` bold, `*`/`_` italics, 1–6 `#` headings (5 and 6 read as 4), `---` rules,
 * task-list items before the generic bullet rule, `-`/`*`/`+` bullets, and `1.`/`1)`
 * ordered items; two spaces before a list item nest it one step (iOS `ChatMarkdown`).
 * Anything else stays literal text — no HTML, no surprises.
 * Rendering lives in `ui/components/MarkdownText.kt`.
 */

/** One run of inline text with its formatting; [link] is an absolute http(s) URL or a portal path (`/tasks?task=…`). */
data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
)

sealed class MdBlock {
    data class Code(val text: String) : MdBlock()
    data class Table(val header: List<String>, val aligns: List<String>, val rows: List<List<String>>) : MdBlock()
    /** [level] is 1 to 4. */
    data class Heading(val spans: List<MdSpan>, val level: Int = 1) : MdBlock()
    data class Task(val checked: Boolean, val spans: List<MdSpan>, val depth: Int = 0) : MdBlock()
    data class Bullet(val spans: List<MdSpan>, val depth: Int = 0) : MdBlock()
    data class Ordered(val num: String, val spans: List<MdSpan>, val depth: Int = 0) : MdBlock()
    object Rule : MdBlock()
    data class Para(val spans: List<MdSpan>) : MdBlock()
}

object MarkdownLite {

    private val FENCE = Regex("```[^\n`]*\n?([\\s\\S]*?)```")
    private val HEADING = Regex("^ {0,3}(#{1,6})\\s+(.+)$")
    private val RULE = Regex("^ {0,3}(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val TASK = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s+(.+)$")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.+)$")
    private val ORDERED = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.+)$")
    internal val DELIM_ROW = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)+\\|?\\s*$")
    private val URL = Regex("https?://[^\\s\u0000]+")
    /** `[words](address)`, with one level of brackets in each part and an optional "title"; a leading `!` is an image. */
    private val NAMED_LINK = Regex(
        "!?\\[((?:[^\\[\\]\n]++|\\[[^\\[\\]\n]*+])++)]\\(\\s*<?((?:[^\\s()<>]++|\\([^\\s()]*+\\))++)>?(?:\\s+\"[^\"\n]*\")?\\s*\\)",
    )
    /** An image in the words of a link (a badge): only its own words show. */
    private val IMAGE = Regex("!\\[([^\\[\\]\n]*+)]\\((?:[^\\s()]++|\\([^\\s()]*+\\))*+(?:\\s+\"[^\"\n]*\")?\\s*\\)")
    private val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val TRAIL = Regex("[)\\].,;:!?]+$")
    private val CODE_SPAN = Regex("`([^`\n]+)`")
    private val BOLD_STAR = Regex("\\*\\*(?!\\s)([^\n]+?)\\*\\*")
    private val BOLD_UNDER = Regex("__(?!\\s)([^\n_]+?)__")
    private val EM_STAR = Regex("(^|[^*])\\*(?!\\s)([^*\n]+?)\\*(?!\\*)")
    private val EM_UNDER = Regex("(^|[^_\\w])_(?!\\s)([^_\n]+?)_(?![\\w_])")

    fun parse(source: String): List<MdBlock> {
        // GitHub keeps the browser's \r\n line ends.
        val src = source.replace("\r\n", "\n")
        val blocks = mutableListOf<MdBlock>()
        var last = 0
        for (m in FENCE.findAll(src)) {
            parseLines(src.substring(last, m.range.first), blocks)
            blocks.add(MdBlock.Code(m.groupValues[1].trimEnd('\n')))
            last = m.range.last + 1
        }
        parseLines(src.substring(last), blocks)
        return blocks
    }

    private fun parseLines(chunk: String, out: MutableList<MdBlock>) {
        val lines = chunk.split("\n")
        var i = 0
        val para = StringBuilder()
        fun flushPara() {
            val text = para.toString().trim('\n')
            para.clear()
            // Blank-line-separated paragraphs; keep single newlines inside one Para
            // (the web renders them as line breaks in pre-wrap contexts).
            text.split(Regex("\n{2,}")).forEach { part ->
                if (part.isNotBlank()) out.add(MdBlock.Para(inline(part)))
            }
        }
        while (i < lines.size) {
            val line = lines[i]
            val next = lines.getOrNull(i + 1)
            when {
                line.contains("|") && next != null && DELIM_ROW.matches(next) -> {
                    flushPara()
                    val header = splitRow(line)
                    val aligns = splitRow(next).map { c ->
                        val l = c.startsWith(":"); val r = c.endsWith(":")
                        if (l && r) "center" else if (r) "right" else if (l) "left" else ""
                    }
                    val rows = mutableListOf<List<String>>()
                    var j = i + 2
                    while (j < lines.size && lines[j].contains("|") && lines[j].isNotBlank()) {
                        val cells = splitRow(lines[j])
                        rows.add(header.indices.map { k -> cells.getOrElse(k) { "" } })
                        j++
                    }
                    out.add(MdBlock.Table(header, aligns, rows))
                    i = j
                }
                TASK.matches(line) -> {
                    flushPara()
                    val m = TASK.find(line)!!
                    out.add(MdBlock.Task(m.groupValues[2].equals("x", ignoreCase = true), inline(m.groupValues[3]), depth(m)))
                    i++
                }
                HEADING.matches(line) -> {
                    flushPara()
                    val m = HEADING.find(line)!!
                    out.add(MdBlock.Heading(inline(m.groupValues[2].trim()), minOf(m.groupValues[1].length, 4)))
                    i++
                }
                RULE.matches(line) -> {
                    flushPara()
                    out.add(MdBlock.Rule)
                    i++
                }
                BULLET.matches(line) -> {
                    flushPara()
                    val m = BULLET.find(line)!!
                    out.add(MdBlock.Bullet(inline(m.groupValues[2]), depth(m)))
                    i++
                }
                ORDERED.matches(line) -> {
                    flushPara()
                    val m = ORDERED.find(line)!!
                    out.add(MdBlock.Ordered(m.groupValues[2], inline(m.groupValues[3]), depth(m)))
                    i++
                }
                else -> {
                    para.append(line).append('\n')
                    i++
                }
            }
        }
        flushPara()
    }

    /** Two spaces (or one tab) before a list marker nest the item one step. */
    private fun depth(item: MatchResult): Int = item.groupValues[1].replace("\t", "  ").length / 2

    internal fun splitRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    private const val Z = '\u0000'
    private val MARKER = Regex("\u0000(\\d+)\u0000")

    /**
     * Inline pass with the web's PLACEHOLDER technique: code spans and links are
     * stashed and replaced by `\u0000N\u0000` tokens BEFORE the bold/italic regexes
     * run over the whole line — so `**`…`**` wrapping a code span still bolds
     * (segment-splitting broke that: the opening and closing `**` landed in
     * different segments and never paired, leaving literal asterisks — the visible
     * iOS/Android formatting difference).
     */
    fun inline(text: String): List<MdSpan> {
        val stash = mutableListOf<List<MdSpan>>()
        var s = CODE_SPAN.replace(text) { m ->
            stash.add(listOf(MdSpan(m.groupValues[1], code = true)))
            "$Z${stash.size - 1}$Z"
        }
        s = NAMED_LINK.replace(s) { m ->
            val url = m.groupValues[2]
            // Only web and portal addresses open; any other link shows its words (iOS opens http(s) only).
            val link = url.takeIf { it.startsWith("/") || WEB.containsMatchIn(it) }
            stash.add(expand(IMAGE.replace(m.groupValues[1], "$1"), stash).map { it.copy(link = link) })
            "$Z${stash.size - 1}$Z"
        }
        s = URL.replace(s) { m ->
            var url = m.value
            var tail = ""
            TRAIL.find(url)?.let { t -> tail = t.value; url = url.dropLast(t.value.length) }
            stash.add(listOf(MdSpan(url, link = url)))
            "$Z${stash.size - 1}$Z$tail"
        }
        return expand(s, stash)
    }

    /** Styles [text] and puts the stashed code spans and links back. */
    private fun expand(text: String, stash: List<List<MdSpan>>): List<MdSpan> {
        val runs = mutableListOf<MdSpan>()
        stylePass(text, runs)
        // Expand markers, inheriting the surrounding run's bold/italic (a code chip
        // inside a bold sentence renders bold, matching the web's <strong><code>).
        val out = mutableListOf<MdSpan>()
        for (run in runs) {
            var last = 0
            for (m in MARKER.findAll(run.text)) {
                if (m.range.first > last) out.add(run.copy(text = run.text.substring(last, m.range.first)))
                stash.getOrNull(m.groupValues[1].toInt()).orEmpty().forEach { stashed ->
                    out.add(stashed.copy(bold = stashed.bold || run.bold, italic = stashed.italic || run.italic))
                }
                last = m.range.last + 1
            }
            if (last < run.text.length) out.add(run.copy(text = run.text.substring(last)))
        }
        return out.filter { it.text.isNotEmpty() }
    }

    /** Bold then italics, web regex parity. */
    private fun stylePass(text: String, out: MutableList<MdSpan>) {
        var last = 0
        val bolds = (BOLD_STAR.findAll(text) + BOLD_UNDER.findAll(text)).sortedBy { it.range.first }
        for (m in bolds) {
            if (m.range.first < last) continue
            if (m.range.first > last) italicPass(text.substring(last, m.range.first), out)
            out.add(MdSpan(m.groupValues[1], bold = true))
            last = m.range.last + 1
        }
        if (last < text.length) italicPass(text.substring(last), out)
    }

    private fun italicPass(text: String, out: MutableList<MdSpan>) {
        var last = 0
        val ems = (EM_STAR.findAll(text) + EM_UNDER.findAll(text)).sortedBy { it.range.first }
        for (m in ems) {
            if (m.range.first < last) continue
            val lead = m.groupValues[1]
            val leadEnd = m.range.first + lead.length
            if (leadEnd > last) out.add(MdSpan(text.substring(last, leadEnd)))
            out.add(MdSpan(m.groupValues[2], italic = true))
            last = m.range.last + 1
        }
        if (last < text.length) out.add(MdSpan(text.substring(last)))
    }
}
