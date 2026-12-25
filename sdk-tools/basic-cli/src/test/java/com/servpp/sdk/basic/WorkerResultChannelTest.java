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
}
