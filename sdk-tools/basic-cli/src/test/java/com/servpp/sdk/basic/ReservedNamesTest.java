package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Every S++ keyword, and every SQL, Java and TypeScript reserved word, is a legal business name: a field and a local
 * with that name compiles, and the generated code, DDL and mappers on each emit target escape it.
 */
public class ReservedNamesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** The keywords of Spp.g4 that were once reserved everywhere; null, true and false stay reserved literals. */
    static final List<String> FREED_KEYWORDS = List.of("domain", "const", "Enum", "Entity", "Reference", "from", "business",
            "String", "quantum", "Role", "Contract", "short", "take", "as", "takeall", "mapsame", "Scenario", "serial",
            "parallel", "atomic", "require", "check", "if", "else", "while", "for", "switch", "break", "continue", "case",
            "default", "new", "query", "calculate", "update", "insert", "delete", "transaction", "REQUIRED", "REQUIRES_NEW",
            "NESTED", "identify", "bounds", "boolean", "char", "DateTime", "int", "long", "float", "double", "decimal",
            "BigDecimal", "BigInteger", "other");

    /** SQL (H2, PostgreSQL), Java and TypeScript reserved words that are not S++ keywords. */
    static final List<String> TARGET_RESERVED = List.of("limit", "order", "group", "user", "value", "select", "table", "key",
            "index", "where", "having", "union", "distinct", "count", "sum", "max", "min", "date", "time", "year", "month",
            "position", "name", "type", "row", "level", "comment", "end", "offset", "desc", "asc", "grant", "values", "left",
            "right", "join", "inner", "outer", "all", "any", "and", "or", "not", "in", "is", "like", "between", "exists",
            "primary", "unique", "references", "constraint", "column", "current_date", "current_user", "session_user",
            "timestamp", "interval", "fetch", "window", "with", "using", "over", "partition", "rows", "range", "cast",
            "extract", "trim", "set", "to", "into", "on", "only", "cross", "natural", "interface", "package",
            "public", "private", "static", "final", "void", "import", "export", "function", "var", "let", "typeof",
            "instanceof", "this", "super", "enum", "extends", "implements", "throws", "throw", "try", "catch", "finally",
            "return", "abstract", "native", "volatile", "synchronized", "transient", "assert", "goto", "protected", "yield",
            "async", "await", "of", "constructor", "prototype", "arguments", "eval", "delete", "length", "id");

    static List<String> names() {
        Set<String> names = new LinkedHashSet<>(FREED_KEYWORDS);
        names.addAll(TARGET_RESERVED);
        names.remove("enum");      // differs from Enum only by the case of its first letter; the model generator folds them
        names.remove("id");        // reserved for the technical key by the Spring and TypeScript targets; tested separately
        names.remove("delete");    // appears in FREED_KEYWORDS; kept once
        names.add("delete");
        return new ArrayList<>(names);
    }

    static String spp(List<String> names) {
        var fields = new StringBuilder();
        var copy = new StringBuilder();
        for (String n : names) {
            fields.append("    String ").append(n).append(";\n");
            copy.append("    String ").append(n).append(" = thing.").append(n).append(";\n")
                    .append("    thing.").append(n).append(" = ").append(n).append(" + renaming.suffix;\n");
        }
        return """
                domain kwnames;

                Entity Thing {
                    business("Thing number") String code;
                %s    quantum long stock;
                }

                Contract Renaming { String suffix; }

                atomic calculate relabel(Thing, Renaming) {
                %s}

                Scenario serial relabelThing(Thing, Renaming) {
                    findThing;
                    identify(thing);
                    relabel;
                    transaction { updateThing; }
                }

                Scenario serial openThing(Thing, Renaming) {
                    transaction { insertThing; }
                }
                """.formatted(fields, copy);
    }

    static final String APP = """
            domain kwnames;
            application kwApp { environment testing { deploy kwnames; } }
            tables entities {
                table THING(Thing) { primarykey(Thing.code); unique index byOrder(Thing.order, Thing.default); index (Thing.update); }
            }
            scope { local { relabel; openThing; relabelThing; } }
            """;

    static String spptest(List<String> names) {
        var given = new StringBuilder();
        var expect = new StringBuilder();
        for (String n : names) {
            given.append(" ").append(n).append(" = \"").append(n).append("1\";");
            expect.append("    expect Thing \"T1\".").append(n).append(" == \"").append(n).append("1+\";\n");
        }
        return """
                domain kwnames;
                application kwApp;

                test "Every keyword and reserved word works as a field and a local name" scenario relabelThing {
                    given Thing "T1" { code = "T1";%s }
                    request { thing = { code = "T1" }; renaming = { suffix = "+" } }
                    expect accepted;
                %s}
                """.formatted(given, expect);
    }

    private Path sources(String phyResource) throws Exception {
        var source = temporary.newFolder().toPath();
        List<String> names = names();
        Files.writeString(source.resolve("kwnames.spp"), spp(names));
        Files.writeString(source.resolve("kwnames.app"), APP);
        try (var input = getClass().getResourceAsStream(phyResource)) {
            Files.writeString(source.resolve("kwnames.phy"), new String(Objects.requireNonNull(input).readAllBytes())
                    .replace("datecase", "kwnames").replace("dateDb", "kwDb"));
        }
        return source;
    }

    @Test public void nativeTargetRunsEveryKeywordAndReservedWordAsAName() throws Throwable {
        var source = sources("/date-version-update/datecase.phy");
        var suite = temporary.newFile("kwnames.spptest").toPath();
        Files.writeString(suite, spptest(names()));
        assertEquals(1, runNativeSuite(source, suite));
    }

    @Test public void springTargetEmitsEveryKeywordAndReservedWordAsAName() throws Exception {
        var source = sources("/date-version-update/datecase.phy");
        Files.writeString(source.resolve("kwnames.spptest"), spptest(names()));
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client", "--group-id", "example.group", "--environment", "testing"});
        String mapper = Files.readString(output.resolve("src/main/resources/mappers/ThingMapper.xml"));
        assertTrue(mapper.contains("\"LIMIT\""));
        assertTrue(mapper.contains("\"ORDER\""));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    /** Emits the NestJS project; with -Dspp.ts.out=DIR the project is kept there for scripts/ts-parity/verify.sh style runs. */
    @Test public void tsTargetEmitsEveryKeywordAndReservedWordAsAName() throws Exception {
        var source = sources("/date-version-update/datecase.phy");
        Files.writeString(source.resolve("kwnames.spptest"), spptest(names()));
        String kept = System.getProperty("spp.ts.out");
        Path output = kept == null ? temporary.getRoot().toPath().resolve("emitted-ts") : Path.of(kept);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", output.toString(),
                "--environment", "testing"});
        String schema = Files.readString(output.resolve("schema.sql"));
        for (String word : List.of("LIMIT", "ORDER", "GROUP", "USER", "VALUE", "CONSTRUCTOR", "DEFAULT", "TRANSACTION"))
            assertTrue(word, schema.contains("\"" + word + "\" VARCHAR"));
        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules.contains("$local_limit") && rules.contains("$local_default") && rules.contains("$local_delete"));
    }

    private void verify(Path project) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new ArrayList<>(List.of("mvn", "-B", "verify"));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        Process maven = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(10, java.util.concurrent.TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
    }

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
