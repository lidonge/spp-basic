package com.servpp.generated.tally;

import com.servpp.generated.SppCacheAudit;
import com.servpp.generated.SppReadCache;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cache audit (G1) catches a stale entry: a row read through the cache, then changed in the database behind the cache's back
 * (no written/reset), must be reported with its table and primary key; a fresh entry passes. The test ends with one fresh entry,
 * so the audit extension of this class audits at least one entry.
 */
@SpringBootTest
@ExtendWith(SppCacheAudit.class)
class CacheAuditProofSpringTest {
    @Autowired CounterMapper counters;
    @Autowired JdbcTemplate jdbc;

    private Counter read(String id) {
        return counters.sppRead(id, () -> CounterReadCacheInterception.findById(counters, id));
    }

    @Test void aStaleEntryIsReportedWithTableAndKeyAndAFreshOneIsNot() {
        SppReadCache.reset();
        jdbc.update("INSERT INTO \"COUNTER\" (\"CODE\", \"OPEN\", \"VERSION\", \"HITS\") VALUES ('p1', TRUE, 0, 1)");
        assertEquals(1L, read("p1").getHits());

        var fresh = SppCacheAudit.run();
        assertTrue(fresh.entries() > 0, "the audit saw the cached row");
        assertEquals(List.of(), fresh.problems());
        SppCacheAudit.failIfAny(fresh, "fresh");

        jdbc.update("UPDATE \"COUNTER\" SET \"HITS\" = 99 WHERE \"CODE\" = 'p1'");
        var stale = SppCacheAudit.run();
        assertEquals(1, stale.problems().size(), stale.problems().toString());
        var failure = assertThrows(AssertionError.class, () -> SppCacheAudit.failIfAny(stale, "stale"));
        assertTrue(failure.getMessage().contains("COUNTER") && failure.getMessage().contains("p1"), failure.getMessage());

        // Leave one fresh entry for the audit extension that runs after this method.
        SppReadCache.reset();
        assertEquals(99L, read("p1").getHits());
    }
}
