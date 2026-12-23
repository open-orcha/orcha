package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BudgetLimitInputTest {

    @Test
    fun blankMeansNoLimit() {
        assertEquals(ParsedBudgetLimit.None, BudgetLimitInput.parseUsd(""))
        assertEquals(ParsedBudgetLimit.None, BudgetLimitInput.parseUsd("   "))
        assertEquals(ParsedBudgetLimit.None, BudgetLimitInput.parseTokens(""))
        assertEquals(ParsedBudgetLimit.None, BudgetLimitInput.parseTokens("   "))
        assertNull(BudgetLimitInput.validationError("", ""))
    }

    @Test
    fun validUsdAndTokensParseCleanly() {
        assertEquals(ParsedBudgetLimit.Value(25.0), BudgetLimitInput.parseUsd("25"))
        assertEquals(ParsedBudgetLimit.Value(12.34), BudgetLimitInput.parseUsd("12.34"))
        assertEquals(ParsedBudgetLimit.Value(1250.5), BudgetLimitInput.parseUsd("$1,250.50"))
        assertEquals(ParsedBudgetLimit.Value(0.0), BudgetLimitInput.parseUsd("0"))
        assertEquals(ParsedBudgetLimit.Value(1_000_000L), BudgetLimitInput.parseTokens("1,000,000"))
        assertEquals(ParsedBudgetLimit.Value(0L), BudgetLimitInput.parseTokens("0"))
        assertNull(BudgetLimitInput.validationError("25.50", "1000000"))
    }

    @Test
    fun malformedUsdIsInvalidAndNeverClearsLimit() {
        for (bad in listOf("1.2.3", ".", "-5", "abc", "NaN", "Infinity", "$", "12f", "12d", "12F", "12D")) {
            assertEquals(
                ParsedBudgetLimit.Invalid,
                BudgetLimitInput.parseUsd(bad),
                "expected '$bad' to be invalid USD",
            )
            assertEquals(BudgetLimitInput.USD_ERROR, BudgetLimitInput.validationError(bad, ""))
        }
    }

    @Test
    fun malformedOrOverflowTokensIsInvalidAndNeverClearsCap() {
        for (bad in listOf("1.5", "1.2.3", "-10", "abc", "99999999999999999999999")) {
            assertEquals(
                ParsedBudgetLimit.Invalid,
                BudgetLimitInput.parseTokens(bad),
                "expected '$bad' to be invalid token cap",
            )
            assertEquals(BudgetLimitInput.TOKENS_ERROR, BudgetLimitInput.validationError("25", bad))
        }
    }
}
