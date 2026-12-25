package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.model.MultipleFailureException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A null element of a scalar array (String, long, int, decimal, boolean, Date, enum) is kept, at its position, through a
 * request, the stored row and the reply (box.spptest), and through a request and reply with no storage (echo.spptest). Native keeps it; Spring and TypeScript must agree (DateTime[] is covered by
 * the DateTime tests). The Date case checks size and the null only: the native suite reads a Date element of a reply as
 * [y,m,d], a separate matter.
 */
public class ScalarArrayNullTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture() { return Path.of("src", "test", "resources", "scalar-array-null").toAbsolutePath(); }

    private static Path played() { return Path.of("src", "test", "resources", "scalar-array-null-played").toAbsolutePath(); }

    private Path build(String target) throws Exception { return build(fixture(), target); }

    private Path build(Path source, String target) throws Exception {
        var output = temporary.newFolder().toPath().resolve("out-" + target);
        Main.run(new String[]{"build", "--target", target, "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        return output;
    }

    /** One suite per case, so a failure names every array type that loses its null element. */
    @Test public void nativeKeepsNullElements() throws Throwable {
        var failures = new ArrayList<Throwable>();
        int index = 0;
        for (String file : new String[]{"box.spptest", "echo.spptest"}) {
            String suite = Files.readString(fixture().resolve(file));
            String header = suite.substring(0, suite.indexOf("test \""));
            for (String body : suite.substring(header.length()).split("(?m)^(?=test \")")) {
                var source = temporary.newFolder("native-" + index++).toPath();
                for (String name : new String[]{"box.spp", "box.app", "box.phy"}) Files.copy(fixture().resolve(name), source.resolve(name));
                Files.writeString(source.resolve(file), header + body);
                try {
                    assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve(file)));
                } catch (Throwable failure) {
                    failures.add(new AssertionError(file + ": " + body.lines().findFirst().orElse(body), failure));
                }
            }
        }
        MultipleFailureException.assertEmpty(failures);
    }

    @Test public void springKeepsNullElements() throws Exception {
        var output = build("spring-mybatis");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
    }

    @Test public void typeScriptKeepsNullElements() throws Exception {
        var output = build("ts-nest");
        // Vitest does not type-check: the generated model must also admit the null element in its types
        String model = Files.readString(output.resolve("src/model.ts"));
        for (String shape : new String[]{"names: (string | null)[]", "counts: (Decimal | null)[]", "sizes: (Decimal | null)[]",
                "amounts: (Decimal | null)[]", "flags: (boolean | null)[]", "days: (string | null)[]", "kinds: (Kind | null)[]"})
            assertTrue("model.ts declares " + shape, model.contains(shape));
        TakeValueCopyTest.runTs(output);
    }

    /** A role played by a fact of another domain reads the provider row: its null elements stay too. */
    @Test public void nativeKeepsNullElementsOfAPlayedRole() throws Throwable {
        assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, played(), played().resolve("played.spptest")));
    }

    @Test public void springKeepsNullElementsOfAPlayedRole() throws Exception {
        var output = build(played(), "spring-mybatis");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
    }

    @Test public void typeScriptKeepsNullElementsOfAPlayedRole() throws Exception {
        TakeValueCopyTest.runTs(build(played(), "ts-nest"));
    }
}
