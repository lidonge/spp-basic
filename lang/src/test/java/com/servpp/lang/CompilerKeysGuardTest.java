package com.servpp.lang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Test;

/**
 * Owner rule (A-402): no hidden switches. Compiler code reads {@code spp.*} system properties only if the property is
 * registered in docs/reference/compiler-properties.md, and every {@code hosted.*} APP key the generator names is
 * documented in docs/reference/app-performance-keys.md. Counterpart of QService's QServiceKeysGuardTest.
 */
public class CompilerKeysGuardTest {
    private static final Pattern READ = Pattern.compile(
            "System\\.getProperty\\(|System\\.getenv\\(|Boolean\\.getBoolean\\(|Integer\\.getInteger\\(|Long\\.getLong\\(");
    private static final Pattern SPP_LITERAL = Pattern.compile("\"(spp\\.[A-Za-z0-9_.]*)\"");
    private static final Pattern HOSTED_LITERAL = Pattern.compile("\"(hosted\\.[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*)\"");

    private static final Pattern JDK_PROPERTY = Pattern.compile("getProperty\\(\"(java|user|os|line|file|path)\\.");
    private static final Pattern VARIABLE = Pattern.compile("(?:getProperty|getenv|getBoolean|getInteger|getLong)\\((\\w+)\\)");
    /**
     * Reads by variable that are not compiler switches: {@code ${name:default}} placeholders in PHY values (the name is the
     * user's own, SppDomain; read at run time by the generated application class, AppWiringEmit), and the forwarding of
     * the registered {@code spp.lint.*} family to the worker JVM (LocalCompiler).
     */
    private static final java.util.Set<String> FORWARDED = java.util.Set.of("SppDomain.java:propertyName", "LocalCompiler.java:key",
            "AppWiringEmit.java:key");

    private static String variable(String line) {
        Matcher m = VARIABLE.matcher(line);
        return m.find() ? m.group(1) : "?";
    }

    private static final List<Path> COMPILER_ROOTS = List.of(
            Path.of("src/main/java"), Path.of("../generator/src/main/java"), Path.of("../generator-api/src/main/java"),
            Path.of("../sdk-tools/compiler/src/main/java"), Path.of("../sdk-tools/basic-cli/src/main/java"),
            Path.of("../sdk-tools/java-project/src/main/java"), Path.of("../sdk-tools/spp-migrate/src/main/java"),
            Path.of("../sdk-tools/language-server/src/main/java"));

    private static List<Path> javaFiles(List<Path> roots) throws IOException {
        List<Path> result = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(p -> p.toString().endsWith(".java")).forEach(result::add);
            }
        }
        return result;
    }

    @Test
    public void compilerReadsOnlyRegisteredSystemProperties() throws IOException {
        Path doc = Path.of("../docs/reference/compiler-properties.md");
        assertTrue("missing " + doc, Files.exists(doc));
        String registry = Files.readString(doc);
        List<String> offenders = new ArrayList<>();
        for (Path file : javaFiles(COMPILER_ROOTS)) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!READ.matcher(line).find()) continue;
                Matcher literal = SPP_LITERAL.matcher(line);
                boolean found = false;
                while (literal.find()) {
                    found = true;
                    if (!registry.contains("`" + literal.group(1) + "`")) offenders.add(file + ":" + (i + 1) + " " + literal.group(1));
                }
                if (!found && !JDK_PROPERTY.matcher(line).find() && !FORWARDED.contains(file.getFileName() + ":" + variable(line)))
                    offenders.add(file + ":" + (i + 1) + " (property name is not a spp.* literal)");
            }
        }
        assertEquals("register the property in docs/reference/compiler-properties.md or remove it", List.of(), offenders);
    }

    @Test
    public void everyHostedKeyTheGeneratorNamesIsDocumented() throws IOException {
        String doc = Files.readString(Path.of("../docs/reference/app-performance-keys.md"));
        List<String> missing = new ArrayList<>();
        for (Path file : javaFiles(List.of(Path.of("src/main/java"), Path.of("../generator/src/main/java")))) {
            Matcher literal = HOSTED_LITERAL.matcher(Files.readString(file));
            while (literal.find()) {
                String key = literal.group(1);
                // hosted.book.* is derived internally from the collection bindings and is an error in APP
                if (key.startsWith("hosted.book.")) continue;
                if (!doc.contains("`" + key + "`") && !missing.contains(key)) missing.add(key);
            }
        }
        assertEquals("document the key in docs/reference/app-performance-keys.md", List.of(), missing);
    }
}
