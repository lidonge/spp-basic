package com.servpp.sdk.compiler;

import com.servpp.sdk.LocalCompiler;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/** Every -Dspp.rule.* level given to the CLI reaches the compiler worker process. */
public class WorkerRuleForwardingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    public static final class Echo {
        public static void main(String[] args) {
            String echoed = System.getProperty("spp.rule.QUANTUM_UPDATE_STATEMENT") + "," + System.getProperty("spp.rule.require-enum")
                    + "," + System.getProperty("spp.rule.P0-a") + "," + System.getProperty("spp.other");
            try {
                java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("spp.worker.result")), echoed);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
    }

    @Test public void everyRuleLevelIsForwardedAndOtherPropertiesAreNot() throws Exception {
        var staging = temporary.getRoot().toPath();
        System.setProperty("spp.rule.QUANTUM_UPDATE_STATEMENT", "error");
        System.setProperty("spp.rule.require-enum", "warning");
        System.setProperty("spp.rule.P0-a", "warning");
        System.setProperty("spp.other", "x");
        try {
            var worker = LocalCompiler.startWorker(Echo.class, staging);
            assertEquals(0, worker.waitFor());
        } finally {
            for (String key : new String[]{"spp.rule.QUANTUM_UPDATE_STATEMENT", "spp.rule.require-enum", "spp.rule.P0-a", "spp.other"})
                System.clearProperty(key);
        }
        assertEquals("error,warning,warning,null", Files.readString(staging.resolve(".worker-result.json")));
    }
}
