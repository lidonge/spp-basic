package com.servpp.generated.shelf;

import com.servpp.generated.SppReadCache;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
/** A role played by a readCache row must not share the cached row nested objects: a role writing owner.name in place leaves the cache unchanged (A-591, G1 audit). */
class PlayerFactsSpringTest {
    @Autowired DocMapper docs;
    @Autowired PlatformTransactionManager transactions;
    @Autowired PeekService peek;
    @Autowired TouchService touch;
    @Autowired RenameService rename;

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    /** A fresh cache and one DOC row; the owner is a foreign key object (only its code is stored). */
    private Key plant(String code, boolean owned) {
        SppReadCache.reset();
        var doc = new Doc();
        doc.setCode(code);
        doc.setTitle("t");
        doc.setKind(Kind.FRAGILE);
        doc.setStamped(Instant.parse("2026-12-10T09:00:00.125Z"));
        doc.setZero(Instant.parse("2026-12-10T09:00:00Z"));
        doc.setPast(Instant.parse("1969-12-31T23:59:59.875Z"));
        if (owned) {
            var owner = new Owner();
            owner.setCode("o-" + code);
            doc.setOwner(owner);
        }
        inTransaction(() -> docs.insert(doc));
        var key = new Key();
        key.setCode(code);
        return key;
    }

    /** G1: every cached DOC row equals a fresh read of its key. */
    private static List<String> audit() {
        var violations = new ArrayList<String>();
        SppReadCache.audit((table, key, cached, expected) -> {
            var c = (Doc) cached;
            var e = (Doc) expected;
            String cachedName = c == null || c.getOwner() == null ? null : c.getOwner().getName();
            String freshName = e == null || e.getOwner() == null ? null : e.getOwner().getName();
            if ((c == null) != (e == null) || !Objects.equals(cachedName, freshName)
                    || c != null && !Objects.equals(c.getTitle(), e.getTitle()))
                violations.add(table + key + " cached owner.name=" + cachedName + " fresh=" + freshName);
        });
        return violations;
    }

    @Test void aRoleThatChangesAPlayedNestedObjectInPlaceMustNotChangeTheCachedRow() {
        var key = plant("d1", true);
        var first = peek.peek(key, null).page();
        assertNull(first.getOwner().getName());          // cache is now filled
        touch.touch(key, null);                          // the role changes owner.name in place (cache hit)
        var second = peek.peek(key, null).page();
        assertNull(second.getOwner().getName(), "second reader sees the first role write");
        assertEquals(List.of(), audit());
    }

    @Test void aRoleFilledOnACacheMissMustNotShareTheStoredCopy() {
        var key = plant("d1m", true);
        touch.touch(key, null);                          // first read misses: the row is loaded and stored
        var second = peek.peek(key, null).page();
        assertNull(second.getOwner().getName(), "second reader sees the role write made on the miss");
        assertEquals(List.of(), audit());
    }

    @Test void aPlayedRoleUpdateInATransactionWritesItsScalarBackAndLeavesTheCacheCorrect() {
        var key = plant("d2", true);
        assertEquals("t", peek.peek(key, null).page().getTitle());   // cache filled
        rename.rename(key, null);                        // fresh read, title and owner.name changed, update<Role>
        var row = inTransaction(() -> docs.findById("d2"));
        assertEquals("T2", row.getTitle());
        assertEquals("o-d2", row.getOwner().getCode());
        var again = peek.peek(key, null).page();         // the written key was invalidated
        assertEquals("T2", again.getTitle());
        assertNull(again.getOwner().getName());
        assertEquals(List.of(), audit());
    }

    @Test void aSameDomainEnumFactIsPlayedAsIs() {
        var key = plant("d5", true);
        assertEquals(Kind.FRAGILE, peek.peek(key, null).page().getKind());
    }

    @Test void aRowWithoutItsForeignKeyObjectPlaysANullFact() {
        var key = plant("d8", false);
        var page = peek.peek(key, null).page();
        assertEquals("d8", page.getCode());
        assertNull(page.getOwner());
        assertEquals(List.of(), audit());
    }

    @Test void M20_DateTimeFactsSurviveACacheHit() {
        var key = plant("instants", false);
        var first = peek.peek(key, null).page();
        var second = peek.peek(key, null).page();
        assertEquals(Instant.parse("2026-12-10T09:00:00.125Z"), second.getStamped());
        assertEquals(Instant.parse("2026-12-10T09:00:00Z"), second.getZero());
        assertEquals(Instant.parse("1969-12-31T23:59:59.875Z"), second.getPast());
        assertNull(second.getMissing());
        assertEquals(first.getStamped(), second.getStamped());
        assertEquals(first.getZero(), second.getZero());
        assertEquals(first.getPast(), second.getPast());
        assertEquals(List.of(), audit());
    }
}
