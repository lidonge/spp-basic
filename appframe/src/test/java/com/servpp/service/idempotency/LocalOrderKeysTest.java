package com.servpp.service.idempotency;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalOrderKeysTest {
    private final String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    private JdbcDataSource source() {
        var db = new JdbcDataSource();
        db.setURL(url);
        return db;
    }

    private LocalOrderKeys.Claim claim(JdbcDataSource db, long millis, String op, Object... key) {
        return LocalOrderKeys.begin(Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC),
                db, "shop.items", op, "PT1S", "DUPLICATE", key);
    }

    @Test public void hotAndColdHitsHonorTheDeadline() {
        var db = source();
        var first = claim(db, 100, "buy", "ab", "c");
        assertNull(first.result());
        first.finish(true);
        assertEquals("DUPLICATE", claim(db, 1099, "buy", "ab", "c").result());
        assertEquals("DUPLICATE", claim(source(), 1099, "buy", "ab", "c").result());
        assertEquals("REQUEST_EXPIRED", claim(db, 1100, "buy", "ab", "c").result());
        assertEquals("REQUEST_EXPIRED", claim(source(), 1100, "buy", "ab", "c").result());
        assertNull(claim(db, 1100, "buy", "a", "bc").result());
    }

    @Test public void pendingAndUncertainCallsNeverDispatchAgain() {
        var db = source();
        var first = claim(db, 10, "buy", "x");
        assertEquals("REQUEST_RECOVERY_REQUIRED", claim(source(), 2000, "buy", "x").result());
        first.finish(false);
        var retry = claim(db, 2001, "buy", "x");
        assertNull(retry.result());
        assertThrows(IllegalStateException.class, () -> first.finish(true));
        retry.finish(true);
        assertEquals("DUPLICATE", claim(db, 2002, "buy", "x").result());
    }

    @Test public void evictionFallsBackToTheDurableReceipt() {
        var db = source();
        for (int i = 0; i <= 1024; ++i) claim(db, 10, "buy", i).finish(true);
        assertEquals("DUPLICATE", claim(db, 11, "buy", 0).result());
        assertEquals("REQUEST_EXPIRED", claim(db, 1010, "buy", 0).result());
    }

    @Test public void relatedOperationsShareOnlyThePreviousReceipt() {
        var db = source();
        claim(db, 10, "buy", 1).finish(true);
        var other = claim(db, 11, "returnItem", 1);
        assertNull(other.result());
        assertEquals("buy", other.previous());
        other.finish(true);
        assertEquals("DUPLICATE", claim(source(), 12, "buy", 1).result());
        assertEquals("REQUEST_KEY_REQUIRED", claim(db, 12, "buy", " ").result());
    }
}
