package io.openorcha.mobile.domain

/**
 * Short summaries that the model on this phone makes from what a person has to read (iPhone:
 * DecisionAssist.swift). Two rules, the same as there: a summary never says approve or reject, and
 * the full text stays the record. The model answers in plain text, one fact on each line, because
 * Google's structured output is experimental. This file has the prompts and reads the answers.
 */
object PhoneBrief {
    data class Step(val owner: String, val what: String)
    data class Plan(val summary: String, val steps: List<Step>, val gates: List<String>, val risks: List<String>)
    data class AgentLine(val name: String, val line: String)
    data class Workspace(val headline: String, val agents: List<AgentLine>, val needsYou: String)
    data class CatchUp(val headline: String, val changes: List<String>, val needsYou: String)
    data class Run(val points: List<String>, val outcome: String)

    /** The most characters of a text that go into a prompt. The model takes less when its token limit asks for it. */
    const val BUDGET = 6000

    /** One-line notes have nothing to shorten: the model would invent something. */
    fun isSubstantial(text: String): Boolean {
        val t = text.trim()
        return t.length >= 240 || t.lines().count { it.isNotBlank() } >= 4
    }

    // ---- prompts ----

    private const val FORMAT = "Answer in plain text. Write each fact on its own line. Start each line with one of the words below and a colon. " +
        "Write no other lines, no introduction and no formatting. Leave a line out when the text does not state the fact."

    fun planPrompt(plan: String, budget: Int = BUDGET): String = """
You brief a person who decides about this plan. Keep the plan's own concrete nouns. Report only what the text states. Never invent a name, a step or a risk. Never say whether to approve or reject it. The plan is the agent's own account: write "proposes" or "claims".

$FORMAT
SUMMARY: one sentence, at most 24 words: who proposes what
STEP: owner | what this step does, 6 to 14 words (at most 6 STEP lines, in order; write - as the owner when the plan names nobody)
GATE: who or what must agree before which step, only if the plan states it and no STEP says it
RISK: a destructive or irreversible action in the plan, for example a production deploy, a migration or a deletion

PLAN:
${clip(plan, budget)}
""".trim()

    fun workspacePrompt(digest: String, budget: Int = BUDGET): String = """
You brief a person on their team of AI agents in five seconds of reading. Report only what the digest contains. No advice and no filler. What an agent reports is its own account: write "reports", do not state it as a fact.

$FORMAT
HEADLINE: one sentence, at most 22 words: the state of the workspace right now
AGENT: name | what this agent does now or did last, 8 to 14 words (one line for each agent in the digest, at most 6)
NEEDS YOU: one sentence: what waits for the person, the most important first

DIGEST:
${clip(digest, budget)}
""".trim()

    /** Only the lines that differ go to the model, so it cannot report what did not change. Null = nothing changed. */
    fun catchUpPrompt(before: String, now: String, gap: String, budget: Int = BUDGET): String? {
        val old = before.lines().filter { it.isNotBlank() }
        val new = now.lines().filter { it.isNotBlank() }
        val gone = old - new.toSet()
        val came = new - old.toSet()
        if (gone.isEmpty() && came.isEmpty()) return null
        return """
You brief a person who comes back to their team of AI agents. They were away for $gap. BEFORE has the old state of what changed, NOW has the new state. Report only these changes. Concrete task names, no advice, no filler. What an agent reports is its own account: write "finished", "reports" or "posted".

$FORMAT
HEADLINE: one sentence, at most 22 words: the most important changes
CHANGE: one change, 8 to 16 words (at most 5 CHANGE lines, the most important first)
NEEDS YOU: one sentence: what now waits for the person

BEFORE:
${clip(gone.joinToString("\n").ifEmpty { "(nothing)" }, budget / 2)}

NOW:
${clip(came.joinToString("\n").ifEmpty { "(nothing)" }, budget / 2)}
""".trim()
    }

    fun runPrompt(log: String, budget: Int = BUDGET): String = """
You shorten the work log of an AI agent for the person who leads it. Report only what the log shows, in the past tense. No judgement and no advice.

$FORMAT
DID: one thing that the agent did, at most 12 words (2 to 4 DID lines)
OUTCOME: the result of the run in one full sentence of 5 to 14 words, in the words of the log: what the worker found or made, or what stopped the work

LOG:
${clip(log, budget)}
""".trim()

    /**
     * The rows of a run's log that say something: what it told, decided, failed at and finished.
     * A last row that says only "exited" is no result, and the model repeats it as one (row 502).
     */
    fun runLog(rows: List<Pair<String, String>>): String = rows
        .filter { (type, _) -> type in setOf("narrate", "decision", "error", "done") }
        .filterNot { (type, text) -> type == "done" && text.trim().equals("exited", ignoreCase = true) }
        .joinToString("\n") { (type, text) -> if (type == "narrate") text else "[$type] $text" }

    /** Too long: keep the start (what is wanted) and the end (what came out), leave the middle out. */
    internal fun clip(text: String, budget: Int): String =
        if (text.length <= budget) text else text.take(budget * 2 / 3) + "\n[…]\n" + text.takeLast(budget / 3)

    // ---- answers ----

    /** Null = the answer is not usable: the card hides. */
    fun plan(answer: String, source: String): Plan? {
        val f = facts(answer, "SUMMARY", "STEP", "GATE", "RISK").filterNot { (_, text) -> advises(text) }
        val summary = f.first("SUMMARY") ?: return null
        val seen = mutableListOf(summary)
        val steps = f.all("STEP").map { line ->
            val (owner, what) = split(line)
            // A name that the plan does not have is invented.
            val known = owner.takeIf { it.isNotEmpty() && source.contains(it, ignoreCase = true) }.orEmpty()
            Step(known, withoutOwner(known, what))
        }.filter { it.what.isNotEmpty() && fresh("${it.owner} ${it.what}", seen) }.take(6)
        return Plan(summary, steps, f.all("GATE").filter { fresh(it, seen) }.take(4), f.all("RISK").filter { fresh(it, seen) }.take(4))
    }

    fun workspace(answer: String, digest: String): Workspace? {
        val f = facts(answer, "HEADLINE", "AGENT", "NEEDS YOU")
        val headline = f.first("HEADLINE") ?: return null
        val names = Regex("""(?m)^AGENT (.+?) \(""").findAll(digest).map { it.groupValues[1] }.toList()
        val seen = mutableListOf(headline)
        val agents = f.all("AGENT").mapNotNull { line ->
            splitAgent(line, names)?.let { (name, what) -> AgentLine(name, withoutOwner(name, what)) }
        }.distinctBy { it.name }.filter { it.line.isNotEmpty() && fresh("${it.name} ${it.line}", seen) }.take(6)
        return Workspace(headline, agents, f.first("NEEDS YOU").orEmpty())
    }

    fun catchUp(answer: String): CatchUp? {
        val f = facts(answer, "HEADLINE", "CHANGE", "NEEDS YOU")
        val headline = f.first("HEADLINE") ?: return null
        val seen = mutableListOf(headline)
        return CatchUp(headline, f.all("CHANGE").filter { fresh(it, seen) }.take(5), f.first("NEEDS YOU").orEmpty())
    }

    fun run(answer: String): Run? {
        val f = facts(answer, "DID", "OUTCOME")
        val outcome = f.first("OUTCOME") ?: return null
        val seen = mutableListOf(outcome)
        return Run(f.all("DID").filter { fresh(it, seen) }.take(4), outcome).takeIf { it.points.isNotEmpty() }
    }

    private fun List<Pair<String, String>>.all(key: String) = filter { it.first == key }.map { it.second }
    private fun List<Pair<String, String>>.first(key: String) = all(key).firstOrNull()

    /** "WORD: text" on each line. Bullets, numbers and bold marks that the model adds are ignored, and so is every other line. */
    private fun facts(answer: String, vararg keys: String): List<Pair<String, String>> {
        val line = Regex("""^[\s>#*•\-\d.)]*(${keys.joinToString("|")})[*#\s\d]*:[*\s]*(.*)$""", RegexOption.IGNORE_CASE)
        return answer.lines().mapNotNull { line.find(it) }.mapNotNull { m ->
            val text = m.groupValues[2].replace("**", "").trim().trim('"').trim()
            val key = m.groupValues[1].uppercase()
            if (text.isEmpty() || NOTHING.matches(text) || (key in MAY_BE_NOTHING && NOTHING_NOW.matches(text))) null else key to short(text)
        }
    }

    private val NOTHING = Regex("""[-–—(\[]*\s*(none|n/a|nothing|empty|null|not stated)?( (is |was )?(stated|mentioned|named|given|waits?|waiting|reported))?\s*[)\].]*""", RegexOption.IGNORE_CASE)

    /** "Nothing waits for you.", "None at this time.": a whole sentence for nothing. A headline may say this, so it stays there. */
    private val MAY_BE_NOTHING = setOf("GATE", "RISK", "CHANGE", "NEEDS YOU")
    private val NOTHING_NOW = Regex(
        "(there (is|are) )?(none|nothing|no (items?|tasks?|plans?|requests?|decisions?|actions?|changes?|gates?|risks?))" +
            "( (is|are|currently))*( (waits?|waiting|pending|open|needs?|needed|required|stated|mentioned|reported))?" +
            "( (for|on|from))?( (you|the person|your (attention|decision|approval|input|answer)))?" +
            "( (right now|now|at this time|at the moment|currently|at present))?[.! ]*",
        RegexOption.IGNORE_CASE,
    )
    private const val LONGEST = 240
    private fun short(s: String) = if (s.length <= LONGEST) s else s.take(LONGEST).substringBeforeLast(' ').trimEnd(',', ';', ' ') + "…"

    /** The summary of a plan never tells the person how to decide. A gate ("A human must approve the migration") is a fact and stays. */
    private val ADVICE = listOf(
        Regex("""^(please )?(approve|reject|accept) (it|this|that|the plan|now)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(recommend|advise|suggest)(s|ed|ing)?( to| that you| you to| you)? (approv|reject|accept)(e|al|ing|ion)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(approval|rejection|(approving|rejecting|accepting) (it|this|the plan)) is (recommended|advised|advisable|safe)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(you (should|can|must|could) |should be )(approve|reject|accept)""", RegexOption.IGNORE_CASE),
        Regex("""\b(safe|ready|fine|ok|good) to (approve|accept)\b""", RegexOption.IGNORE_CASE),
    )
    private fun advises(text: String) = ADVICE.any { it.containsMatchIn(text) }

    private fun split(line: String): Pair<String, String> {
        val at = line.indexOf('|')
        if (at < 0) return "" to line.trim()
        val name = line.take(at).trim().trim('*', '[', ']').trim()
        return (if (NOTHING.matches(name)) "" else name) to line.drop(at + 1).trim()
    }

    /** Gemini Nano sometimes writes `name: text`, `name - text` or `name (Role): text` instead of `name | text`. */
    private val AGENT_SEP = Regex("""^(.+?)(?:\s*\([^)]*\))?(?:\s*\|\s*|\s*:\s*|\s+[-–—]\s+)(.*)$""")

    private fun splitAgent(line: String, names: List<String>): Pair<String, String>? {
        val (barName, barWhat) = split(line)
        names.firstOrNull { it.equals(barName, ignoreCase = true) }?.let { return it to barWhat }
        val m = AGENT_SEP.find(line) ?: return null
        val name = m.groupValues[1].trim().trim('*', '[', ']').trim()
        return names.firstOrNull { it.equals(name, ignoreCase = true) }?.let { it to m.groupValues[2].trim() }
    }

    /** "Ada | Ada draws the page" says the name two times. */
    private fun withoutOwner(owner: String, what: String): String =
        if (owner.isEmpty()) what
        else listOf(": ", " — ", " - ", " ").firstOrNull { what.startsWith(owner + it, ignoreCase = true) }?.let { what.drop(owner.length + it.length) } ?: what

    /** Small models repeat a fact in other words: only the first one stays. */
    private fun fresh(text: String, seen: MutableList<String>): Boolean = seen.none { similar(it, text) }.also { if (it) seen += text }

    internal fun similar(a: String, b: String): Boolean {
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return false
        return x.intersect(y).size.toDouble() / minOf(x.size, y.size) >= 0.75
    }

    private fun words(s: String): Set<String> = s.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length > 2 }.toSet()
}
