package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SppTextTest {
    private static String code(Runnable action) {
        try { action.run(); return "none"; } catch (TextRejection rejected) { return rejected.getFailureCode(); }
    }

    @Test public void digitalTextIsAStrictAsciiDecimal() {
        for (String text : List.of("0", "-0", "007", "12.50", "-1.5", "123456789012345678901234567890.123"))
            assertTrue(text, SppText.isDigital(text));
        for (String text : new String[]{null, "", "-", "+1", " 1", "1 ", "1.", ".5", "1e3", "1E3", "1,000", "--1", "٣", "１", "Infinity", "NaN"})
            assertFalse(String.valueOf(text), SppText.isDigital(text));
        assertEquals(new BigDecimal("12.50"), SppText.number("12.50"));
        assertEquals("SPP_TEXT_NOT_NUMBER", code(() -> SppText.number("1e3")));
        assertEquals("SPP_TEXT_NOT_NUMBER", code(() -> SppText.number(null)));
        assertEquals(new BigDecimal("2.0"), SppText.integral(new BigDecimal("2.0")));
        assertEquals("SPP_TEXT_NOT_NUMBER", code(() -> SppText.integral(new BigDecimal("2.5"))));
    }

    @Test public void asciiDigitsRequireOneOrMoreDigitsAndNothingElse() {
        for (String text : List.of("0", "009", "123456789012345678901234567890"))
            assertTrue(text, SppText.isAsciiDigits(text));
        for (String text : new String[]{null, "", "-1", "+1", "1.0", " 1", "1 ", "1\n", "1e3", "٣", "１"})
            assertFalse(String.valueOf(text), SppText.isAsciiDigits(text));
    }

    @Test public void caseOperatorsChangeAsciiLettersOnly() {
        assertEquals("hello, world 123", SppText.lower("Hello, World 123"));
        assertEquals("HELLO, WORLD 123", SppText.upper("Hello, World 123"));
        // e acute, sharp s, Chinese, Greek, dotted capital I and an astral character stay as they are
        assertEquals("\u00c9\u00e9 \u00df a\u00df \u4e2d\u6587 \u03a9\u03c9 \u0130 \uD83D\uDE00", SppText.lower("\u00c9\u00e9 \u00df A\u00df \u4e2d\u6587 \u03a9\u03c9 \u0130 \uD83D\uDE00"));
        assertEquals("\u00c9\u00e9 \u00df A\u00df \u4e2d\u6587 \u03a9\u03c9 \u0130 \uD83D\uDE00", SppText.upper("\u00c9\u00e9 \u00df A\u00df \u4e2d\u6587 \u03a9\u03c9 \u0130 \uD83D\uDE00"));
        assertEquals("", SppText.lower(""));
        assertEquals("", SppText.upper(""));
        assertEquals("", SppText.lower(null));
        assertEquals("", SppText.upper(null));
        assertTrue(SppText.equalsAsciiIgnoreCase("MiXed", "mixed") && SppText.lower("MiXed").equals(SppText.lower("mixed")));
    }

    @Test public void lengthsAndIndexesCountCodePoints() {
        String text = "a😀b";
        assertEquals(3, SppText.length(text));
        assertEquals(0, SppText.length(null));
        assertEquals("😀", SppText.at(text, BigDecimal.ONE));
        assertEquals("😀b", SppText.slice(text, BigDecimal.ONE, null));
        assertEquals("a", SppText.slice(text, null, BigDecimal.ONE));
        assertEquals("", SppText.slice(null, BigDecimal.ZERO, BigDecimal.ZERO));
        assertEquals("SPP_TEXT_RANGE", code(() -> SppText.at(text, BigDecimal.valueOf(3))));
        assertEquals("SPP_TEXT_RANGE", code(() -> SppText.at(text, BigDecimal.valueOf(-1))));
        assertEquals("SPP_TEXT_RANGE", code(() -> SppText.slice(text, BigDecimal.valueOf(2), BigDecimal.ONE)));
        assertEquals("SPP_TEXT_RANGE", code(() -> SppText.slice(text, BigDecimal.ZERO, BigDecimal.valueOf(4))));
        assertEquals("SPP_TEXT_RANGE", code(() -> SppText.at(text, new BigDecimal("0.5"))));
    }

    @Test public void equalityContainmentAndConcatenation() {
        assertTrue(SppText.equalsAsciiIgnoreCase("usd", "USD"));
        assertFalse("only ASCII folds", SppText.equalsAsciiIgnoreCase("é", "É"));
        assertTrue(SppText.equalsAsciiIgnoreCase(null, null));
        assertFalse(SppText.equalsAsciiIgnoreCase(null, ""));
        assertTrue(SppText.contains("ABCD", "BC"));
        assertTrue(SppText.contains(null, ""));
        assertFalse(SppText.contains("ABCD", "bc"));
        assertTrue(SppText.member(new String[]{"EUR", "USD"}, "USD"));
        assertTrue(SppText.member(List.of(1, 3), new BigDecimal("3.0")));
        assertFalse(SppText.member(null, "x"));
        assertEquals("a1.50", SppText.concat("a", new BigDecimal("1.50")));
        assertEquals("a", SppText.concat("a", null));
        assertEquals("1E+3", SppText.concat(null, new BigDecimal("1E+3")));
    }

    @Test public void textRejectionBecomesTheScenarioRejectionCode() {
        try {
            BusinessChecks.executeScenario(() -> { SppText.number("x"); });
            assertFalse(BusinessChecks.scenarioResult().passed());
            assertEquals("SPP_TEXT_NOT_NUMBER", BusinessChecks.scenarioResult().code());
            BusinessChecks.executeScenario(() -> TextOrdering.compareText(null, "a", TextOrdering.Collation.BINARY));
            assertEquals("SPP_TEXT_NULL", BusinessChecks.scenarioResult().code());
        } finally {
            BusinessChecks.restoreScenarioResult(null);
            BusinessChecks.restoreCheckResult(null);
        }
    }
}
