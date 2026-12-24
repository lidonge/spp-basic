package com.servpp.sdk.basic;

import com.servpp.sdk.LocalCompiler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** The worker result travels in a dedicated file; the JVM's own stdout log lines cannot corrupt it. */
public class WorkerResultChannelTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path minimalSource() throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("checks.spp"), """
                domain checks;
                Enum AccountError { NUMBER_REQUIRED:"E01", NOT_FOUND }
                Role Input { boolean valid; AccountError rejection; }
                atomic check checkAccount(Input) { require(input.valid, AccountError.NUMBER_REQUIRED); }
                """);
        return source;
    }

    /** -Xlog:gc makes the JVM itself write to fd 1, which System.setOut cannot intercept. */
    @Test public void jvmLogLinesOnStdoutDoNotBreakCheck() throws Exception {
        var compiler = new LocalCompiler(Duration.ofSeconds(120),
                staging -> LocalCompiler.startWorker(BasicCompilerWorker.class, staging, List.of("-Xlog:gc")));
        var result = compiler.execute("check", minimalSource(), temporary.getRoot().toPath().resolve("unused"),
                "com.servpp.generated", "", "develop", Map.of());
        assertEquals(true, result.get("checked"));
    }

    /** No result file named: fixed exit code 3 before stdin is read, and nothing on stdout. */
    @Test public void workerWithoutResultFileExitsThreeBeforeReadingStdin() throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path stdout = temporary.newFile().toPath();
        var worker = new ProcessBuilder(javaBin, "-cp", System.getProperty("java.class.path"), BasicCompilerWorker.class.getName())
                .redirectOutput(stdout.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectInput(ProcessBuilder.Redirect.PIPE).start();
        // stdin is deliberately left open: the worker must not wait for it.
        assertTrue(worker.waitFor(60, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(LocalCompiler.WORKER_NO_RESULT_FILE, worker.exitValue());
        assertEquals(3, worker.exitValue());
        assertEquals(0, Files.size(stdout));
        worker.getOutputStream().close();
    }

    /** Shared writer: UTF-8, no residue beside the result. */
    @Test public void writeWorkerResultIsUtf8AndLeavesNoTemporaryFile() throws Exception {
        Path dir = temporary.newFolder().toPath();
        Path file = dir.resolve(".worker-result.json");
        LocalCompiler.writeWorkerResult(file, "{\"message\":\"\u8d26\u6237\"}");
        assertEquals("{\"message\":\"\u8d26\u6237\"}", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
        try (var entries = Files.list(dir)) {
            assertEquals(List.of(".worker-result.json"), entries.map(p -> p.getFileName().toString()).toList());
        }
    }
}
