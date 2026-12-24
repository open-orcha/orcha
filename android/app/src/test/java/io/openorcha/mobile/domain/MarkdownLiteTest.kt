package io.openorcha.mobile.domain

/** Rule-parity tests against the web's `mdText` (format.ts) — same forms, same order. */

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MarkdownLiteTest {

    @Test
    fun fencedCodeBlockIsOpaque() {
        val blocks = MarkdownLite.parse("before\n```kotlin\nval **x** = 1\n```\nafter")
        assertEquals(3, blocks.size)
        assertIs<MdBlock.Para>(blocks[0])
        val code = assertIs<MdBlock.Code>(blocks[1])
        assertEquals("val **x** = 1", code.text)
        assertIs<MdBlock.Para>(blocks[2])
    }

    @Test
    fun headingLevelsOneToSix() {
        val blocks = MarkdownLite.parse("# One\n## Summary\n### Three\n#### Four\n##### Five\n###### Six\n####### no")
        val headings = blocks.filterIsInstance<MdBlock.Heading>()
        assertEquals(listOf("One", "Summary", "Three", "Four", "Five", "Six"), headings.map { it.spans.single().text })
        assertEquals(listOf(1, 2, 3, 4, 4, 4), headings.map { it.level })
        assertIs<MdBlock.Para>(blocks.last())
    }

    @Test
    fun rulesAreNotText() {
        val blocks = MarkdownLite.parse("above\n---\nbelow\n***\n_____\n--\n- item")
        assertEquals(3, blocks.count { it == MdBlock.Rule })
        assertEquals(listOf("above", "below", "--"), blocks.filterIsInstance<MdBlock.Para>().map { it.spans.single().text })
        assertIs<MdBlock.Bullet>(blocks.last())
    }

    @Test
    fun listItemsKeepTheirDepth() {
        val blocks = MarkdownLite.parse("- a\n  - b\n    1. c\n\t* d\n + e\n  - [x] f\n1234. g")
        assertEquals(listOf(0, 1, 1, 0), blocks.filterIsInstance<MdBlock.Bullet>().map { it.depth })
        assertEquals(listOf(2 to "1", 0 to "1234"), blocks.filterIsInstance<MdBlock.Ordered>().map { it.depth to it.num })
        assertEquals(1, assertIs<MdBlock.Task>(blocks[5]).depth)
    }

    @Test
    fun namedLinkShowsItsWords() {
        val spans = MarkdownLite.inline("See [the plan](https://example.com/plan) now.")
        assertEquals("See the plan now.", spans.joinToString("") { it.text })
        assertEquals("https://example.com/plan", spans.single { it.link != null }.link)
    }

    @Test
    fun namedLinkForms() {
        fun link(src: String) = MarkdownLite.inline(src).filter { it.link != null }.map { it.text to it.link }
        assertEquals(listOf("wiki" to "https://a.org/X_(y)"), link("[wiki](https://a.org/X_(y))"))
        assertEquals(listOf("t" to "https://a.org"), link("[t](<https://a.org> \"A title\")"))
        assertEquals(listOf("[1] note" to "https://a.org"), link("[[1] note](https://a.org)"))
        assertEquals(listOf("task" to "/tasks?task=abc"), link("[task](/tasks?task=abc)"))
        assertEquals(listOf("shot" to "https://a.org/s.png"), link("![shot](https://a.org/s.png)"))
        assertEquals(listOf("a" to "https://a.org", "b" to "HTTPS://b.org"), link("[a](https://a.org), [b](HTTPS://b.org)"))
        // An address in the words of a link belongs to that link.
        assertEquals(listOf("https://a.org" to "https://b.org"), link("[https://a.org](https://b.org)"))
    }

    @Test
    fun namedLinkKeepsStyles() {
        val inside = MarkdownLite.inline("[run **now** with `up`](https://a.org)")
        assertTrue(inside.all { it.link == "https://a.org" })
        assertEquals("now", inside.single { it.bold }.text)
        assertEquals("up", inside.single { it.code }.text)
        val around = MarkdownLite.inline("**read [this](https://a.org) first**")
        assertEquals("read this first", around.joinToString("") { it.text })
        assertTrue(around.all { it.bold })
    }

    @Test
    fun otherAddressesAreWordsOnly() {
        listOf("javascript:alert(1)", "src/app.kt", "mailto:a@b.c", "orcha://qa/1").forEach { address ->
            val spans = MarkdownLite.inline("open [it]($address) here")
            assertEquals("open it here", spans.joinToString("") { it.text }, address)
            assertTrue(spans.none { it.link != null }, address)
        }
    }

    @Test
    fun codeAndBrokenLinksStayLiteral() {
        val code = MarkdownLite.inline("`[a](https://a.org)`").single()
        assertEquals("[a](https://a.org)", code.text)
        assertEquals("a[0](x y) [open", MarkdownLite.inline("a[0](x y) [open").joinToString("") { it.text })
    }

    /** A badge is an image inside a link: the image's words are the words of the link (iOS). */
    @Test
    fun aBadgeShowsItsWords() {
        val badge = MarkdownLite.inline("[![CI](https://img.org/x.svg)](https://ci.org) is green").first()
        assertEquals("CI", badge.text)
        assertEquals("https://ci.org", badge.link)
        val mixed = MarkdownLite.inline("[see ![the *new* logo](/logo.png \"Logo\") here](https://a.org)")
        assertEquals("see the new logo here", mixed.joinToString("") { it.text })
        assertTrue(mixed.all { it.link == "https://a.org" })
    }

    /** GitHub text that was written in the browser has \r\n line ends. */
    @Test
    fun browserLineEndsReadTheSame() {
        val src = "## What was broken\nThe build.\n\n1. first\n- [x] done\n  - two\n---\n```sh\norcha up\nls\n```\n| a | b |\n|---|---|\n| 1 | 2 |"
        val blocks = MarkdownLite.parse(src)
        assertIs<MdBlock.Heading>(blocks[0])
        assertEquals(8, blocks.size)
        assertEquals(blocks, MarkdownLite.parse(src.replace("\n", "\r\n")))
    }

    /** A long reply with unclosed brackets must not stop the screen. */
    @Test
    fun longTextWithOpenBracketsIsQuick() {
        val src = "[" + "word (x ".repeat(4_000)
        assertEquals(src, MarkdownLite.inline(src).joinToString("") { it.text })
    }

    @Test
    fun taskItemsBeforeBulletRule() {
        val blocks = MarkdownLite.parse("- [x] done thing\n- [ ] open thing\n- plain bullet")
        assertEquals(true, assertIs<MdBlock.Task>(blocks[0]).checked)
        assertEquals(false, assertIs<MdBlock.Task>(blocks[1]).checked)
        assertIs<MdBlock.Bullet>(blocks[2])
    }

    @Test
    fun orderedItemsDotAndParen() {
        val blocks = MarkdownLite.parse("1. first\n2) second")
        assertEquals("1", assertIs<MdBlock.Ordered>(blocks[0]).num)
        assertEquals("2", assertIs<MdBlock.Ordered>(blocks[1]).num)
    }

    @Test
    fun inlineCodeBoldAndItalics() {
        val spans = MarkdownLite.inline("run `orcha up` then **verify** the *result*")
        assertTrue(spans.any { it.code && it.text == "orcha up" })
        assertTrue(spans.any { it.bold && it.text == "verify" })
        assertTrue(spans.any { it.italic && it.text == "result" })
    }

    @Test
    fun boldWrappingCodeSpanStillBolds() {
        // The iOS/Android formatting difference: **`path` — words.** must bold the
        // whole run, code chip included (web stashes code behind placeholders first).
        val spans = MarkdownLite.inline("**`scripts/dev-stack.sh` — a real fix, not docs.**")
        val code = spans.first { it.code }
        assertEquals("scripts/dev-stack.sh", code.text)
        assertTrue(code.bold)
        assertTrue(spans.last().bold)
        assertTrue(spans.none { it.text.contains("**") })
    }

    @Test
    fun boldInsideCodeStaysLiteral() {
        val spans = MarkdownLite.inline("`**not bold**`")
        val code = spans.single()
        assertTrue(code.code)
        assertEquals("**not bold**", code.text)
    }

    @Test
    fun linkKeepsTrailingPunctuationOutside() {
        val spans = MarkdownLite.inline("see https://example.com/x).")
        val link = spans.first { it.link != null }
        assertEquals("https://example.com/x", link.link)
        assertTrue(spans.last().text.endsWith(")."))
    }

    @Test
    fun pipeTableParses() {
        val blocks = MarkdownLite.parse("| a | b |\n|---|---:|\n| 1 | 2 |\n| 3 | 4 |")
        val t = assertIs<MdBlock.Table>(blocks.single())
        assertEquals(listOf("a", "b"), t.header)
        assertEquals(listOf("", "right"), t.aligns)
        assertEquals(2, t.rows.size)
        assertEquals(listOf("3", "4"), t.rows[1])
    }

    @Test
    fun underscoreInsideWordIsNotItalics() {
        val spans = MarkdownLite.inline("api_image_digest stays literal")
        assertTrue(spans.none { it.italic })
        assertEquals("api_image_digest stays literal", spans.joinToString("") { it.text })
    }

    @Test
    fun blankLineSeparatesParagraphs() {
        val blocks = MarkdownLite.parse("first para\n\nsecond para")
        assertEquals(2, blocks.size)
        blocks.forEach { assertIs<MdBlock.Para>(it) }
    }
}
