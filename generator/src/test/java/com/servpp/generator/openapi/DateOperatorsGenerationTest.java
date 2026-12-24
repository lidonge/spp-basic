package com.servpp.generator.openapi;

import com.servpp.lang.*;
import com.servpp.lang.lint.LegacySpelling;
import com.servpp.lang.models.*;
import java.nio.file.*;
import java.net.URLClassLoader;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

/** Date operators: generated Java compiles and executes with the defined results and rejection codes. */
public class DateOperatorsGenerationTest {
    private static final String DOMAIN = """
            domain rules;
            Role Cal short cal {
                Date start; Date finish; Date third; Date shifted; Date back; Date later; Date monthLast; Date firstOfYear; Date lastOfYear; Date firstOfMonth;
                int count; int whole; int months; int years; int year; int month; int day; int weekDay; int yearDay; int monthDays; int tomorrowDays;
                boolean same; boolean differs; boolean before; boolean inside; boolean leap; boolean nullInside; boolean sameAsNull;
                String text; decimal(12,0) amount;
            }
            atomic calculate shift(Cal) {
                cal.shifted = cal.start + 5 days;
                cal.back = cal.start - 1 day;
                cal.later = cal.start + 1 month + 1 year;
                cal.count = cal.count + 0;
            }
            atomic calculate spans(Cal) {
                cal.whole = (cal.finish - cal.start) / 1 day;
                cal.months = (cal.finish - cal.start) / 1 month;
                cal.years = (cal.finish - cal.start) / 2 years;
            }
            atomic calculate compare(Cal) {
                cal.same = cal.start == cal.finish;
                cal.differs = cal.start != cal.finish;
                cal.before = cal.start < cal.finish;
                cal.sameAsNull = cal.third == null;
                cal.text = "on " + cal.start;
            }
            atomic calculate range(Cal) {
                cal.inside = cal.third in [cal.start, cal.finish];
            }
            atomic calculate parts(Cal) {
                cal.year = cal.start.year;
                cal.month = cal.start.month;
                cal.day = cal.start.day;
                cal.weekDay = cal.start.dayOfWeek;
                cal.yearDay = cal.start.dayOfYear;
                cal.leap = cal.start.isLeapYear;
                cal.monthDays = cal.start.daysInMonth;
                cal.monthLast = cal.start.monthEnd;
                cal.firstOfMonth = cal.start.monthStart;
                cal.firstOfYear = cal.start.yearStart;
                cal.lastOfYear = cal.start.yearEnd;
                cal.tomorrowDays = (cal.start + 1 day).daysInMonth;
            }
            atomic calculate amounts(Cal) {
                Date base = cal.start;
                cal.shifted = base + cal.amount days;
            }
            """;

    private static String body(SppDomain domain, String service) {
        return ((SppService) domain.getSppClass(service)).getPhysicalJavaStatements().stream()
                .map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test public void generatedMetadataIncludesMembersOfComputedDates() throws Exception {
        Path root = Files.createTempDirectory("spp-date-metadata");
        Path source = root.resolve("sample.spp");
        Files.writeString(source, """
                domain sample;
                Role Input { Date date; }
                Role Result { int year; }
                atomic calculate readYear(Input, Result) {
                    result.year = (input.date + 1 day).year;
                }
                """);
        var project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        var domain = project.getDomain("sample");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        Path java = Files.createDirectory(root.resolve("java"));
        new OpenApiGenerator().generate(domain, java.toFile(), "sample.generated");
        String service = Files.readString(java.resolve("service/SimpleReadYear.java"));
        assertTrue(service, service.contains("CalculationMetadataProvider"));
        assertTrue(service, service.contains("getCalculationAssignments()"));
        assertTrue(service, service.contains("new CalculationAssignment(\"Result.year\", java.util.List.of(\"Input.date\")"));
    }

    @Test public void generatedDateOperatorsExecute() throws Exception {
        Path source = Files.createTempFile("spp-date-ops", ".spp");
        Files.writeString(source, DOMAIN);
        SppProject project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        String shift = body(domain, "Shift"), spans = body(domain, "Spans"), compare = body(domain, "Compare"),
                parts = body(domain, "Parts"), range = body(domain, "Range"), amounts = body(domain, "Amounts");
        Path root = Files.createTempDirectory("spp-date-ops-java");
        Path fixture = root.resolve("DateFixture.java");
        Files.writeString(fixture, """
                import java.math.BigDecimal;
                import java.time.LocalDate;
                public class DateFixture {
                    public static class Cal {
                        LocalDate start, finish, third, shifted, back, later, monthLast, firstOfYear, lastOfYear, firstOfMonth;
                        Integer count = 0, whole, months, years, year, month, day, weekDay, yearDay, monthDays, tomorrowDays;
                        Boolean same, differs, before, inside, leap, nullInside, sameAsNull;
                        String text; BigDecimal amount;
                        %s
                    }
                    static String d(LocalDate value) { return String.valueOf(value); }
                    public static String shift(String start) {
                        Cal cal = new Cal(); cal.start = start == null ? null : LocalDate.parse(start);
                        try {
                            %s
                        } catch (com.servpp.service.runtime.DateRejection rejected) { return "REJECTED " + rejected.code(); }
                        return d(cal.shifted) + "|" + d(cal.back) + "|" + d(cal.later);
                    }
                    public static String spans(String start, String finish) {
                        Cal cal = new Cal(); cal.start = LocalDate.parse(start); cal.finish = LocalDate.parse(finish);
                        try {
                            %s
                        } catch (com.servpp.service.runtime.DateRejection rejected) { return "REJECTED " + rejected.code(); }
                        return cal.whole + "|" + cal.months + "|" + cal.years;
                    }
                    public static String compare(String start, String finish, String third) {
                        Cal cal = new Cal(); cal.start = LocalDate.parse(start); cal.finish = LocalDate.parse(finish);
                        cal.third = third == null ? null : LocalDate.parse(third);
                        try {
                            %s
                        } catch (com.servpp.service.runtime.DateRejection rejected) { return "REJECTED " + rejected.code(); }
                        return cal.same + "|" + cal.differs + "|" + cal.before + "|" + cal.sameAsNull + "|" + cal.text;
                    }
                    public static String range(String start, String finish, String third) {
                        Cal cal = new Cal(); cal.start = LocalDate.parse(start); cal.finish = LocalDate.parse(finish);
                        cal.third = third == null ? null : LocalDate.parse(third);
                        try {
                            %s
                        } catch (com.servpp.service.runtime.DateRejection rejected) { return "REJECTED " + rejected.code(); }
                        return String.valueOf(cal.inside);
                    }
                    public static String parts(String start) {
                        Cal cal = new Cal(); cal.start = LocalDate.parse(start);
                        %s
                        return cal.year + "|" + cal.month + "|" + cal.day + "|" + cal.weekDay + "|" + cal.yearDay + "|" + cal.leap + "|"
                                + cal.monthDays + "|" + d(cal.monthLast) + "|" + d(cal.firstOfMonth) + "|" + d(cal.firstOfYear) + "|"
                                + d(cal.lastOfYear) + "|" + cal.tomorrowDays;
                    }
                    public static String amounts(String start, String amount) {
                        Cal cal = new Cal(); cal.start = LocalDate.parse(start); cal.amount = new BigDecimal(amount);
                        try {
                            %s
                        } catch (com.servpp.service.runtime.DateRejection rejected) { return "REJECTED " + rejected.code(); }
                        return d(cal.shifted);
                    }
                }
                """.formatted(accessors(), shift, spans, compare, range, parts, amounts));
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString());
        assertEquals(shift + "\n" + spans + "\n" + compare + "\n" + parts + "\n" + amounts + "\n" + out, 0, compiled);
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var fixtureClass = loader.loadClass("DateFixture");
            var shiftRun = fixtureClass.getMethod("shift", String.class);
            var spansRun = fixtureClass.getMethod("spans", String.class, String.class);
            var compareRun = fixtureClass.getMethod("compare", String.class, String.class, String.class);
            var rangeRun = fixtureClass.getMethod("range", String.class, String.class, String.class);
            var partsRun = fixtureClass.getMethod("parts", String.class);
            var amountsRun = fixtureClass.getMethod("amounts", String.class, String.class);
            assertEquals("2026-12-12|2026-12-06|2028-01-07", shiftRun.invoke(null, "2026-12-07"));
            // month and year addition clamps to the end of the month
            assertEquals("2024-02-05|2024-01-30|2025-02-28", shiftRun.invoke(null, "2024-01-31"));
            assertEquals("2024-03-05|2024-02-28|2025-03-29", shiftRun.invoke(null, "2024-02-29"));
            assertEquals("REJECTED SPP_DATE_NULL", shiftRun.invoke(null, (Object) null));
            assertEquals("30|0|0", spansRun.invoke(null, "2026-01-01", "2026-01-31"));
            assertEquals("-30|0|0", spansRun.invoke(null, "2026-01-31", "2026-01-01"));
            assertEquals("59|2|0", spansRun.invoke(null, "2026-01-31", "2026-03-31"));
            assertEquals("730|24|1", spansRun.invoke(null, "2026-01-01", "2028-01-01"));
            assertEquals("false|true|true|false|on 2026-03-01", compareRun.invoke(null, "2026-03-01", "2026-03-31", "2026-03-31"));
            assertEquals("true|false|false|false|on 2026-03-01", compareRun.invoke(null, "2026-03-01", "2026-03-01", "2026-03-01"));
            assertEquals("a null date equals only null", "false|true|true|true|on 2026-03-01", compareRun.invoke(null, "2026-03-01", "2026-03-31", null));
            assertEquals("true", rangeRun.invoke(null, "2026-03-01", "2026-03-31", "2026-03-01"));
            assertEquals("the range is inclusive", "true", rangeRun.invoke(null, "2026-03-01", "2026-03-31", "2026-03-31"));
            assertEquals("false", rangeRun.invoke(null, "2026-03-01", "2026-03-31", "2026-04-01"));
            assertEquals("false", rangeRun.invoke(null, "2026-03-01", "2026-03-31", "2026-02-28"));
            assertEquals("an empty range holds nothing", "false", rangeRun.invoke(null, "2026-03-31", "2026-03-01", "2026-03-15"));
            assertEquals("REJECTED SPP_DATE_NULL", rangeRun.invoke(null, "2026-03-01", "2026-03-31", null));
            assertEquals("2024|2|29|4|60|true|29|2024-02-29|2024-02-01|2024-01-01|2024-12-31|31", partsRun.invoke(null, "2024-02-29"));
            assertEquals("2026|12|7|1|341|false|31|2026-12-31|2026-12-01|2026-01-01|2026-12-31|31", partsRun.invoke(null, "2026-12-07"));
            assertEquals("2026-12-17", amountsRun.invoke(null, "2026-12-07", "10"));
            assertEquals("REJECTED SPP_DATE_RANGE", amountsRun.invoke(null, "2026-12-07", "99999999999999"));
        }
    }

    /** A Date (or other JDK-mapped) local keeps its JDK type when the generator has assigned the domain base package. */
    @Test public void jdkMappedLocalsAreNotQualifiedWithTheDomainPackageAndCompile() throws Exception {
        Path source = Files.createTempFile("spp-date-locals", ".spp");
        Files.writeString(source, """
                domain billing;
                Role T short t { Date a; Date b; decimal(12,2) amount; decimal(12,2) total; int count; String note; }
                atomic calculate f(T) {
                    Date d = t.a + 1 day;
                    decimal(12,2) x = t.amount;
                    int n = t.count;
                    String s = t.note;
                    t.b = d;
                    t.total = x;
                    t.count = n + 1;
                    t.note = s;
                }
                """);
        SppProject project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("billing");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        SppService service = (SppService) domain.getSppClass("F");
        // what OpenApiGenerator.setAdditionalPackage does to every compilation unit, built-in types included
        for (var statement : service.getDeclaredJavaStatements()) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control && control.local != null) {
                control.local.getType().setBasePackage("demo.billing");
                control.local.getType().setDomainName("billing");
            }
        }
        String body = body(domain, "F");
        assertFalse(body, body.contains("demo.billing"));
        assertTrue(body, body.contains("java.time.LocalDate "));
        Path root = Files.createTempDirectory("spp-date-locals-java");
        Path fixture = root.resolve("LocalsFixture.java");
        Files.writeString(fixture, """
                import java.math.BigDecimal;
                import java.time.LocalDate;
                public class LocalsFixture {
                    public static class T {
                        LocalDate a, b; BigDecimal amount, total; Integer count = 0; String note;
                        public LocalDate getA() { return a; } public void setA(LocalDate v) { a = v; }
                        public LocalDate getB() { return b; } public void setB(LocalDate v) { b = v; }
                        public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal v) { amount = v; }
                        public BigDecimal getTotal() { return total; } public void setTotal(BigDecimal v) { total = v; }
                        public Integer getCount() { return count; } public void setCount(Integer v) { count = v; }
                        public String getNote() { return note; } public void setNote(String v) { note = v; }
                    }
                    public static String run() {
                        T t = new T(); t.a = LocalDate.parse("2026-12-07"); t.amount = new BigDecimal("1.50"); t.note = "n";
                        %s
                        return t.b + "|" + t.total + "|" + t.count + "|" + t.note;
                    }
                }
                """.formatted(body));
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString());
        assertEquals(body + "\n" + out, 0, compiled);
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals("2026-12-08|1.50|1|n", loader.loadClass("LocalsFixture").getMethod("run").invoke(null));
        }
    }

    @Test public void migratedEncodedDateRetainsGregorianValidation() throws Exception {
        Path root = Files.createTempDirectory("spp-migrated-date");
        Path source = root.resolve("rules.spp");
        var migrated = LegacySpelling.migrate("""
                domain rules;
                Role Encoded short encoded { int value; boolean valid; }
                atomic calculate validate(Encoded) {
                    encoded.valid = isGregorianDate(encoded.value);
                }
                """, Map.of()).text();
        Files.writeString(source, migrated);

        var project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        var domain = project.getSppDomainMap().get("rules");
        assertEquals(java.util.List.of(), domain.validateAppDeclarations());
        Path fixture = root.resolve("EncodedDateFixture.java");
        Files.writeString(fixture, """
                public class EncodedDateFixture {
                    public static class Encoded {
                        Integer value;
                        boolean valid;
                        public Integer getValue() { return value; }
                        public void setValid(Boolean valid) { this.valid = valid; }
                    }
                    public static boolean check(Integer value) {
                        Encoded encoded = new Encoded();
                        encoded.value = value;
                        %s
                        return encoded.valid;
                    }
                }
                """.formatted(body(domain, "Validate")));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", System.getProperty("java.class.path"), "-d", root.toString(), fixture.toString()));
        try (var loader = new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var check = loader.loadClass("EncodedDateFixture").getMethod("check", Integer.class);
            for (int valid : new int[]{10101, 20000229, 20241231, 99991231}) {
                assertEquals(Integer.toString(valid), true, check.invoke(null, valid));
            }
            for (int invalid : new int[]{0, 101, 19000229, 20240230, 20241301, 100000101}) {
                assertEquals(Integer.toString(invalid), false, check.invoke(null, invalid));
            }
            assertEquals(false, check.invoke(null, (Object) null));
        }
    }

    private static String accessors() {
        StringBuilder text = new StringBuilder();
        for (String name : new String[]{"start", "finish", "third", "shifted", "back", "later", "monthLast", "firstOfYear", "lastOfYear", "firstOfMonth"})
            text.append("public LocalDate get").append(cap(name)).append("() { return ").append(name).append("; } public void set")
                .append(cap(name)).append("(LocalDate v) { ").append(name).append(" = v; }\n");
        for (String name : new String[]{"count", "whole", "months", "years", "year", "month", "day", "weekDay", "yearDay", "monthDays", "tomorrowDays"})
            text.append("public Integer get").append(cap(name)).append("() { return ").append(name).append("; } public void set")
                .append(cap(name)).append("(Integer v) { ").append(name).append(" = v; }\n");
        for (String name : new String[]{"same", "differs", "before", "inside", "leap", "nullInside", "sameAsNull"})
            text.append("public Boolean get").append(cap(name)).append("() { return ").append(name).append("; } public void set")
                .append(cap(name)).append("(Boolean v) { ").append(name).append(" = v; }\n");
        text.append("public String getText() { return text; } public void setText(String v) { text = v; }\n");
        text.append("public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal v) { amount = v; }\n");
        return text.toString();
    }

    private static String cap(String name) { return Character.toUpperCase(name.charAt(0)) + name.substring(1); }
}
