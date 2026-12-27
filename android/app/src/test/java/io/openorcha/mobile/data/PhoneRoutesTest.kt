package io.openorcha.mobile.data

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The computer answers a paired phone only on the routes of phone_routes.py: every call of the app must be one of them. */
class PhoneRoutesTest {
    private val hole = "{}"

    /** Route template → methods, with one name for every id. */
    private val open: Map<String, Set<String>> =
        File("../../orcha-cli/orcha_cli/templates/portal/portal_backend/phone_routes.py").readLines()
            .mapNotNull { Regex("""^([A-Z,]+) (/api/\S+)$""").find(it)?.destructured }
            .associate { (methods, path) -> path.replace(Regex("""\{[^}]+\}"""), hole) to methods.split(",").toSet() }

    private fun template(literal: String) = literal
        .replace(Regex("""\$\{[^{}]*\{[^{}]*\}[^{}]*\}"""), "").replace(Regex("""^\$\{baseUrl[^}]*\}|^\${'$'}baseUrl"""), "")
        .replace(Regex("""\$\{[^}]*\}|\${'$'}[A-Za-z]+"""), hole).substringBefore("?").trimEnd('/').replace("{}{}", hole)
        .replace(Regex("""(?<=[a-z])\{\}$"""), "") // a query that a variable adds at the end

    @Test fun everyCallOfTheAppIsOpenForAPairedPhone() {
        val calls = sortedMapOf<String, MutableSet<String>>()
        fun call(path: String, method: String? = null) { calls.getOrPut(template(path)) { sortedSetOf() }.apply { method?.let(::add) } }
        val sources = File("src/main/java/io/openorcha/mobile/data").listFiles()!!.filter { it.extension == "kt" && it.name !in setOf("PairedLinks.kt", "PhonePairing.kt") }
        val paths = File("src/main/java/io/openorcha/mobile").walk().filter { it.extension == "kt" }.map { it.readText() }.joinToString("\n")
        val comment = Regex("""^[ \t]*/\*.*?\*/""", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL))
        for (source in sources) for (line in source.readText().replace(comment, "").lines()) {
            if ('"' !in line.substringBefore("/api/")) continue
            val verb = Regex("""(?:client|transport)\.(?:prepare)?(get|put|post|patch|delete)\(|(post|patch)Json\(|"(PUT|POST)", """, RegexOption.IGNORE_CASE).find(line)
                ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.uppercase()
            Regex("""(?:/api/(?:[^"\\$]|\$\{(?:[^{}"]|"[^"]*")*\}|\$)*)""").findAll(line).forEach { found ->
                if (!found.value.endsWith("/\$action") && !found.value.contains("\$action?")) call(found.value, verb)
            }
        }
        fun second(function: String) = Regex("""$function\([^"()]*(?:\([^()]*\))?[^"()]*"([^"]+)"""").findAll(paths).map { it.groupValues[1] }
        (second("wf") + second("WorkflowPaths.action") + second("workflowMutation") + listOf("start-check", "release-check", "cancellation-check"))
            .forEach { call("/api/workflows/{}/$it") }
        (second("WorkflowPaths.task") + WorkflowWrites.TASK_MUTATION_OPS.keys).forEach { call("/api/tasks/{}/$it") }
        second("WorkflowPaths.step").forEach { call("/api/workflows/{}/steps/{}/$it") }
        val c = "/api/containers/x"
        for (path in listOf(QaPaths.readiness("x"), QaPaths.overview("x"), QaPaths.targets("x"), QaPaths.triage("x"), QaPaths.sessions("x"), QaPaths.scenarios("x"), QaPaths.requests("x"))) {
            assertTrue(path.startsWith(c)); call(path.replace(c, "/api/containers/{}"), "GET")
        }
        call(QaPaths.run("x").replace("/x/", "/{}/"), "GET")
        for (end in listOf("/{}", "/{}/diff", "/{}/versions/{}/raw", "/{}/versions/{}/text")) call("/api/tasks/{}/deliverables$end", "GET")
        call("/api/tasks/{}/attachments/{}", "GET")
        assertTrue(calls.size > 140, "${calls.size} paths found")
        val closed = calls.filter { (path, methods) -> path !in open || !open.getValue(path).containsAll(methods) }
        assertEquals(emptyMap(), closed.toMap())
    }
}
