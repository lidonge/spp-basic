package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** The hosted calculate and prefab deploy commands no longer exist, so the CLI treats them as unknown commands. */
public class RetiredCommandsCliTest {
    private String cli(String... args) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        java.util.Collections.addAll(cmd, "-cp", System.getProperty("java.class.path"), Main.class.getName());
        java.util.Collections.addAll(cmd, args);
        var process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        var text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertNotEquals(text, 0, process.waitFor());
        return text;
    }

    @Test public void calcAndPrefabDeployAreUnknownCommands() throws Exception {
        for (String command : new String[]{"calc", "prefab"}) {
            String text = cli(command, "deploy");
            assertTrue(text, text.contains("Unknown command; use --help."));
            assertFalse(text, text.contains("spp-distributed"));
            assertFalse(text, text.contains("EXTENSION_REQUIRED"));
        }
    }
}
