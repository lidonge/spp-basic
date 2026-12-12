package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.Test;
import static org.junit.Assert.*;

public class SppDatesTest {
    private static LocalDate d(String text) { return LocalDate.parse(text); }
    private static SppDates.Quantity q(long n, SppDates.Unit unit) { return SppDates.quantity(BigDecimal.valueOf(n), unit); }
    private static String code(Runnable action) {
        try { action.run(); return "none"; } catch (DateRejection rejected) { return rejected.getFailureCode(); }
    }

    @Test public void monthAndYearAdditionClampsToTheEndOfTheMonth() {
        assertEquals(d("2025-02-28"), SppDates.plus(d("2025-01-31"), q(1, SppDates.Unit.MONTHS)));
        assertEquals(d("2024-02-29"), SppDates.plus(d("2024-01-31"), q(1, SppDates.Unit.MONTHS)));
        assertEquals(d("2025-02-28"), SppDates.plus(d("2024-02-29"), q(1, SppDates.Unit.YEARS)));
        assertEquals(d("2024-02-29"), SppDates.minus(d("2024-03-31"), q(1, SppDates.Unit.MONTHS)));
        assertEquals(d("2026-11-30"), SppDates.minus(d("2026-12-31"), q(1, SppDates.Unit.MONTHS)));
        assertEquals(d("2026-12-12"), SppDates.plus(d("2026-12-07"), q(5, SppDates.Unit.DAYS)));
        assertEquals(d("2027-01-01"), SppDates.plus(d("2026-12-31"), q(1, SppDates.Unit.DAYS)));
        assertEquals(d("2026-12-07"), SppDates.plus(d("2026-12-07"), q(0, SppDates.Unit.MONTHS)));
        assertEquals(d("2026-12-07"), SppDates.plus(d("2026-12-07"), q(-5, SppDates.Unit.DAYS)).plusDays(5));
        assertEquals("a negative count moves the other way", d("2026-12-02"), SppDates.plus(d("2026-12-07"), q(-5, SppDates.Unit.DAYS)));
    }

    @Test public void differencesDivideIntoWholeUnits() {
        assertEquals(30, SppDates.div(SppDates.difference(d("2026-01-31"), d("2026-01-01")), q(1, SppDates.Unit.DAYS)));
        assertEquals(-30, SppDates.div(SppDates.difference(d("2026-01-01"), d("2026-01-31")), q(1, SppDates.Unit.DAYS)));
        assertEquals(4, SppDates.div(SppDates.difference(d("2026-01-31"), d("2026-01-01")), q(7, SppDates.Unit.DAYS)));
        assertEquals(2, SppDates.div(SppDates.difference(d("2026-03-31"), d("2026-01-31")), q(1, SppDates.Unit.MONTHS)));
        assertEquals(1, SppDates.div(SppDates.difference(d("2026-03-30"), d("2026-01-31")), q(1, SppDates.Unit.MONTHS)));
        assertEquals(1, SppDates.div(SppDates.difference(d("2028-01-01"), d("2026-01-01")), q(2, SppDates.Unit.YEARS)));
        assertEquals(0, SppDates.div(SppDates.difference(d("2026-01-01"), d("2026-01-01")), q(1, SppDates.Unit.DAYS)));
        assertEquals("AMOUNT", "SPP_DATE_AMOUNT", code(() -> SppDates.div(SppDates.difference(d("2026-01-02"), d("2026-01-01")), q(0, SppDates.Unit.DAYS))));
    }

    @Test public void comparisonsRangesAndNulls() {
        assertTrue(SppDates.same(d("2026-01-01"), d("2026-01-01")));
        assertTrue(SppDates.same(null, null));
        assertFalse(SppDates.same(null, d("2026-01-01")));
        assertTrue(SppDates.compare(d("2026-01-01"), d("2026-01-02")) < 0);
        assertTrue(SppDates.between(d("2026-01-01"), d("2026-01-01"), d("2026-01-31")));
        assertTrue(SppDates.between(d("2026-01-31"), d("2026-01-01"), d("2026-01-31")));
        assertFalse(SppDates.between(d("2026-02-01"), d("2026-01-01"), d("2026-01-31")));
        assertFalse(SppDates.between(d("2026-01-15"), d("2026-01-31"), d("2026-01-01")));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.compare(null, d("2026-01-01"))));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.between(null, d("2026-01-01"), d("2026-01-31"))));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.between(d("2026-01-01"), null, d("2026-01-31"))));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.plus(null, q(1, SppDates.Unit.DAYS))));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.difference(d("2026-01-01"), null)));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.year(null)));
    }

    @Test public void quantitiesAreWholeNumbersAndResultsStayInRange() {
        assertEquals("SPP_DATE_AMOUNT", code(() -> SppDates.quantity(new BigDecimal("1.5"), SppDates.Unit.DAYS)));
        assertEquals(5, SppDates.quantity(new BigDecimal("5.00"), SppDates.Unit.DAYS).amount());
        assertEquals("SPP_DATE_AMOUNT", code(() -> SppDates.quantity(new BigDecimal("1e30"), SppDates.Unit.DAYS)));
        assertEquals("SPP_DATE_NULL", code(() -> SppDates.quantity(null, SppDates.Unit.DAYS)));
        assertEquals("SPP_DATE_RANGE", code(() -> SppDates.plus(d("2026-01-01"), q(Long.MAX_VALUE, SppDates.Unit.YEARS))));
        assertEquals("SPP_DATE_RANGE", code(() -> SppDates.minus(d("2026-01-01"), q(Long.MIN_VALUE, SppDates.Unit.DAYS))));
    }

    @Test public void properties() {
        var leap = d("2024-02-29");
        assertEquals(2024, SppDates.year(leap));
        assertEquals(2, SppDates.month(leap));
        assertEquals(29, SppDates.day(leap));
        assertEquals("Thursday is 4 (ISO)", 4, SppDates.dayOfWeek(leap));
        assertEquals(1, SppDates.dayOfWeek(d("2026-12-07")));
        assertEquals(7, SppDates.dayOfWeek(d("2026-12-13")));
        assertEquals(60, SppDates.dayOfYear(leap));
        assertTrue(SppDates.isLeapYear(leap));
        assertFalse(SppDates.isLeapYear(d("2100-01-01")));
        assertTrue(SppDates.isLeapYear(d("2000-06-01")));
        assertEquals(29, SppDates.daysInMonth(leap));
        assertEquals(28, SppDates.daysInMonth(d("2025-02-10")));
        assertEquals(d("2024-02-01"), SppDates.monthStart(leap));
        assertEquals(d("2024-02-29"), SppDates.monthEnd(leap));
        assertEquals(d("2024-01-01"), SppDates.yearStart(leap));
        assertEquals(d("2024-12-31"), SppDates.yearEnd(leap));
    }
}
