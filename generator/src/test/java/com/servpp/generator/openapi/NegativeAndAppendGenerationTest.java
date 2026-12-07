package com.servpp.generator.openapi;

import com.servpp.lang.*;
import com.servpp.lang.models.*;
import java.nio.file.*;
import java.net.URLClassLoader;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

/** Negative constants, unary minus and {@code xs += {field: value}}: generated Java compiles and executes. */
public class NegativeAndAppendGenerationTest {
    private static final String DOMAIN = """
            domain rules;
            const int NOT_FOUND = -1;
            const long BIG_NEGATIVE = -3000000000;
            const decimal NEG_RATE = -0.5;
            Role Line { BigDecimal(12,2) amount; int n; String code; }
            Role Order short order {
                Line[] lines; int count; int index; long big; BigDecimal(12,2) fee; BigDecimal(12,2) net; BigDecimal(12,2) scaled; boolean low;
            }
            atomic calculate negatives(Order) {
                order.index = NOT_FOUND;
                order.big = BIG_NEGATIVE;
                order.net = -order.fee;
                order.low = order.net > -100;
                order.count = - -order.count;
                order.scaled = order.fee * NEG_RATE - -1;
                order.index = order.count - NOT_FOUND;
            }
            atomic calculate fees(Order) {
                order.lines += {amount: order.fee, n: 1, code: "FEE"};
                order.lines += {n: -2};
                order.lines += {};
            }
            """;

    private static String body(SppDomain domain, String service) {
        return ((SppService) domain.getSppClass(service)).getPhysicalJavaStatements().stream()
                .map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test public void generatedNegativesAndObjectLiteralAppendExecute() throws Exception {
        Path source = Files.createTempFile("spp-negative-append", ".spp");
        Files.writeString(source, DOMAIN);
        SppProject project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        var errors = new java.util.ArrayList<>(DomainDeploymentValidator.validate(project));
        errors.addAll(domain.validateAppDeclarations());
        assertTrue(errors.toString(), errors.isEmpty());
        String negatives = body(domain, "Negatives"), fees = body(domain, "Fees");
        Path root = Files.createTempDirectory("spp-negative-append-java");
        Path fixture = root.resolve("NegativeFixture.java");
        Files.writeString(fixture, """
                import java.math.BigDecimal;
                public class NegativeFixture {
                    public static class Line {
                        BigDecimal amount; Integer n; String code;
                        public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal v) { amount = v; }
                        public Integer getN() { return n; } public void setN(Integer v) { n = v; }
                        public String getCode() { return code; } public void setCode(String v) { code = v; }
                    }
                    public static class Order {
                        java.util.List<Line> lines = new java.util.ArrayList<>(); Integer count = 7, index; Long big; BigDecimal fee, net, scaled; Boolean low;
                        public java.util.List<Line> getLines() { return lines; } public void setLines(java.util.List<Line> v) { lines = v; }
                        public Integer getCount() { return count; } public void setCount(Integer v) { count = v; }
                        public Integer getIndex() { return index; } public void setIndex(Integer v) { index = v; }
                        public Long getBig() { return big; } public void setBig(Long v) { big = v; }
                        public BigDecimal getFee() { return fee; } public void setFee(BigDecimal v) { fee = v; }
                        public BigDecimal getNet() { return net; } public void setNet(BigDecimal v) { net = v; }
                        public BigDecimal getScaled() { return scaled; } public void setScaled(BigDecimal v) { scaled = v; }
                        public Boolean getLow() { return low; } public void setLow(Boolean v) { low = v; }
                    }
                    public static String negatives(String fee) {
                        Order order = new Order(); order.fee = new BigDecimal(fee);
                        %s
                        return order.index + "|" + order.big + "|" + order.net + "|" + order.low + "|" + order.count + "|" + order.scaled;
                    }
                    public static String fees(String fee) {
                        Order order = new Order(); order.fee = new BigDecimal(fee);
                        order.lines.add(new Line());
                        order.lines.get(0).code = "OLD";
                        %s
                        StringBuilder text = new StringBuilder();
                        for (Line line : order.lines) text.append(line.code).append(':').append(line.n).append(':').append(line.amount).append(';');
                        return text.toString();
                    }
                }
                """.formatted(negatives, fees));
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString());
        assertEquals(negatives + "\n" + fees + "\n" + out, 0, compiled);
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var type = loader.loadClass("NegativeFixture");
            // fee 12.50: net -12.50 > -100; scaled = 12.50 * -0.5 - (-1) = -5.25
            assertEquals("8|-3000000000|-12.50|true|7|-5.25", type.getMethod("negatives", String.class).invoke(null, "12.50"));
            assertEquals("-150.00 is below the -100 line", "8|-3000000000|-150.00|false|7|-74.00", type.getMethod("negatives", String.class).invoke(null, "150"));
            // unlisted fields default: no code and no amount, n unset
            assertEquals("OLD:null:null;FEE:1:12.50;null:-2:null;null:null:null;", type.getMethod("fees", String.class).invoke(null, "12.50"));
        }
    }
}
