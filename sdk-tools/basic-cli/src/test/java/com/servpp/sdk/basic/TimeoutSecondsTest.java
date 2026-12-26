package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import com.servpp.sdk.LocalCompiler;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimeoutSecondsTest {
    @Test void defaultRemains120Seconds() throws Exception {
        assertEquals(Duration.ofSeconds(120), Main.timeoutLimit(Map.of()));
    }

    @Test void accepts600SecondsAndUsesItAsTheCompilerLimit() throws Exception {
        Duration limit = Main.timeoutLimit(Map.of("--timeout-seconds", "600"));
        assertEquals(Duration.ofSeconds(600), limit);
        assertDoesNotThrow(() -> new LocalCompiler(limit, staging -> {
            throw new IOException("worker must not start in this unit test");
        }));
    }

    @Test void rejectsValuesOutsideTheSupportedRange() {
        for (String value : new String[]{"0", "3601"}) {
            CompilationException error = assertThrows(CompilationException.class,
                    () -> Main.timeoutLimit(Map.of("--timeout-seconds", value)));
            assertEquals("INVALID_ARGUMENT", error.code());
        }
    }

    @Test void helpShowsTheSupportedRange() throws Exception {
        assertTrue(Main.run(new String[]{"--help"}).get("usage").toString().contains("--timeout-seconds 1..3600"));
    }
}
