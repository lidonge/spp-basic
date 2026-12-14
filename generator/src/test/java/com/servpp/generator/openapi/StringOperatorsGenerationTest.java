package com.servpp.generator.openapi;

import com.servpp.lang.*;
import com.servpp.lang.models.*;
import java.nio.file.*;
import java.net.URLClassLoader;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

/** String operators v1: generated Java compiles and executes with the defined results and rejection codes. */
public class StringOperatorsGenerationTest {
    private static final String DOMAIN = """
            domain rules;
            Role Text short text {
                String a; String b; String[] codes; int[] numbers;
                int i; int j; int length; int whole; long big; decimal(12,2) amount; decimal(30,10) exact;
                boolean digital; boolean ascii; boolean same; boolean inside; boolean member; boolean numberMember; boolean less;
                String at; String slice; String head; String tail; String joined; String described;
            }
            atomic calculate textOps(Text) {
                text.length = text.a.length;
                text.digital = text.a.isDigital;
                text.ascii = text.a.isAsciiDigits;
                text.same = text.a ~= text.b;
                text.inside = text.b in text.a;
                text.member = text.b in text.codes;
                text.numberMember = text.i in text.numbers;
                text.less = text.a<text.i:text.j> < text.b;
                text.at = text.a<text.i>;
                text.slice = text.a<text.i:text.j>;
                text.head = text.a<:text.j>;
                text.tail = text.a<text.i:>;
                text.joined = text.a + text.b;
                text.described = text.a + text.i + text.amount;
            }
            atomic calculate numbers(Text) {
                text.exact = #text.a + 10;
                text.amount = #text.a * #text.b;
                text.whole = #text.a;
                text.big = #text.b + 1;
            }
            """;

    private static String body(SppDomain domain, String service) {
        return ((SppService) domain.getSppClass(service)).getPhysicalJavaStatements().stream()
                .map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test public void generatedStringOperatorsExecute() throws Exception {
        Path source = Files.createTempFile("spp-text-ops", ".spp");
        Files.writeString(source, DOMAIN);
        SppProject project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        String ops = body(domain, "TextOps"), numbers = body(domain, "Numbers");
        Path root = Files.createTempDirectory("spp-text-ops-java");
        Path fixture = root.resolve("TextFixture.java");
        Files.writeString(fixture, """
                import java.math.BigDecimal;
                public class TextFixture {
                    public static class Text {
                        String a, b, at, slice, head, tail, joined, described; String[] codes; Integer[] numbers;
                        Integer i = 0, j = 0, length, whole; Long big; BigDecimal amount, exact;
                        Boolean digital, ascii, same, inside, member, numberMember, less;
                        public String getA() { return a; } public String getB() { return b; }
                        public String[] getCodes() { return codes; } public Integer[] getNumbers() { return numbers; }
                        public Integer getI() { return i; } public Integer getJ() { return j; }
                        public Integer getLength() { return length; } public void setLength(Integer v) { length = v; }
                        public Integer getWhole() { return whole; } public void setWhole(Integer v) { whole = v; }
                        public Long getBig() { return big; } public void setBig(Long v) { big = v; }
                        public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal v) { amount = v; }
                        public BigDecimal getExact() { return exact; } public void setExact(BigDecimal v) { exact = v; }
                        public Boolean getDigital() { return digital; } public void setDigital(Boolean v) { digital = v; }
                        public Boolean getAscii() { return ascii; } public void setAscii(Boolean v) { ascii = v; }
                        public Boolean getSame() { return same; } public void setSame(Boolean v) { same = v; }
                        public Boolean getInside() { return inside; } public void setInside(Boolean v) { inside = v; }
                        public Boolean getMember() { return member; } public void setMember(Boolean v) { member = v; }
                        public Boolean getNumberMember() { return numberMember; } public void setNumberMember(Boolean v) { numberMember = v; }
                        public Boolean getLess() { return less; } public void setLess(Boolean v) { less = v; }
                        public String getAt() { return at; } public void setAt(String v) { at = v; }
                        public String getSlice() { return slice; } public void setSlice(String v) { slice = v; }
                        public String getHead() { return head; } public void setHead(String v) { head = v; }
                        public String getTail() { return tail; } public void setTail(String v) { tail = v; }
                        public String getJoined() { return joined; } public void setJoined(String v) { joined = v; }
                        public String getDescribed() { return described; } public void setDescribed(String v) { described = v; }
                    }
                    public static String ops(String a, String b, int i, int j) {
                        Text text = new Text(); text.a = a; text.b = b; text.i = i; text.j = j; text.amount = new BigDecimal("1.50");
                        text.codes = new String[] {"EUR", "USD"}; text.numbers = new Integer[] {1, 3};
                        try {
                            %s
                        } catch (com.servpp.service.runtime.TextRejection rejected) { return "REJECTED " + rejected.code(); }
                        return text.length + "|" + text.digital + "|" + text.ascii + "|" + text.same + "|" + text.inside + "|" + text.member + "|"
                                + text.numberMember + "|" + text.less + "|" + text.at + "|" + text.slice + "|" + text.head + "|"
                                + text.tail + "|" + text.joined + "|" + text.described;
                    }
                    public static String numbers(String a, String b) {
                        Text text = new Text(); text.a = a; text.b = b;
                        try {
                            %s
                        } catch (com.servpp.service.runtime.TextRejection rejected) { return "REJECTED " + rejected.code(); }
                        return text.exact.toPlainString() + "|" + text.amount.toPlainString() + "|" + text.whole + "|" + text.big;
                    }
                }
                """.formatted(ops, numbers));
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString());
        assertEquals(ops + "\n" + numbers + "\n" + out, 0, compiled);
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var opsRun = loader.loadClass("TextFixture").getMethod("ops", String.class, String.class, int.class, int.class);
            var numbersRun = loader.loadClass("TextFixture").getMethod("numbers", String.class, String.class);
            assertEquals("6|false|false|false|false|true|true|true|B|BCd|ABCd|BCdEU|ABCdEUEUR|ABCdEU11.50",
                    opsRun.invoke(null, "ABCdEU", "EUR", 1, 4));
            assertEquals("3|false|false|true|false|true|false|false|u|usd|usd|usd|usdUSD|usd01.50",
                    opsRun.invoke(null, "usd", "USD", 0, 3));
            assertEquals("3|false|false|false|false|false|true|false|\uD83D\uDE00|\uD83D\uDE00|a\uD83D\uDE00|\uD83D\uDE00b|a\uD83D\uDE00bx|a\uD83D\uDE00b11.50",
                    opsRun.invoke(null, "a\uD83D\uDE00b", "x", 1, 2));
            // a null text is "" for length, in and slices; s<0> of "" is out of range
            assertEquals("REJECTED SPP_TEXT_RANGE", opsRun.invoke(null, null, "", 0, 0));
            assertEquals("REJECTED SPP_TEXT_RANGE", opsRun.invoke(null, "ABC", "x", 2, 5));
            assertEquals("REJECTED SPP_TEXT_RANGE", opsRun.invoke(null, "ABC", "x", 3, 2));
            for (String[] row : new String[][]{{"0123", "true"}, {"+1", "false"}, {"1.0", "false"}, {" 1", "false"},
                    {"\uFF11\uFF12", "false"}, {"\u0661\u0662", "false"}})
                assertEquals(row[0], row[1], String.valueOf(opsRun.invoke(null, row[0], "x", 0, 0)).split("\\|")[2]);
            assertEquals("22.0000000000|36.00|12|4", numbersRun.invoke(null, "12", "3"));
            assertEquals("3.0000000000|0.00|-7|1", numbersRun.invoke(null, "-007", "0"));
            assertEquals("12.0000000000|2.00|2|2", numbersRun.invoke(null, "2.0", "1"));
            assertEquals("integer target rejects a fraction", "REJECTED SPP_TEXT_NOT_NUMBER", numbersRun.invoke(null, "1.5", "2"));
            for (String bad : new String[]{null, "", " 1", "1 ", "+1", "1e3", "1.", ".5", "--1", "\u0663", "1,000"})
                assertEquals(String.valueOf(bad), "REJECTED SPP_TEXT_NOT_NUMBER", numbersRun.invoke(null, bad, "1"));
        }
    }
}
