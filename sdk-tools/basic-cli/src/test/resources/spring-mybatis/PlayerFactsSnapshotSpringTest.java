package com.servpp.generated.crate;

import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
/**
 * A role played by a fresh row in a transaction: the read baseline of update<Role> must not share the role's nested
 * objects, or an in-place change of a nested fact makes the baseline differ from the stored row (a false conflict).
 */
class PlayerFactsSnapshotSpringTest {
    @Autowired BoxMapper boxes;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MarkService mark;
    @Autowired PeekService peek;

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    @Test void aRoleThatChangesANestedFactInPlaceIsNeitherAConflictNorWrittenThroughASharedObject() {
        var box = new Box();
        box.setCode("b1");
        box.setLabel("L");
        var tag = new Tag();
        tag.setName("n");
        box.setTag(tag);
        box.setMarks(new String[]{"a"});
        inTransaction(() -> boxes.insert(box));
        var key = new Key();
        key.setCode("b1");

        mark.mark(key, null);                            // label = "L2"; tag.name = "X" in place; update<Role>
        var row = inTransaction(() -> boxes.findById("b1"));
        assertEquals("L2", row.getLabel());
        assertArrayEquals(new String[]{"a"}, row.getMarks());
        // As on the native target: update<Role> writes the mapped ordinary columns back; the role's in-place change of
        // the inline nested fact tag.name does not reach the row through a shared object.
        assertEquals("n", row.getTag().getName(), "the role's in-place nested change leaked into the written row");
        var lid = peek.peek(key, null).lid();
        assertEquals("L2", lid.getLabel());
        assertArrayEquals(new String[]{"a"}, lid.getMarks());
        assertEquals("n", lid.getTag().getName());
    }
}
