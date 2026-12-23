package io.openorcha.mobile.domain

import kotlin.math.round

/** Parsed monthly budget input — mirrors iOS `AgentBudgetUx.parseLimit`. */
sealed class ParsedBudgetLimit<out T> {
    object None : ParsedBudgetLimit<Nothing>()
    data class Value<T>(val amount: T) : ParsedBudgetLimit<T>()
    object Invalid : ParsedBudgetLimit<Nothing>()
}

object BudgetLimitInput {
    const val USD_ERROR = "Enter a dollar amount, or leave it blank."
    const val TOKENS_ERROR = "Enter a whole number of tokens, or leave it blank."

    /** Blank → None (clear limit); finite non-negative number → rounded cents; anything else → Invalid. */
    fun parseUsd(raw: String): ParsedBudgetLimit<Double> {
        if (raw.isBlank()) return ParsedBudgetLimit.None
        val cleaned = clean(raw)
        if (cleaned.isEmpty()) return ParsedBudgetLimit.Invalid
        // Kotlin also reads a Java type suffix ("12f", "12d") as a number; a person typed a mistake.
        if (cleaned.last().lowercaseChar() in "fd") return ParsedBudgetLimit.Invalid
        val n = cleaned.toDoubleOrNull() ?: return ParsedBudgetLimit.Invalid
        if (!n.isFinite() || n < 0.0) return ParsedBudgetLimit.Invalid
        val cents = round(n * 100.0) / 100.0
        if (!cents.isFinite()) return ParsedBudgetLimit.Invalid
        return ParsedBudgetLimit.Value(cents)
    }

    /** Blank → None (clear cap); non-negative whole number fitting Long → Value; anything else → Invalid. */
    fun parseTokens(raw: String): ParsedBudgetLimit<Long> {
        if (raw.isBlank()) return ParsedBudgetLimit.None
        val cleaned = clean(raw)
        if (cleaned.isEmpty()) return ParsedBudgetLimit.Invalid
        val n = cleaned.toLongOrNull() ?: return ParsedBudgetLimit.Invalid
        if (n < 0L) return ParsedBudgetLimit.Invalid
        return ParsedBudgetLimit.Value(n)
    }

    fun validationError(usdRaw: String, tokensRaw: String): String? = when {
        parseUsd(usdRaw) is ParsedBudgetLimit.Invalid -> USD_ERROR
        parseTokens(tokensRaw) is ParsedBudgetLimit.Invalid -> TOKENS_ERROR
        else -> null
    }

    private fun clean(raw: String): String =
        raw.trim().replace("$", "").replace(",", "").replace(" ", "")
}
