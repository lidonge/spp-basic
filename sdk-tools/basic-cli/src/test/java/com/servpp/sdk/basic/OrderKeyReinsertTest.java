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

    private static String read(Path file) {
        try { return java.nio.file.Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
}
