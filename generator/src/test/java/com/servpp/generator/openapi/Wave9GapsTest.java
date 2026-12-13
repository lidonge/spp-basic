package com.servpp.generator.openapi;

import com.servpp.lang.*;
import com.servpp.lang.models.*;
import java.net.URLClassLoader;
import java.nio.file.*;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

/** OSS demo wave 9 compiler gaps: membership in a filtered projection, nested filters sharing a local, calculate called with a loop variable. */
public class Wave9GapsTest {
    private static final String TYPES = """
            domain gaps;
            Role Row short row { String code; boolean on; int qty; }
            Role Box short box { String s; boolean ok; int limit; Row[] rows; }
            """;

    private static String java(String services, String name) throws Exception {
        Path file = Files.createTempFile("spp-wave9", ".spp");
        Files.writeString(file, TYPES + services);
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("gaps");
        var problems = domain.validateAppDeclarations();
        assertTrue(problems.toString(), problems.isEmpty());
        return ((SppService) domain.getSppClass(name)).getPhysicalJavaStatements().stream()
                .map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
    }

    private static final String FIXTURE = """
            import java.util.*;
            public class Fixture {
                public static class Row {
                    String code; Boolean on = false; Integer qty = 0;
                    Row(String code, boolean on, int qty) { this.code = code; this.on = on; this.qty = qty; }
                    public String getCode() { return code; } public Boolean getOn() { return on; } public Integer getQty() { return qty; }
                }
                public static class Box {
                    String s; Boolean ok; Integer limit = 0; List<Row> rows = new ArrayList<>();
                    public String getS() { return s; } public Boolean getOk() { return ok; } public void setOk(Boolean v) { ok = v; }
                    public Integer getLimit() { return limit; } public List<Row> getRows() { return rows; }
                }
                public static boolean membership(String s, Object[][] rows) {
                    Box box = new Box(); box.s = s;
                    for (Object[] r : rows) box.rows.add(new Row((String) r[0], (Boolean) r[1], 0));
                    %s
                    return box.ok;
                }
                public static boolean nested(int limit, int[] quantities) {
                    Box box = new Box(); box.limit = limit;
                    for (int q : quantities) box.rows.add(new Row("x", false, q));
                    %s
                    return box.ok;
                }
            }
            """;

    @Test public void filteredProjectionMembershipAndNestedCapturesRunCorrectly() throws Exception {
        String membership = java("atomic calculate probe(Box) { box.ok = box.s in box.rows[on].code; }", "Probe");
        String nested = java("atomic calculate probe(Box) { int cut = box.limit; "
                + "box.ok = box.rows[qty > cut && box.rows[qty > cut].exists].exists; }", "Probe");
        assertFalse("membership in the filtered values, not a substring test: " + membership, membership.contains("contains("));
        Path root = Files.createTempDirectory("spp-wave9-java");
        Path fixture = root.resolve("Fixture.java");
        Files.writeString(fixture, FIXTURE.formatted(membership, nested));
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString());
        assertEquals(membership + "\n" + nested + "\n" + out, 0, compiled);
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var type = loader.loadClass("Fixture");
            var member = type.getMethod("membership", String.class, Object[][].class);
            var rows = new Object[][]{{"EUR", true}, {"USD", false}, {"GBP", true}};
            assertEquals(true, member.invoke(null, "EUR", rows));
            assertEquals("only rows passing the filter count", false, member.invoke(null, "USD", rows));
            assertEquals("a substring of one value is not a member", false, member.invoke(null, "EU", rows));
            assertEquals(false, member.invoke(null, "EUR", new Object[0][]));
            var run = type.getMethod("nested", int.class, int[].class);
            assertEquals(true, run.invoke(null, 3, new int[]{1, 5}));
            assertEquals(false, run.invoke(null, 5, new int[]{1, 5}));
        }
    }

    @Test public void calculateCalledWithOnlyALoopVariableBindsToTheCallee() throws Exception {
        String code = java("atomic calculate mark(Row) { row.on = true; }\n"
                + "atomic calculate probe(Box) { for (Row r : box.rows) { mark(r); } }", "Probe");
        assertTrue(code, code.contains("$calc_mark.mark($sppLocal_r)"));
    }
}
