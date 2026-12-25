package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.model.MultipleFailureException;

import static org.junit.Assert.assertEquals;

/**
 * A null element of a scalar array (String, long, int, decimal, boolean, Date, enum) is kept, at its position, through a
 * request, the stored row and the reply (box.spptest), and through a request and reply with no storage (echo.spptest). Native keeps it; Spring and TypeScript must agree (DateTime[] is covered by
 * the DateTime tests). The Date case checks size and the null only: the native suite reads a Date element of a reply as
 * [y,m,d], a separate matter.
 */
public class ScalarArrayNullTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture() { return Path.of("src", "test", "resources", "scalar-array-null").toAbsolutePath(); }

    private Path build(String target) throws Exception {
        var output = temporary.getRoot().toPath().resolve("box-" + target);
        Main.run(new String[]{"build", "--target", target, "--source", fixture().toString(), "--tests", fixture().toString(),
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
        TakeValueCopyTest.runTs(build("ts-nest"));
    }
}
