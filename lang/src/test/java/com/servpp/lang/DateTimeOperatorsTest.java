package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * DateTime: an instant in UTC with millisecond precision. Type rules of the operators (t + n hours|minutes|seconds|days,
 * (b - a) / n unit, comparisons, t in [a, b], t.date, DateTime(d), DateTime(text)) and every form that stays a compile
 * error: month/year arithmetic, mixing Date and DateTime, calendar properties on an instant, string concatenation,
 * compound assignment, quantum use, malformed literals.
 */
public class DateTimeOperatorsTest {
    private static final String TYPES = """
            domain clock;
            Role T {
                DateTime at; DateTime other; DateTime third; DateTime[] stamps;
                Date start; Date finish; Date date;
                int n; long m; decimal(12,2) amount; boolean flag; String s; String text;
            }
            """;

    private static List<String> errors(String body) {
        return compile(TYPES + "atomic calculate c(T) { " + body + " }");
    }

    private static List<String> compile(String source) {
        try {
            Path file = Files.createTempFile("spp-datetime", ".spp");
            Files.writeString(file, source);
            SppProject project = new SppProject();
            var errors = new java.util.ArrayList<String>();
            try (var observed = com.servpp.lang.lint.CompilerDiagnostics.observeErrors(d -> errors.add(d.message()))) {
                new SppCompiler(file.toFile(), project).compile();
            }
            errors.addAll(DomainDeploymentValidator.validateBusinessSources(project));
            for (SppDomain domain : project.getSppDomainMap().values()) {
                domain.dealEntityToRoleMaps();
                errors.addAll(domain.validateAppDeclarations());
            }
            errors.addAll(DomainDeploymentValidator.validate(project));
            errors.removeIf(e -> e.contains("APP quantum store"));
            return errors;
        } catch (Exception | Error failure) {
            return List.of(String.valueOf(failure.getMessage()));
        }
    }

    @Test public void dateTimeIsAnInstantWithInstantJavaTypeAndTimestampColumn() throws Exception {
        Path file = Files.createTempFile("spp-datetime-type", ".spp");
        Files.writeString(file, "domain clock; Entity Leg { String code; DateTime dep; DateTime[] stops; }");
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("clock");
        var field = ((SppClass) domain.getSppClass("Leg")).getField("dep");
        assertEquals("java.time.Instant", field.getJavaType());
        assertEquals(java.sql.JDBCType.TIMESTAMP_WITH_TIMEZONE, com.servpp.lang.general.IConstance.jdbcTypes[
                java.util.Arrays.asList(com.servpp.lang.general.IConstance.primaryTypes).indexOf("DateTime")]);
    }

    @Test public void validOperatorsCompile() {
        for (String body : List.of(
                "t.other = t.at;", "t.other = null;", "DateTime x = t.at; t.other = x;", "DateTime x; x = t.at; t.other = x + 1 hour;",
                "t.other = DateTime(\"2026-12-10T10:00:00Z\");", "t.other = DateTime(\"2026-12-10T10:00:00.5Z\");",
                "t.other = DateTime(\"2026-12-10T10:00:00.12Z\");", "t.other = DateTime(\"2026-12-10T10:00:00.123Z\");",
                "t.other = DateTime(\"0001-01-01T00:00:00Z\");", "t.other = DateTime(\"9999-12-31T23:59:59.999Z\");",
                "t.other = DateTime(\"2024-02-29T23:59:59Z\");",
                "t.other = DateTime(t.start);", "t.other = DateTime(t.text);",
                "t.other = t.at + 90 minutes;", "t.other = t.at - 2 hours;", "t.other = t.at + 30 seconds;", "t.other = t.at + 1 day;",
                "t.other = t.at + 1 hour + 1 minute + 1 second;", "t.other = t.at - 3 days;", "t.other = t.at + t.n minutes;",
                "t.other = t.at + (t.n + 1) seconds;", "t.other = t.at + t.amount hours;", "t.other = t.at + 1 minute;",
                "t.m = (t.other - t.at) / 1 minute;", "t.m = (t.other - t.at) / 2 minutes;", "t.m = (t.other - t.at) / 1 hour;",
                "t.m = (t.other - t.at) / 1 second;", "t.m = (t.other - t.at) / 1 day;", "t.m = (t.other - t.at) / t.n seconds;",
                "t.flag = (t.other - t.at) / 1 minute > 30;", "t.m = (t.other - t.at) / 1 minute + 1;",
                "t.flag = t.at == t.other;", "t.flag = t.at != t.other;", "t.flag = t.at == null;", "t.flag = null != t.at;",
                "t.flag = t.at < t.other;", "t.flag = t.at <= t.other;", "t.flag = t.at > t.other;", "t.flag = t.at >= t.other && t.other > t.third;",
                "t.flag = t.third in [t.at, t.other];", "t.flag = t.third in [t.at + 1 hour, t.other - 1 minute];",
                "t.flag = t.third not in [t.at, t.other];",
                "t.finish = t.at.date;", "t.flag = t.at.date == t.start;", "t.n = t.at.date.year;", "t.finish = (t.at + 2 hours).date;",
                "t.flag = t.at.date in [t.start, t.finish];", "t.flag = DateTime(t.start) <= t.at;",
                "t.finish = t.date;", "t.date = t.at.date;",
                "t.other = t.flag ? t.at + 1 hour : t.at - 1 hour;", "t.flag = t.flag ? t.at < t.other : t.third in [t.at, t.other];")) {
            assertEquals(body, List.of(), errors(body));
        }
    }

    @Test public void misuseIsRejected() {
        for (String body : List.of(
                // month and year lengths vary: an instant only moves by fixed units
                "t.other = t.at + 1 month;", "t.other = t.at - 1 year;", "t.other = t.at + 2 months;", "t.other = t.at - 3 years;",
                "t.m = (t.other - t.at) / 1 month;", "t.m = (t.other - t.at) / 1 year;",
                // a Date only moves by calendar units
                "t.finish = t.start + 1 hour;", "t.finish = t.start - 5 minutes;", "t.finish = t.start + 30 seconds;",
                "t.m = (t.finish - t.start) / 1 hour;",
                // quantities and durations
                "t.other = t.at + 5;", "t.other = 5 hours;", "t.other = t.at + 1.5 hours;", "t.m = (t.other - t.at) / 1.5 minutes;",
                "t.m = t.other - t.at;", "DateTime x = t.other; t.m = x - t.at;", "t.m = (t.other - t.at) / 2;", "t.m = (t.other - t.at) * 2;",
                "t.other = t.at + t.other;", "t.other = t.at * 2;", "t.other = -t.at;", "t.other = 1 hour + t.at;",
                "t.other = t.at + t.s minutes;", "t.other = t.at + t.flag seconds;",
                "t.flag = (t.other - t.at) < (t.third - t.at);",
                // comparisons
                "t.flag = t.at < 5;", "t.flag = t.at == 5;", "t.flag = t.at == \"2026-01-01T00:00:00Z\";", "t.flag = t.at < t.s;",
                "t.flag = t.at < null;", "t.flag = t.at in [t.other];",
                // no mixing of Date and DateTime: write t.date or DateTime(d)
                "t.flag = t.at == t.start;", "t.flag = t.start != t.at;", "t.flag = t.at < t.start;", "t.flag = t.start <= t.at;",
                "t.flag = t.at > t.start;", "t.flag = t.start >= t.at;",
                "t.flag = t.at in [t.start, t.finish];", "t.flag = t.start in [t.at, t.other];", "t.flag = t.at in [t.at, t.finish];",
                "t.m = (t.at - t.start) / 1 day;", "t.m = (t.start - t.at) / 1 day;",
                "t.other = t.start;", "t.start = t.at;", "DateTime x = t.start;", "Date d = t.at;",
                // no calendar properties on an instant: write t.date.year
                "t.n = t.at.year;", "t.n = t.at.month;", "t.n = t.at.day;", "t.n = t.at.hour;", "t.n = t.at.minute;", "t.n = t.at.second;",
                "t.n = t.at.dayOfWeek;", "t.other = t.at.monthEnd;", "t.n = t.at.millisecond;",
                // no multi-part constructor, no concatenation, no compound assignment
                "t.other = DateTime(2026, 12, 10, 10, 0, 0);", "t.other = DateTime(2026, 12, 10);", "t.other = DateTime(t.at);",
                "t.other = DateTime(t.n);",
                "t.text = \"at \" + t.at;", "t.text = t.at + \" UTC\";",
                "t.at += 1 hour;", "t.at -= 1 hour;", "t.at.date = t.start;",
                "t.n = t.at;", "t.s = t.at;", "DateTime x = 5;",
                // malformed or out-of-range literals are compile errors (the table of basic-cli datetime-instants/text-cases.txt)
                "t.other = DateTime(\"2026-12-10T10:00:00+00:00\");", "t.other = DateTime(\"2026-12-10T10:00:00+08:00\");",
                "t.other = DateTime(\"2026-12-10t10:00:00z\");", "t.other = DateTime(\"2026-12-10T10:00:00z\");",
                "t.other = DateTime(\"2026-12-10T10:00:00.1234Z\");", "t.other = DateTime(\"2026-12-10T24:00:00Z\");",
                "t.other = DateTime(\"2026-12-31T23:59:60Z\");", "t.other = DateTime(\"2026-12-10\");",
                "t.other = DateTime(\"2026-02-30T10:00:00Z\");", "t.other = DateTime(\"2026-12-10T10:00Z\");",
                "t.other = DateTime(\"2026-12-10 10:00:00Z\");", "t.other = DateTime(\" 2026-12-10T10:00:00Z\");",
                "t.other = DateTime(\"0000-12-31T23:59:59.999Z\");", "t.other = DateTime(\"+10000-01-01T00:00:00Z\");",
                "t.other = DateTime(\"2026-12-10T10:60:00Z\");", "t.other = DateTime(\"\");")) {
            assertNotEquals(body, List.of(), errors(body));
        }
    }

    /** Each refused form names its rule. */
    @Test public void misuseDiagnosticsNameTheRule() {
        for (var item : List.of(List.of("t.n = t.at.hour;", "(t.at - DateTime(t.at.date)) / 1 hour"),
                List.of("t.n = t.at.year;", "t.at.date.year"),
                List.of("t.other = DateTime(2026, 12, 10, 10, 0, 0);", "DateTime takes one argument"),
                List.of("t.text = \"at \" + t.at;", "String + does not take a DateTime"),
                List.of("t.text = t.at + \" UTC\";", "String + does not take a DateTime"),
                List.of("t.at += 1 hour;", "Compound assignment does not take a DateTime"),
                List.of("t.at -= 1 hour;", "Compound assignment does not take a DateTime"))) {
            var found = errors(item.get(0));
            assertTrue(item + " -> " + found, found.stream().anyMatch(e -> e.contains(item.get(1))));
        }
    }

    @Test public void mixedDateAndDateTimeDiagnosticsNameTheConversion() {
        for (String body : List.of("t.flag = t.at == t.start;", "t.flag = t.at < t.start;", "t.flag = t.at in [t.start, t.finish];",
                "t.m = (t.at - t.start) / 1 day;")) {
            var found = errors(body);
            assertTrue(body + " -> " + found, found.stream().anyMatch(e -> e.contains(".date") && e.contains("DateTime(")));
        }
        var month = errors("t.other = t.at + 1 month;");
        assertTrue(month.toString(), month.stream().anyMatch(e -> e.contains(".date")));
        var year = errors("t.n = t.at.year;");
        assertTrue(year.toString(), year.stream().anyMatch(e -> e.contains(".date.year")));
        var literal = errors("t.other = DateTime(\"2026-12-10T10:00:00+08:00\");");
        assertTrue(literal.toString(), literal.stream().anyMatch(e -> e.contains("SPP_DATETIME_INVALID")));
    }

    @Test public void quantumServicesRejectDateTimeOperators() {
        String base = """
                domain clock;
                Entity Slot { String owner; DateTime opened; quantum decimal(16,0) pieces; }
                Role Giving short giving; Role Receiving short receiving; Role Line short line { DateTime due; DateTime asOf; int units; }
                take Slot as Giving; take Slot as Receiving;
                """;
        for (String body : List.of("giving.pieces -> receiving.pieces : (line.due - line.asOf) / 1 minute;",
                "if (line.due > line.asOf) { giving.pieces -> receiving.pieces : 1; }",
                "if (line.due in [line.asOf, line.asOf + 1 hour]) { giving.pieces -> receiving.pieces : 1; }")) {
            var found = compile(base + "quantum update move(Giving, Receiving, Line) { " + body + " }");
            assertTrue(body + " " + found, found.stream().anyMatch(e -> e.contains("DateTime operator") || e.contains("Date operator")));
        }
    }

    @Test public void anOrderingKeyOfTypeDateTimeIsRefused() {
        var found = compile("""
                domain clock;
                Role Leg { String code; DateTime dep; }
                Role Roster { Leg[] legs ordered by dep; }
                atomic calculate c(Roster) { }
                """);
        assertTrue(found.toString(), found.stream().anyMatch(e -> e.contains("legs") && e.contains("DateTime")));
    }

    /** First version: a DateTime field is not an APP key (primary key, unique index, business number). */
    @Test public void aDateTimeFieldIsNotAnAppKey() throws Exception {
        String spp = """
                domain clock;
                Contract Stamp short stamp { String code; DateTime at; }
                atomic calculate touch(Stamp) { stamp.code = stamp.code; }
                atomic update issueStamp(Stamp);
                Scenario keep(Stamp) { transaction { touch; insertStamp; } }
                Scenario issue(Stamp) { transaction { issueStamp; } }
                """;
        String keyed = "domain clock;\ntables contracts { table STAMPS(Stamp) { %s } }\nscope { local { %s } }\n";
        for (String app : List.of(keyed.formatted("primarykey(Stamp.at);", "keep; issue;"),
                keyed.formatted("primarykey(Stamp.code); unique index stampAt(Stamp.at);", "keep; issue;"),
                keyed.formatted("primarykey(Stamp.code); auto Stamp.at prefix \"S\";", "keep; issue;"),
                keyed.formatted("primarykey(Stamp.code);", "keep; persist stamp insert keys (code) number(stamp.at, \"S\") issueStamp; issue;"))) {
            var found = appErrors(spp, app);
            assertTrue(app + " -> " + found, found.stream().anyMatch(e -> e.contains("Stamp.at") && e.contains("DateTime")));
        }
    }

    private static final String NESTED_APP_KEYS = """
            domain clock;
            Contract Owner { DateTime at; }
            Contract Holder { String code; DateTime at; Owner owner; }
            Contract Stamp short stamp { String code; Holder holder; Holder[] many; }
            atomic update issueStamp(Stamp);
            Scenario keep(Stamp) { transaction { insertStamp; } }
            Scenario issue(Stamp) { transaction { issueStamp; } }
            """;

    private static List<String> nestedAppKeyErrors(String table, String scope) {
        return appErrors(NESTED_APP_KEYS, """
                domain clock;
                tables contracts { table STAMPS(Stamp) { %s } }
                scope { local { %s } }
                """.formatted(table, scope));
    }

    @Test public void aDateTimeReachedThroughAReferenceIsNotAUniqueIndexKey() {
        var missed = new java.util.LinkedHashMap<String, List<String>>();
        for (String clauses : List.of("Stamp.holder.at", "Stamp.holder.owner.at",
                "Stamp.code, Stamp.holder.at")) {
            String path = clauses.substring(clauses.lastIndexOf(' ') + 1);
            var errors = nestedAppKeyErrors("primarykey(Stamp.code); unique index k(" + clauses + ");", "keep; issue;");
            if (errors.stream().noneMatch(e -> e.contains("Unique index") && e.contains(path + ", a DateTime"))) {
                missed.put(clauses, errors);
            }
        }
        assertTrue(missed.toString(), missed.isEmpty());
    }

    /** A unique index over a path through a collection has no defined meaning: it is refused, once, at compile time. */
    @Test public void aUniqueIndexThroughACollectionIsRefused() {
        for (String clauses : List.of("Stamp.many.code", "Stamp.code, Stamp.many.code", "Stamp.many.code, Stamp.code")) {
            var errors = nestedAppKeyErrors("primarykey(Stamp.code); unique index k(" + clauses + ");", "keep; issue;");
            assertTrue(clauses + " -> " + errors, errors.stream().anyMatch(e -> e.startsWith("Unique index k on table STAMPS uses Stamp.many.code")
                    && e.contains("passes through the collection many") && e.contains("to-many") && e.contains("if Holder has its own table")));
        }
    }

    @Test public void aDateTimeThroughACollectionReportsOnlyTheCollectionError() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); unique index k(Stamp.many.at);", "keep; issue;");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("Unique index k") && e.contains("Stamp.many.at") && e.contains("to-many")));
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains(", a DateTime")));
    }

    @Test public void aUniqueIndexWhoseLastSegmentIsACollectionIsRefused() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); unique index k(Stamp.many);", "keep; issue;");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("Unique index k on table STAMPS uses Stamp.many, the collection many")
                && e.contains("to-many") && e.contains("if Holder has its own table")));
    }

    @Test public void aUniqueIndexOverAScalarArrayIsRefusedWithoutAnElementTable() {
        String spp = "domain clock;\nContract Stamp short stamp { String code; String[] tags; }\n"
                + "atomic update issueStamp(Stamp);\nScenario keep(Stamp) { transaction { insertStamp; } }\nScenario issue(Stamp) { transaction { issueStamp; } }\n";
        var errors = appErrors(spp, "domain clock;\ntables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); unique index k(Stamp.tags); } }\nscope { local { keep; issue; } }\n");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("Unique index k on table STAMPS uses Stamp.tags, the collection tags")
                && e.contains("to-many") && !e.contains("own table")));
    }

    @Test public void aUniquePathThatDoesNotResolveIsSkippedSilently() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); unique index k(Stamp.nowhere.code);", "keep; issue;");
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("to-many") || e.contains("DateTime")));
    }

    /** A non-unique index over a to-many path is refused too: same test as the unique one, "Index" in the message. */
    @Test public void aNonUniqueIndexThroughACollectionIsRefused() {
        for (String clauses : List.of("Stamp.many.code", "Stamp.code, Stamp.many.code", "Stamp.many.code, Stamp.code")) {
            var errors = nestedAppKeyErrors("primarykey(Stamp.code); index k(" + clauses + ");", "keep; issue;");
            assertEquals(clauses + " -> " + errors, 1, errors.stream().filter(e -> e.contains("to-many")).count());
            assertTrue(clauses + " -> " + errors, errors.stream().anyMatch(e -> e.startsWith("Index k on table STAMPS uses Stamp.many.code, which passes through the collection many: an index over a to-many path is not defined; if Holder has its own table, declare the index there.")));
        }
    }

    @Test public void aNonUniqueIndexWhoseLastSegmentIsACollectionIsRefused() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); index k(Stamp.many);", "keep; issue;");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("Index k on table STAMPS uses Stamp.many, the collection many")
                && e.contains("an index over a to-many path") && e.contains("if Holder has its own table")));
    }

    /** The element has a member table: the index is refused whether or not the array is also mapped there. */
    @Test public void aNonUniqueIndexOverAnElementArrayWithAMemberTableIsRefused() {
        var errors = appErrors(NESTED_APP_KEYS, """
                domain clock;
                tables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); index k(Stamp.many); } table HOLDERS(Holder) { primarykey(Holder.code); } }
                scope { local { keep; issue; } }
                """);
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("Index k on table STAMPS uses Stamp.many, the collection many")
                && e.contains("to-many") && e.contains("declare the index there")));
    }

    @Test public void aNonUniqueIndexOverAScalarArrayIsRefusedWithoutAnElementTable() {
        String spp = "domain clock;\nContract Stamp short stamp { String code; String[] tags; }\n"
                + "atomic update issueStamp(Stamp);\nScenario keep(Stamp) { transaction { insertStamp; } }\nScenario issue(Stamp) { transaction { issueStamp; } }\n";
        var errors = appErrors(spp, "domain clock;\ntables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); index k(Stamp.tags); } }\nscope { local { keep; issue; } }\n");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("Index k on table STAMPS uses Stamp.tags, the collection tags")
                && e.contains("to-many") && !e.contains("own table")));
    }

    /** A composite index with one array path reports that path once; the scalar path is not reported. */
    @Test public void aCompositeNonUniqueIndexWithOneArrayPathReportsItOnce() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); index k(Stamp.code, Stamp.many.code);", "keep; issue;");
        assertEquals(errors.toString(), 1, errors.stream().filter(e -> e.contains("to-many")).count());
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("uses Stamp.code")));
    }

    /** Every offending path of one index is reported: one error each. */
    @Test public void everyArrayPathOfANonUniqueIndexIsReported() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.code); index k(Stamp.many.code, Stamp.many);", "keep; issue;");
        assertEquals(errors.toString(), 1, errors.stream().filter(e -> e.contains("uses Stamp.many.code")).count());
        assertEquals(errors.toString(), 1, errors.stream().filter(e -> e.contains("uses Stamp.many, the collection many")).count());
    }

    private static final String ARRAYS_BEHIND_A_REFERENCE = """
            domain clock;
            Contract Owner { String code; String[] tags; Owner[] subs; }
            Contract Holder { String code; String[] tags; Owner[] subs; Owner owner; }
            Contract Stamp short stamp { String code; Holder holder; }
            atomic update issueStamp(Stamp);
            Scenario keep(Stamp) { transaction { insertStamp; } }
            Scenario issue(Stamp) { transaction { issueStamp; } }
            """;

    /** An array that follows a single-valued participant is refused, unique or not: the walk must not stop at the first segment. */
    @Test public void anArrayAfterASingleValuedParticipantIsRefusedUniqueOrNot() {
        for (String kind : List.of("unique index", "index")) {
            String head = kind.startsWith("unique") ? "Unique index" : "Index";
            for (String path : List.of("Stamp.holder.tags", "Stamp.holder.owner.tags", "Stamp.holder.subs.code", "Stamp.holder.owner.subs.code")) {
                var errors = appErrors(ARRAYS_BEHIND_A_REFERENCE, """
                        domain clock;
                        tables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); %s k(%s); } }
                        scope { local { keep; issue; } }
                        """.formatted(kind, path));
                assertEquals(kind + " " + path + " -> " + errors, 1, errors.stream()
                        .filter(e -> e.startsWith(head + " k on table STAMPS uses " + path + ",") && e.contains("to-many")).count());
            }
        }
    }

    @Test public void aNonUniqueIndexOnAnUnresolvedPathOrANonArrayReferenceIsNotRefused() {
        for (String index : List.of("index k(Stamp.nowhere.code);", "index k(Stamp.holder.code);", "index k(Stamp.holder.owner.at);")) {
            var errors = nestedAppKeyErrors("primarykey(Stamp.code); " + index, "keep; issue;");
            assertTrue(index + " -> " + errors, errors.stream().noneMatch(e -> e.contains("to-many")));
        }
    }

    /** A path that is a declared platform column does not resolve on the participant and is not refused. */
    @Test public void anIndexOnADeclaredPlatformColumnIsNotRefused() {
        for (String index : List.of("index byRef(stampRef);", "unique index byRef(stampRef);")) {
            var errors = appErrors(NESTED_APP_KEYS, """
                    domain clock;
                    tables contracts { table STAMPS(Stamp) { primarykey notnull String stampRef; %s } }
                    scope { local { keep; issue; } }
                    """.formatted(index));
            assertTrue(index + " -> " + errors, errors.stream().noneMatch(e -> e.contains("to-many")));
        }
    }

    @Test public void aNonUniqueIndexOnTheMemberTableItselfStaysAccepted() {
        var errors = appErrors(NESTED_APP_KEYS, """
                domain clock;
                tables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); } table HOLDERS(Holder) { primarykey(Holder.code); index h(Holder.code); } }
                scope { local { keep; issue; } }
                """);
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("to-many")));
    }

    @Test public void theUniqueIndexOnTheMemberTableItselfStaysAccepted() {
        var errors = appErrors(NESTED_APP_KEYS, """
                domain clock;
                tables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); } table HOLDERS(Holder) { primarykey(Holder.code); unique index u(Holder.code); } }
                scope { local { keep; issue; } }
                """);
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("to-many")));
    }

    @Test public void nestedDateTimeAndNonDateTimeIndexesRemainAvailable() {
        for (String index : List.of("index k(Stamp.holder.at);", "unique index k(Stamp.holder.code);")) {
            var errors = nestedAppKeyErrors("primarykey(Stamp.code); " + index, "keep; issue;");
            assertTrue(index + " -> " + errors,
                    errors.stream().allMatch(e -> e.startsWith("Default repository for ")));
        }
    }

    @Test public void aNestedDateTimePrimaryKeyDiagnosticNamesTheWholePath() {
        var errors = nestedAppKeyErrors("primarykey(Stamp.holder.at);", "keep; issue;");
        assertTrue(errors.toString(),
                errors.stream().anyMatch(e -> e.contains("Primary key Stamp.holder.at") && e.contains("DateTime")));
    }

    @Test public void nestedDateTimeBusinessNumbersAreRefused() {
        var auto = nestedAppKeyErrors("primarykey(Stamp.code); auto Stamp.holder.at prefix \"S\";", "keep; issue;");
        assertTrue(auto.toString(), auto.stream().anyMatch(e -> e.contains("auto numbering requires")));
        var number = nestedAppKeyErrors("primarykey(Stamp.code);",
                "keep; persist stamp insert keys (code) number(stamp.holder.at, \"S\") issueStamp; issue;");
        assertTrue(number.toString(), number.stream().anyMatch(e -> e.contains("number") || e.contains("stamp.holder.at")));
    }

    private static List<String> appErrors(String spp, String app) {
        var found = new java.util.ArrayList<String>();
        try (var observed = com.servpp.lang.lint.CompilerDiagnostics.observeErrors(d -> found.add(d.message()))) {
            Path dir = Files.createTempDirectory("spp-datetime-app");
            Files.writeString(dir.resolve("clock.spp"), spp);
            Files.writeString(dir.resolve("clock.app"), app);
            SppProject project = new SppProject();
            new SppCompiler(dir.resolve("clock.spp").toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            new AppCompiler(dir.resolve("clock.app").toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("clock");
            // validateAppDeclarations already runs the table and mapper checks: calling them too would count each message twice
            found.addAll(domain.validateAppDeclarations());
        } catch (Exception | Error failure) { found.add(String.valueOf(failure.getMessage())); }
        return found;
    }

    /** A DateTime column has no APP override: mapping it to another type or giving it a precision is a diagnostic. */
    @Test public void aDateTimeColumnHasNoAppOverride() throws Exception {
        String spp = """
                domain clock;
                Contract Stamp short stamp { String code; DateTime stamped; }
                atomic calculate touch(Stamp) { stamp.code = stamp.code; }
                Scenario keep(Stamp) { transaction { touch; insertStamp; } }
                """;
        for (var item : List.of(List.of("stamped = String(30) stamped;", "time zone"), List.of("stamped = long stamped;", "time zone"),
                List.of("stamped = DateTime(3) stamped;", "precision"))) {
            String app = "domain clock;\ntables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); } }\nmap STAMPS { "
                    + item.get(0) + " }\nscope { local { keep; } }\n";
            var found = appErrors(spp, app);
            assertTrue(item + " -> " + found, found.stream().anyMatch(e -> e.contains("stamped") && e.contains(item.get(1))));
        }
    }

    /** Unit words and date are contextual: fields, locals and parameters with these names still compile. */
    @Test public void unitWordsAndDateStayNames() {
        assertEquals(List.of(), compile("""
                domain clock;
                Role W { int hours; int minutes; int seconds; int hour; int minute; int second; Date date; int total; DateTime at; }
                atomic calculate c(W) {
                    int hours = w.hours; int minutes = w.minutes; int seconds = w.seconds;
                    w.total = hours * 3600 + minutes * 60 + seconds + w.hour + w.minute + w.second;
                    w.date = w.at.date;
                    if (w.date == null) { w.total = 0; }
                }
                Role Hours short hours { int n; DateTime at; }
                atomic calculate d(W, Hours) {
                    hours.at = w.at + hours.n hours;
                    w.total = (hours.at - w.at) / 1 hour + hours.n;
                }
                """));
    }

    @Test public void constantInstantsAreCheckedAtCompileTime() {
        assertEquals(List.of(), compile(TYPES + "const DateTime EPOCH_2026 = DateTime(\"2026-01-01T00:00:00Z\");\n"
                + "atomic calculate c(T) { t.flag = t.at >= EPOCH_2026; t.other = EPOCH_2026 + 1 hour; }"));
        assertNotEquals(List.of(), compile(TYPES + "const DateTime BAD = DateTime(\"2026-01-01T00:00:00+01:00\");\n"
                + "atomic calculate c(T) { t.flag = t.at >= BAD; }"));
        assertNotEquals(List.of(), compile(TYPES + "const DateTime MIXED = Date(\"2026-01-01\");\n"
                + "atomic calculate c(T) { t.flag = t.at >= MIXED; }"));
        var mixed = compile(TYPES + "const Date DAY = DateTime(\"2026-01-01T00:00:00Z\");\n"
                + "atomic calculate c(T) { t.flag = t.start >= DAY; }");
        assertTrue(mixed.toString(), mixed.stream().anyMatch(e -> e.contains("DAY") && e.contains("do not mix")));
    }

    /** An out-of-range literal names only the range rule, in a calculation and in a constant. */
    @Test public void anOutOfRangeLiteralNamesOnlyTheRangeRule() {
        var literal = errors("t.other = DateTime(\"0000-12-31T23:59:59.999Z\");");
        var constant = compile(TYPES + "const DateTime EARLY = DateTime(\"0000-12-31T23:59:59.999Z\");\n"
                + "atomic calculate c(T) { t.flag = t.at >= EARLY; }");
        for (var found : List.of(literal, constant)) {
            assertTrue(found.toString(), found.stream().anyMatch(e -> e.contains("SPP_DATE_RANGE")));
            assertTrue(found.toString(), found.stream().noneMatch(e -> e.contains("SPP_DATETIME_INVALID")));
        }
        assertTrue(constant.toString(), constant.stream().anyMatch(e -> e.contains("EARLY")));
    }
}
