package io.openorcha.mobile

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** README, "Product name": a text that a person reads says Embodent, never Orcha. */
class ProductNameTest {
    private val quoted = Regex(""""(?:[^"\\]|\\.)*"""")
    /** The name as a word. A header (X-Orcha-…) and the theme object (Orcha.palette) are code names. */
    private val name = Regex("""(?<!-)\bOrcha\b(?!-)(?!\.[a-z])""")

    @Test fun noTextOnScreenCallsTheProductOrcha() {
        val code = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(code.size > 100, "the sources are here")
        val found = code.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val text = line.trim()
                val comment = text.startsWith("//") || text.startsWith("*") || text.startsWith("/*")
                "${file.name}:${i + 1} $text".takeIf { !comment && quoted.findAll(line).any { name.containsMatchIn(it.value) } }
            }
        } + File("src/main/res").walkTopDown().filter { it.extension == "xml" }.flatMap { file ->
            Regex(">([^<]*)<").findAll(file.readText()).filter { name.containsMatchIn(it.groupValues[1]) }.map { "${file.name} ${it.value}" }
        }
        assertEquals(emptyList(), found)
    }
}
