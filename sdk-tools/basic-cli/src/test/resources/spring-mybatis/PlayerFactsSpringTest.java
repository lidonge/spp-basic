package com.servpp.generated.shelf;

import com.servpp.generated.SppReadCache;
import java.util.ArrayList;
import java.util.List;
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

    @Test void aRoleThatChangesAPlayedNestedObjectInPlaceMustNotChangeTheCachedRow() {
        var doc = new Doc();
        doc.setCode("d1");
        doc.setTitle("t");
        var owner = new Owner();
        owner.setCode("o1");
        doc.setOwner(owner);
        new TransactionTemplate(transactions).executeWithoutResult(s -> docs.insert(doc));
        var key = new Key();
        key.setCode("d1");

        var first = peek.peek(key, null).page();
        assertNull(first.getOwner().getName());          // cache is now filled
        touch.touch(key, null);                          // the role changes owner.name in place
        var second = peek.peek(key, null).page();

        var violations = new ArrayList<String>();
        SppReadCache.audit((table, k, cached, expected) -> {
            var c = (Doc) cached; var e = (Doc) expected;
            if (c == null || e == null ? c != e : !java.util.Objects.equals(c.getOwner().getName(), e.getOwner().getName()))
                violations.add(table + k + " cached owner.name=" + (c == null ? null : c.getOwner().getName())
                        + " fresh=" + (e == null ? null : e.getOwner().getName()));
        });
        assertNull(second.getOwner().getName(), "second reader sees the first role write");
        assertEquals(List.of(), violations);
    }
}
