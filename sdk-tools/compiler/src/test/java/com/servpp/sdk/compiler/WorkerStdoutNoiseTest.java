package com.servpp.sdk.compiler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.sdk.LocalCompiler;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Anything a worker prints on stdout (JVM log lines, library output) must not reach the result the parent reads. */
public class WorkerStdoutNoiseTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    public static final class Noisy {
        public static void main(String[] args) throws Exception {
            System.out.println("[0.011s][warning][perf,memops] Cannot use file /tmp/hsperfdata_x/228 because it is locked by another process (errno = 11)");
            Files.writeString(Path.of(System.getProperty("spp.worker.result")), "{\"ok\":true}");
        }
    }

    @Test public void resultIsTheDedicatedFileNotStdout() throws Exception {
        var staging = temporary.getRoot().toPath();
        var worker = LocalCompiler.startWorker(Noisy.class, staging);
        assertEquals(0, worker.waitFor());
        String result = Files.readString(staging.resolve(".worker-result.json"));
        assertEquals("{\"ok\":true}", result);
        assertTrue(new ObjectMapper().readTree(result).path("ok").asBoolean());
    }
}
