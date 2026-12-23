package com.servpp.sdk.basic;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * An APP {@code @payload} entry names a direct field of a participant. A field reached through a reference
 * (Cart.buyer.membershipNumber) is refused on every target instead of being written to the wrong object.
 */
public class GraphPathPayloadTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    record Run(int exit, String output, Path out) { }

    /** Petstore with one more APP interface block on petshop. The business sources are copied, never changed. */
    private Path petstore(String interfaceBlock) throws Exception {
        Path demo = Path.of("../../examples/demos/petstore/src/main").toAbsolutePath().normalize();
        Path copy = temporary.newFolder().toPath().resolve("main");
        try (var walk = Files.walk(demo)) {
            for (Path file : walk.toList()) {
                Path target = copy.resolve(demo.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
        Path app = copy.resolve("spp/petshop/petshop.app");
        Files.writeString(app, Files.readString(app) + "\n" + interfaceBlock + "\n");
        return copy.resolve("spp");
    }

    static Run cli(Path out, String... arguments) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String pkg : List.of("api", "code", "file", "parser", "tree", "util"))
            cmd.add("--add-exports=jdk.compiler/com.sun.tools.javac." + pkg + "=ALL-UNNAMED");
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
        cmd.addAll(List.of(arguments));
        var process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        return new Run(process.waitFor(), output, out);
    }

    private Run build(Path source, String target) throws Exception {
        Path out = temporary.newFolder().toPath().resolve(target);
        return cli(out, "build", "--target", target, "--source", source.toString(), "--out", out.toString());
    }

    private Run nativeGenerate(Path source) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("native");
        return cli(out, "generate", "--source", source.toString(), "--output", out.toString());
    }

    private static final String REQUEST = """
            @parameter(path="carts/{m}", method="GET")
            @payload(request="Cart.buyer.membershipNumber=path.m")
            {
                readShopCart;
            }""";

    private static final String RESPONSE = """
            @parameter(path="carts/mine", method="POST")
            @payload(request="Cart.buyer=body.buyer", response="member=Cart.buyer.membershipNumber")
            {
                readShopCart;
            }""";

    @Test public void aRequestFieldThroughAReferenceIsRefusedOnEveryTarget() throws Exception {
        Path source = petstore(REQUEST);
        var spring = build(source, "spring-mybatis");
        assertNotEquals(spring.output(), 0, spring.exit());
        assertTrue(spring.output(), spring.output().contains("nested or unknown REST projection Cart.buyer.membershipNumber on readShopCart"));
        var ts = build(source, "ts-nest");
        assertNotEquals(ts.output(), 0, ts.exit());
        assertTrue(ts.output(), ts.output().contains("APP payload field Cart.buyer.membershipNumber on readShopCart"));
        var local = nativeGenerate(source);
        assertNotEquals(local.output(), 0, local.exit());
        assertTrue(local.output(), local.output().contains("nested or unknown APP payload field Cart.buyer.membershipNumber on "));
        assertFalse(local.output(), local.output().contains("NullPointerException") || local.output().contains("because \\\"field\\\" is null"));
    }

    @Test public void aResponseFieldThroughAReferenceIsRefusedByTsAndReadThroughTheReferenceBySpring() throws Exception {
        Path source = petstore(RESPONSE);
        var ts = build(source, "ts-nest");
        assertNotEquals(ts.output(), 0, ts.exit());
        assertTrue(ts.output(), ts.output().contains("APP payload field Cart.buyer.membershipNumber on readShopCart"));
        // Spring's response projection walks the path itself (unchanged): it reads the buyer's number, never "buyer.membershipNumber".
        var spring = build(source, "spring-mybatis");
        assertEquals(spring.output(), 0, spring.exit());
        String controller = Files.readString(spring.out().resolve("src/main/java/com/servpp/generated/petshop/ReadShopCartController.java"));
        assertTrue(controller, controller.contains("result.cart().getBuyer().getMembershipNumber()"));
    }
}
