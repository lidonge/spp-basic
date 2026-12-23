package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * The Spring target must emit the same bytes on every run. Immutable collections such as {@code Map.copyOf}
 * iterate in an order randomised per JVM, so the check generates petstore in separate JVMs.
 */
public class SpringDeterministicOutputTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path generate(String name) throws Exception {
        Path source = Path.of("../../examples/demos/petstore/src/main/spp").toAbsolutePath().normalize();
        Path out = temporary.getRoot().toPath().resolve(name);
        var cmd = new ArrayList<String>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String pkg : List.of("api", "code", "file", "parser", "tree", "util"))
            cmd.add("--add-exports=jdk.compiler/com.sun.tools.javac." + pkg + "=ALL-UNNAMED");
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName(), "build", "--target",
                "spring-mybatis", "--source", source.toString(), "--out", out.toString()));
        var process = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
        return out;
    }

    private static TreeMap<String, String> files(Path root) throws Exception {
        var result = new TreeMap<String, String>();
        try (var walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList())
                result.put(root.relativize(file).toString(), Files.readString(file));
        }
        return result;
    }

    @Test public void petstoreSpringOutputIsIdenticalAcrossJvms() throws Exception {
        var first = files(generate("run1"));
        assertFalse(first.isEmpty());
        for (String run : List.of("run2", "run3")) {
            var next = files(generate(run));
            assertEquals(first.keySet(), next.keySet());
            for (var entry : first.entrySet()) assertEquals(entry.getKey(), entry.getValue(), next.get(entry.getKey()));
        }
    }

    @Test public void routePathVariablesAreSimpleNames() throws Exception {
        // SHOP_CARTS is keyed by Cart.buyer (a reference), i.e. buyer.membershipNumber: that must not become
        // {buyer.membershipNumber}, which Spring rejects (PatternParseException) so the context never starts.
        var pattern = java.util.regex.Pattern.compile("Mapping\\((?:[^\"]*path = )?\"([^\"]*\\{[^}]*\\.[^}]*}[^\"]*)\"");
        var bad = new ArrayList<String>();
        for (var entry : files(generate("routes")).entrySet()) {
            if (!entry.getKey().endsWith(".java")) continue;
            var matcher = pattern.matcher(entry.getValue());
            while (matcher.find()) bad.add(entry.getKey() + ": " + matcher.group(1));
        }
        assertTrue(String.join("\n", bad), bad.isEmpty());
    }

    @Test public void crossDomainProviderViewFollowsDeclarationOrder() throws Exception {
        var text = files(generate("order")).get("src/main/java/com/servpp/generated/petshop/RegisterShopCustomerService.java");
        int previous = -1;
        // Person declares customerNumber, name, email, address in this order.
        for (String property : List.of("CustomerNumber", "Name", "Email", "Address")) {
            int at = text.indexOf("callView0.set" + property + "(");
            assertTrue(property, at > previous);
            previous = at;
        }
    }
}
