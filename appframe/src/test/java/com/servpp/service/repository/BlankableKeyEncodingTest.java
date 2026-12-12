package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

/** Blankable key parts: the blank forms, the object id encoding and the write path. */
public class BlankableKeyEncodingTest {
    public static class Rate extends com.servpp.service.ngr.TestModel {
        private String quoteType, currency;
        private long rate;
        public Rate() { }
        public Rate(String quoteType, String currency, long rate) { this.quoteType = quoteType; this.currency = currency; this.rate = rate; }
        public String getQuoteType() { return quoteType; }
        public void setQuoteType(String value) { quoteType = value; }
        public String getCurrency() { return currency; }
        public void setCurrency(String value) { currency = value; }
        public long getRate() { return rate; }
        public void setRate(long value) { rate = value; }
    }

    private static final BlankKey BLANK_KEY = new BlankKey(true, true, true, "");
    private final JdbcDataSource dataSource = new JdbcDataSource();
    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonObjectSnapshotRepository repository;

    public BlankableKeyEncodingTest() {
        dataSource.setURL("jdbc:h2:mem:blankkey_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        repository = new JsonObjectSnapshotRepository(new JdbcObjectSnapshotStore(dataSource, value -> {
            try { return mapper.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); }
        }), mapper);
    }

    @Test public void blankKeyAcceptsOnlyTheDeclaredSpellings() {
        assertTrue(BLANK_KEY.matches(null) && BLANK_KEY.matches("") && BLANK_KEY.matches("   "));
        assertFalse(BLANK_KEY.matches("a") && BLANK_KEY.matches(" a"));
        var emptyOnly = new BlankKey(false, true, false, "");
        assertTrue(emptyOnly.matches(""));
        assertFalse("null and spaces are not declared blank", emptyOnly.matches(null) || emptyOnly.matches("  "));
        assertEquals("", BLANK_KEY.canonicalize("   "));
        assertEquals("", BLANK_KEY.canonicalize(null));
        assertEquals("02", BLANK_KEY.canonicalize("02"));
        assertEquals("  ", new BlankKey(true, true, true, "  ").canonicalize(""));
        assertThrows(IllegalArgumentException.class, () -> new BlankKey(true, true, true, null));
    }

    @Test public void compositeEncodingRoundTripsBlankPartsWithoutCollision() {
        List<String> values = List.of("", " ", "  ", "a", "01", ".", "..", "spp-composite:", "x.y", "=", "e30");
        var seen = new HashSet<String>();
        for (String first : values) for (String second : values) {
            String id = CompositeObjectId.encode(List.of(first, second));
            assertTrue("collision for [" + first + "][" + second + "]", seen.add(id));
            assertEquals(List.of(first, second), CompositeObjectId.decode(id, 2));
            assertEquals(List.of(), CompositeObjectId.decode(id, 3));
        }
        assertEquals(values.size() * values.size(), seen.size());
        assertEquals("spp-composite:.MDE", CompositeObjectId.encode(List.of("", "01")));
        var triples = new HashSet<String>();
        for (String a : values) for (String b : values) for (String c : List.of("", "01")) {
            String id = CompositeObjectId.encode(List.of(a, b, c));
            assertTrue(triples.add(id));
            assertEquals(List.of(a, b, c), CompositeObjectId.decode(id, 3));
        }
    }

    @Test public void blankPartIsWrittenCanonicallyAndFoundUnderTheCanonicalIdentity() {
        var rule = new RepositoryWriteRule(RepositoryWriteRule.Operation.INSERT, 0, "Rate",
                List.of("quoteType", "currency"), null, null, Map.of("quoteType", BLANK_KEY));
        var spellings = new String[] {null, "", "   "};
        for (int index = 0; index < spellings.length; index++) {
            var rate = new Rate(spellings[index], "C" + index, 10 + index);
            transaction(() -> write(rule, rate));
            assertEquals("the participant carries the canonical blank", "", rate.getQuoteType());
            String identity = CompositeObjectId.encode(List.of("", "C" + index));
            assertEquals(10 + index, repository.require("Rate", identity, Rate.class).getRate());
        }
        var named = new Rate("02", "C0", 99);
        transaction(() -> write(rule, named));
        assertEquals(99, repository.require("Rate", CompositeObjectId.encode(List.of("02", "C0")), Rate.class).getRate());
        assertEquals("a blank and a non-blank part never share an identity", 4, repository.findAll("Rate", Rate.class).size());
    }

    @Test public void singlePartBlankKeyIsItsCanonicalString() {
        var rule = new RepositoryWriteRule(RepositoryWriteRule.Operation.INSERT, 0, "Rate",
                List.of("quoteType"), null, null, Map.of("quoteType", new BlankKey(true, true, true, "  ")));
        var rate = new Rate(null, "C", 5);
        transaction(() -> write(rule, rate));
        assertEquals("  ", rate.getQuoteType());
        assertEquals(5, repository.require("Rate", "  ", Rate.class).getRate());
    }

    @Test public void undeclaredPartStillRejectsABlankKey() {
        var rule = new RepositoryWriteRule(RepositoryWriteRule.Operation.INSERT, 0, "Rate",
                List.of("quoteType", "currency"), null);
        for (String blank : new String[] {null, "", "  "})
            assertEquals("PERSISTENCE_MISSING_KEY", assertThrows(IllegalStateException.class,
                    () -> transaction(() -> write(rule, new Rate(blank, "C", 1)))).getMessage());
        assertTrue(repository.findAll("Rate", Rate.class).isEmpty());
        var otherPart = new RepositoryWriteRule(RepositoryWriteRule.Operation.INSERT, 0, "Rate",
                List.of("quoteType", "currency"), null, null, Map.of("quoteType", BLANK_KEY));
        assertEquals("a blankable quoteType does not make currency blankable", "PERSISTENCE_MISSING_KEY",
                assertThrows(IllegalStateException.class,
                        () -> transaction(() -> write(otherPart, new Rate("", "", 1)))).getMessage());
    }

    private void transaction(Runnable action) {
        DeclaredTransactionContext.execute(TransactionMode.AT, () -> {
            try { JdbcTransactionScope.execute(dataSource, connection -> { action.run(); return null; }); }
            catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
        });
    }

    private void write(RepositoryWriteRule rule, Object... values) {
        RepositoryWriteSession.prepare(() -> repository, List.of(rule), values).persist();
    }
}
