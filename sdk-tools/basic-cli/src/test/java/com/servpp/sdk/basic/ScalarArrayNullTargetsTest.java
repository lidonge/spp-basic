package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.model.MultipleFailureException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A null element of a scalar array (String, long, int, decimal, boolean, Date, enum) is kept, at its position, through a
 * request, the stored row and the reply (box.spptest), and through a request and reply with no storage (echo.spptest). Native keeps it; Spring and TypeScript must agree (DateTime[] is covered by
 * the DateTime tests). The Date case also checks the ISO text of the element after the null.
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

    private static void checkItems(JsonNode properties) {
        for (String name : new String[]{"names", "counts", "sizes", "amounts", "flags", "days", "kinds"}) {
            var array = properties.path(name);
            assertTrue(name + ": " + array, array.path("items").path("nullable").asBoolean());
            assertFalse(name + ": " + array, array.path("nullable").asBoolean());
        }
    }

    @Test public void nativeOpenApiMarksScalarItemsNullable() throws Exception {
        var output = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", fixture().toString(), "--output", output.toString(),
                "--environment", "testing"});
        for (String spec : new String[]{"openapi/box.spp.yaml", "openapi/http/box.spp.yaml"}) {
            var api = io.swagger.v3.core.util.Yaml.mapper().readTree(output.resolve(spec).toFile());
            checkItems(api.at("/components/schemas/Box/properties"));
        }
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
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = output.resolve("src/test/java/com/servpp/generated/box/ScalarArraySchemaTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/ScalarArraySchemaTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void typeScriptKeepsNullElements() throws Exception {
        var output = build("ts-nest");
        var schemas = new ObjectMapper().readTree(output.resolve("openapi.json").toFile()).at("/components/schemas");
        for (String name : new String[]{"box.echoRequest", "box.echoResponse"})
            checkItems(schemas.path(name).at("/properties/box/properties"));
        // Vitest does not type-check: the generated model must also admit the null element in its types
        String model = Files.readString(output.resolve("src/model.ts"));
        for (String shape : new String[]{"names: (string | null)[]", "counts: (Decimal | null)[]", "sizes: (Decimal | null)[]",
                "amounts: (Decimal | null)[]", "flags: (boolean | null)[]", "days: (string | null)[]", "kinds: (Kind | null)[]"})
            assertTrue("model.ts declares " + shape, model.contains(shape));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database != null) FailRestoreTsTargetTest.run(output, database, "scalar-array-null", 15);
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
