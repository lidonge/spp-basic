package com.servpp.sdk.basic;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A take never maps a source fact onto a quantum role fact (a position of the role player itself): it is an error, not a silent skip. */
public class TakeQuantumTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private String failure(String take) throws Exception {
        Path source = temporary.newFolder().toPath();
        Path fixture = Path.of("src", "test", "resources", "take-quantum-skip").toAbsolutePath();
        Files.writeString(source.resolve("model.spp"), Files.readString(fixture.resolve("model.spp")) + take);
        for (String name : java.util.List.of("ledger.app", "ledger.phy")) Files.copy(fixture.resolve(name), source.resolve(name));
        var captured = new java.io.ByteArrayOutputStream();
        var previousOut = System.out;
        var previousErr = System.err;
        try (var stream = new java.io.PrintStream(captured, true)) {
            System.setOut(stream);
            System.setErr(stream);
            Main.run(new String[]{"generate", "--source", source.toString(), "--output",
                    temporary.getRoot().toPath().resolve("out").toString(), "--environment", "develop"});
            return null;
        } catch (Throwable error) {
            return error.getMessage() + "\n" + captured;
        } finally {
            System.setOut(previousOut);
            System.setErr(previousErr);
        }
    }

    private static final String HELD = """
            Role Held short held { String code; quantum long cash; long limit; }
            take Account as Held { mapsame; }
            """;

    @Test public void valueTakeOntoAQuantumRoleFactIsRejected() throws Exception {
        // The diagnostic text goes to the build log: "A take copies no quantum fact: Account.cash onto Held.cash is a position ..."
        String message = failure(HELD + "atomic calculate hold(Account, Held) { held = account; }\n");
        assertTrue("the assignment must fail the build", message != null);
    }

    @Test public void theSameTakeWithoutAValueUseCompiles() throws Exception {
        String message = failure(HELD);
        assertTrue(String.valueOf(message), message == null);
    }

    @Test public void quantumToPlainRoleFactStillMaps() throws Exception {
        String message = failure("");
        assertTrue(String.valueOf(message), message == null);
    }
}
