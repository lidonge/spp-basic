package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * To change the order key of a member of an ordered collection, remove it, assign the key and add it back: the member
 * then takes its place by the new key (after members with an equal key). Native generation is the reference.
 */
public class OrderKeyReinsertTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void nativeRemoveAssignAddOrdersByTheNewKey() throws Throwable {
        Path source = Path.of("src", "test", "resources", "order-key-reinsert").toAbsolutePath();
        assertEquals(3, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("rekey.spptest")));
    }

    /** The same through the system library class an APP binds (the class that gets the key index). */
    @Test public void nativeRemoveAssignAddOrdersByTheNewKeyInABoundLinkedQueue() throws Throwable {
        Path source = Path.of("src", "test", "resources", "order-key-reinsert-bound").toAbsolutePath();
        Path output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        try (var files = java.nio.file.Files.walk(output)) {
            assertTrue("the binding reaches the generated code", files.filter(file -> file.toString().endsWith(".java"))
                    .anyMatch(file -> read(file).contains("spp.lib.LinkedOrderedQueue")));
        }
        assertEquals(3, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("rekey.spptest")));
    }

    /**
     * A unique ordered collection bound to the indexed queue: removed, rekeyed and added back, the element is found by
     * its new key and not by its old one, in the same service and in the next one, through the copies the runtime makes
     * without a checkpoint; nothing reports a changed key. An element rekeyed while it is still in another owner's
     * collection fails a lookup by its old key there (ORDER_KEY_CHANGED).
     */
    @Test public void nativeBoundUniqueQueueFindsTheNewKeyAfterRemoveAssignAdd() throws Throwable {
        Path source = Path.of("src", "test", "resources", "order-key-index-bound").toAbsolutePath();
        Path output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        try (var files = java.nio.file.Files.walk(output)) {
            assertTrue("lookups go through findByKey", files.filter(file -> file.toString().endsWith(".java"))
                    .anyMatch(file -> read(file).contains("findByKey(")));
        }
        assertEquals(2, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("okindex.spptest")));
    }

    /**
     * A storage-numbered unique collection (APP number(...) place) bound to the indexed queue: the number is allocated
     * before the member is inserted, so members carry their key in the queue.
     */
    @Test public void nativeNumberedMembersInABoundQueue() throws Throwable {
        Path input = temporary.newFolder("numbered").toPath();
        Path fixture = Path.of("src", "test", "resources", "ngr-gaps", "members").toAbsolutePath();
        for (var file : java.util.List.of("book.app", "book.phy", "book.spp", "book.spptest"))
            java.nio.file.Files.copy(fixture.resolve(file), input.resolve(file));
        java.nio.file.Files.writeString(input.resolve("book.app"), """
                bind Account.holds implementation "spp.lib.LinkedOrderedQueue" { };
                bind Schedule.queue implementation "spp.lib.LinkedOrderedQueue" { };
                """, java.nio.file.StandardOpenOption.APPEND);
        assertEquals(6, TakeValueCopyTest.runNativeSuite(temporary, input, input.resolve("book.spptest")));
    }

    private static String read(Path file) {
        try { return java.nio.file.Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
}
