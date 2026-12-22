package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class BusinessCalculationSemanticsTest {
    private static final String ROLE = "domain rules; Enum Fault { BAD, REJECTED, INVALID } Role Values { decimal a; decimal b; boolean allowed; String label; } ";
    @Test public void mathRequiresScalarNumbersAndPreservesDeclaredNames() throws Exception {
        String source = """
                domain rules;
                Role Values { Date start; Date finish; decimal value; decimal[] values; String abs; }
                """;
        for (var test : java.util.Map.of(
                "v.start ^ 2", "DATE", "2 ^ (3 days)", "QUANTITY",
                "(v.finish - v.start).ln", "SPAN", "v.start ^ (1/3)", "DATE",
                "v.value.clamp(v.start, 3)", "DATE",
                "v.values.sign", "scalar NUMBER", "(v.values).abs", "scalar NUMBER",
                "v.abs.abs", "STRING", "(true || false).abs", "BOOLEAN").entrySet()) {
            var errors = compile(source + "atomic calculate math(Values v) { v.value = " + test.getKey() + "; }")
                    .validateAppDeclarations();
            assertTrue(test + " " + errors, errors.stream()
                    .anyMatch(error -> error.contains("scalar NUMBER") && error.contains(test.getValue())));
        }
        var domain = compile(source + """
                atomic calculate math(Values v) {
                    int e = 2;
                    if (v.abs == "OK") { v.value = e ^ 3; }
                    v.value = v.value.abs.clamp(1, 3).roundHalfEven(0);
                }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
    }

    @Test public void constructsEnumValuesFromScalarStringExpressions() throws Exception {
        var domain = compile("""
                domain rules;
                const String CLOSED = "EC031";
                Enum Rejection { LIMIT:"EC012", CLOSED:"EC031", UNKNOWN:other }
                Role ProviderResult { String code; boolean passed; Rejection reason; }
                atomic check checkProvider(ProviderResult result) {
                    require(result.passed, Rejection(result.code));
                }
                atomic calculate classify(ProviderResult result) {
                    Rejection reason = Rejection(CLOSED);
                    result.reason = Rejection(result.code);
                    result.passed = Rejection("EC031") == reason;
                    switch (Rejection(result.code)) {
                        case UNKNOWN: result.reason = reason; break;
                    }
                }
                """);
        var project = new SppProject();
        project.getSppDomainMap().put("rules", domain);
        var errors = DomainDeploymentValidator.validate(project);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void enumConstructorAndRejectionArgumentsCountAsParticipantUses() throws Exception {
        var domain = compile("""
                domain rules;
                Enum Outcome { SUCCESS:"", UNKNOWN:other }
                Role Result { String code; }
                atomic check checkProvider(Result result, Result reason, Result unused) {
                    require(Outcome(result.code) == Outcome.SUCCESS, Outcome(reason.code));
                }
                """);
        var warnings = domain.unusedParticipantWarnings();
        assertEquals(warnings.toString(), 1, warnings.size());
        assertTrue(warnings.toString(), warnings.get(0).contains("participant 'unused'"));
    }

    @Test public void rejectsEnumConstructionWithWrongArityOrType() throws Exception {
        String source = """
                domain rules;
                Enum Rejection { UNKNOWN:other }
                Enum OtherCode { CLOSED }
                Role ProviderResult { String code; String[] codes; Rejection reason; }
                """;
        String calculation = "atomic calculate classify(ProviderResult result) { result.reason = %s; }";
        assertThrows(java.io.IOException.class, () -> compile(source + calculation.formatted("Rejection()")));
        assertTrue(compile(source + calculation.formatted("Rejection(result.code, result.code)"))
                .validateAppDeclarations().stream()
                .anyMatch(error -> error.contains("Enum Rejection requires one String argument.")));
        for (String argument : java.util.List.of("1", "true", "null", "result", "result.codes", "result.reason")) {
            var domain = compile(source + calculation.formatted("Rejection(" + argument + ")"));
            assertTrue(argument, domain.validateAppDeclarations().stream()
                    .anyMatch(error -> error.contains("Enum Rejection requires one scalar String argument.")));
        }
        // a character literal is no longer an argument form at all: it is legacy syntax
        var legacy = assertThrows(java.io.IOException.class, () -> compile(source + calculation.formatted("Rejection('X')")));
        assertTrue(legacy.getMessage(), legacy.getMessage().contains("SPP legacy syntax"));
        var domain = compile(source + calculation.formatted("OtherCode(result.code)"));
        assertTrue(domain.validateAppDeclarations().stream()
                .anyMatch(error -> error.contains("Enum type mismatch: Rejection and OtherCode")));
    }

    @Test public void longConstantBeyondIntRangeIsEmittedAsLongLiteral() throws Exception {
        var domain = compile("""
                domain rules;
                const long Big = 99999999999;
                const long Edge = 2147483647;
                const long Small = 5;
                const int Plain = 7;
                """);
        assertEquals("99999999999L", domain.getConstants().get("Big").getJavaValue());
        assertEquals("2147483647", domain.getConstants().get("Edge").getJavaValue());
        assertEquals("5", domain.getConstants().get("Small").getJavaValue());
        assertEquals("7", domain.getConstants().get("Plain").getJavaValue());
    }

    @Test public void retiredEncodingBuiltinsAreRejectedWithTheNewSpelling() throws Exception {
        for (String call : java.util.List.of("isAsciiDigits(t.s)", "parseUnsignedInteger(t.s)", "isGregorianDate(t.n)",
                "dateYear(t.n)", "dateMonth(t.n)", "dateDay(t.n)", "dateEpochDay(t.n)", "addUtcMonths(t.n, 3)")) {
            var failure = assertThrows(call, java.io.IOException.class, () -> compile("domain rules; Role T { String s; decimal n; boolean b; } "
                    + "atomic calculate c(T t) { t.b = " + call + " == 1; }"));
            assertTrue(failure.getMessage(), failure.getMessage().contains("SPP legacy syntax") && failure.getMessage().contains("retired"));
        }
        // a service or field named like a retired builtin stays legal
        assertTrue(compile("domain rules; Role T { decimal dateYear; } atomic calculate dateYear(T t) { t.dateYear = 1; }")
                .validateAppDeclarations().isEmpty());
    }

    @Test public void dateConstructionAndTheIsDateTestCompileAndGenerate() throws Exception {
        var domain = compile("""
                domain rules;
                const Date Cutoff = Date("2026-12-31");
                Role Clock { Date day; int y; boolean ok; }
                atomic calculate set(Clock clock) {
                    clock.day = Date("2026-12-10");
                    clock.ok = isDate(clock.y, 2, 29);
                    if (clock.ok) { clock.day = Date(clock.y, 2, 29); }
                    clock.day = Date(2026, 1, 31).monthEnd;
                }
                """);
        assertTrue(domain.getConstants().toString(), domain.getConstants().containsKey("Cutoff"));
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var service = (SppService) domain.getSppClass("Set");
        service.setNumericGeneration(true);
        String generated = service.getJavaStatements().stream().map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(generated, generated.contains("java.time.LocalDate.of(2026, 12, 10)"));
        assertTrue(generated, generated.contains("SppDates.of("));
        assertTrue(generated, generated.contains("SppDates.isDate("));
        assertEquals("java.time.LocalDate.of(2026, 12, 31)", domain.getConstants().get("Cutoff").getJavaValue());
        for (String bad : java.util.List.of("Date(\"2026-02-30\")", "Date(\"2026-1-1\")", "Date(2026, 13, 1)", "Date(1, 2)")) {
            String messages;
            try {
                messages = compile("domain rules; Role C { Date d; } atomic calculate s(C c) { c.d = " + bad + "; }").validateAppDeclarations().toString();
            } catch (Exception failure) { messages = String.valueOf(failure.getMessage()); }
            assertTrue(bad + ": " + messages, messages.contains("date-literal"));
        }
        assertFalse(compile("domain rules; Role C { Date d; } atomic calculate s(C c) { c.d = Date(true); }").validateAppDeclarations().isEmpty());
    }

    @Test public void dateConstantsPassDeploymentValidation() throws Exception {
        for (String literal : new String[] {"Date(\"2026-01-31\")"}) {
            Path file = Files.createTempFile("spp-dateconst", ".spp");
            Files.writeString(file, "domain rules;\nconst Date X = " + literal + ";\nconst int N = 1;\nRole C { Date d; }\natomic calculate s(C c) { c.d = X; }\n");
            SppProject project = new SppProject(); new SppCompiler(file.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            var errors = DomainDeploymentValidator.validate(project);
            assertTrue(literal + ": " + errors, errors.stream().noneMatch(e -> e.contains("incompatible literal")));
        }
    }

    @Test public void enumsCarryValuesThatReadAsCompileTimeTables() throws Exception {
        var domain = compile("""
                domain rules;
                Enum Period(int months, int days, boolean calendar, String label) {
                    DAILY(0, 1, false, "d"), MONTHLY(1, 0, true, "m"), ANNUAL(12, 0, true, "y")
                }
                Role Plan { Period period; int months; int days; boolean calendar; String label; int twelve; }
                atomic calculate resolve(Plan plan) {
                    plan.months = plan.period.months;
                    plan.days = plan.period.days;
                    plan.calendar = plan.period.calendar;
                    plan.label = plan.period.label;
                    plan.twelve = Period.ANNUAL.months;
                }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var service = (SppService) domain.getSppClass("Resolve");
        service.setNumericGeneration(true);
        String generated = service.getJavaStatements().stream().map(s -> s.getJavaStatement()).collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(generated, generated.contains("fromValue(\"DAILY\")") && generated.contains("fromValue(\"MONTHLY\")"));
        assertFalse(generated, generated.contains("fromValue(\"ANNUAL\")") && generated.contains("Period.ANNUAL.months"));
        assertTrue(rejected("domain rules; Enum P(int a) { X(1), Y }"));
        assertTrue(rejected("domain rules; Enum P(int a) { X(1, 2) } Role R { P p; int n; } atomic calculate c(R r) { r.n = r.p.a; }"));
        assertTrue(rejected("domain rules; Enum P(int a) { X(\"s\") } Role R { P p; int n; } atomic calculate c(R r) { r.n = r.p.a; }"));
        var unknown = compile("domain rules; Enum P(int a) { X(1) } Role R { P p; int n; } atomic calculate c(R r) { r.n = r.p.b; }");
        assertFalse(unknown.validateAppDeclarations().isEmpty());
    }

    @Test public void isBlankIsTheBlankComparison() throws Exception {
        var domain = compile("domain rules; Role N { String note; boolean none; int count; } "
                + "atomic calculate c(N n) { n.none = n.note.isBlank; if (!n.note.isBlank) { n.count = 1; } }");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var wrong = compile("domain rules; Role N { int count; boolean none; } atomic calculate c(N n) { n.none = n.count.isBlank; }");
        assertFalse(wrong.validateAppDeclarations().isEmpty());
    }
    @Test public void sameFactsRequiresMatchingDeclaredParticipantsOrCollectionDimensions() throws Exception {
        String source = """
                domain rules;
                Enum Fault { CHANGED } Role Evidence { decimal value; }
                Role Other { decimal value; }
                Contract Work { Evidence expected; Evidence actual; Evidence[] oldRows; Evidence[] newRows; Other secondary; }
                """;
        String check = "atomic check compare(Work work) { require(%s, Fault.CHANGED); }";
        var valid = compile(source + check.formatted("sameFacts(work.expected, work.actual) && sameFacts(work.oldRows, work.newRows)"));
        assertTrue(valid.validateAppDeclarations().toString(), valid.validateAppDeclarations().isEmpty());
        for (String expression : java.util.List.of("sameFacts(work.expected)", "sameFacts(work.expected, work.secondary)",
                "sameFacts(work.oldRows, work.actual)", "sameFacts(work.expected.value, work.actual.value)")) {
            assertTrue(compile(source + check.formatted(expression)).validateAppDeclarations().stream()
                    .anyMatch(error -> error.contains("sameFacts requires")));
        }
    }

    @Test public void builtinLocalTypesRemainUnqualifiedAfterPackageBinding() throws Exception {
        SppDomain domain = compile(ROLE + """
                atomic calculate decide(Values v) {
                    boolean enabled = true;
                    String label = "accepted";
                    v.allowed = enabled;
                    v.label = label;
                }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        SppService service = (SppService) domain.getSppClass("Decide");
        for (var statement : service.getDeclaredJavaStatements()) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control
                    && control.local != null) {
                control.local.getType().setBasePackage("demo.generated");
            }
        }
        service.setNumericGeneration(true);
        String generated = service.getJavaStatements().stream().map(s -> s.getJavaStatement())
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(generated, generated.contains("boolean $sppLocal_enabled"));
        assertTrue(generated, generated.contains("String $sppLocal_label"));
        assertFalse(generated, generated.contains("demo.generated"));
    }

    @Test public void booleanConstantsAreLiteralsInBusinessAndAppBodies() throws Exception {
        SppDomain domain = compile(ROLE + """
                atomic calculate decide(Values v) {
                    v.allowed = false;
                    if (true) { v.allowed = !false; }
                }
                atomic update record(Values v);
                """);
        Path app = Files.createTempFile("spp-booleans", ".app");
        Files.writeString(app, "domain rules; services { record { v.allowed = true; } }");
        SppProject project = new SppProject(); project.getSppDomainMap().put("rules", domain);
        new AppCompiler(app.toFile(), project).compile();
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        assertTrue(((SppService) domain.getSppClass("Record")).getJavaStatements().get(0).getJavaStatement().contains("true"));
    }

    @Test public void mathematicalAndLogicalBodiesUseExistingServiceKinds() throws Exception {
        SppDomain domain = compile(ROLE + """
                atomic calculate decide(Values v) {
                    v.a = (v.b * 2 + 5).roundHalfUp(2);
                    v.allowed = v.a > 0 && !(v.b == 0);
                    if (v.allowed) { v.a += 1; }
                    else { if (v.b < 0) { v.a = v.b.abs; } }
                    v.label = v.allowed ? "yes" : "no";
                }
                atomic check checkValues(Values v) { require(v.allowed, Fault.REJECTED); }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        assertTrue(((SppService) domain.getSppClass("Decide")).hasBusinessImplementation());
    }

    @Test public void invalidBodiesProduceSemanticDiagnostics() throws Exception {
        for (String source : new String[] {
                "atomic update decide(Values v) { v.a = 1; }",
                "atomic query decide(Values v) { v.a = 1; }",
                "atomic check decide(Values v) { v.a = 1; }",
                "atomic calculate decide(Values v) { v.missing = 1; }",
                "atomic calculate decide(Values v) { v.a = true; }",
                "atomic calculate decide(Values v) { if (v.a) { v.a = 1; } }",
                "atomic calculate decide(Values v) { v.allowed = v.a && v.b; }",
                "atomic calculate decide(Values v) { v.a = min(v.b); }",
                "atomic calculate decide(Values v) { v.a = javaMethod(v.b); }",
                "atomic calculate decide(decimal v) { v = 1; }",
                "atomic calculate decide(Values v) { v.a = v.b+= 1; }",
                "atomic calculate decide(Values v) { v.a = (v.b = 1); }"
        }) {
            SppDomain domain = compile(ROLE + source);
            assertFalse(source, domain.validateAppDeclarations().isEmpty());
        }
    }

    @Test public void appCannotSilentlyReplaceBusinessBody() throws Exception {
        SppDomain domain = compile(ROLE + "atomic calculate decide(Values v) { v.a = 1; }");
        Path app = Files.createTempFile("spp-rules", ".app");
        Files.writeString(app, "domain rules; services { decide { v.a = 2; } }");
        SppProject project = new SppProject(); project.getSppDomainMap().put("rules", domain);
        new AppCompiler(app.toFile(), project).compile();
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().stream()
                .anyMatch(error -> error.contains("both SPP and APP")));
        assertTrue(((SppService) domain.getSppClass("Decide")).getJavaStatements().get(0).getJavaStatement().contains("\"1\""));
    }

    @Test public void numberOnAnImplicitUpdateIsADiagnosticNotANullPointer() throws Exception {
        var project = new SppProject();
        Path spp = Files.createTempFile("spp-number", ".spp");
        Files.writeString(spp, """
                domain nb;
                Entity Book { String account; Block[] blocks ordered by blockNo unique; }
                Role Block { String blockNo; long amount; }
                Contract Ask { String account; long amount; }
                take Ask as Book { String account = account; }
                atomic calculate attach(Book, Ask) { Block b = new Block(); b.amount = ask.amount; book.blocks += b; }
                Scenario addBlock(Ask, Book) { findBook by ask; transaction { attach; updateBook; } }
                """);
        new SppCompiler(spp.toFile(), project).compile();
        Path app = Files.createTempFile("spp-number", ".app");
        Files.writeString(app, """
                domain nb;
                application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
                transactions { default at resource nbDb; }
                tables entities { table BOOK(Book) { primarykey(Book.account); } }
                scope { local { number(Block.blockNo, "B") updateBook; addBlock; } }
                """);
        var errors = new java.util.ArrayList<String>();
        try (var observed = com.servpp.lang.lint.CompilerDiagnostics.observeErrors(d -> errors.add(d.toString() + d.message()))) {
            new AppCompiler(app.toFile(), project).compile();
        }
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("APP_MEMBER_NUMBER")));
    }

    @Test public void inheritedRoleFieldsResolveBeforeValidation() throws Exception {
        SppDomain domain = compile("""
                domain rules;
                Entity Source { decimal a; }
                Role Values { }
                take Source as Values { takeall; mapsame; }
                atomic calculate decide(Values v) { v.a = v.a + 1; }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
    }

    @Test public void functionNamesRemainValidBusinessFieldNamesAndEnumsUseDeclaredValues() throws Exception {
        SppDomain domain = compile("""
                domain rules;
                Enum Status { PENDING:"pending", CANCELLED:"cancelled" }
                Role Values { decimal min; decimal max; Status status; boolean allowed; }
                atomic calculate decide(Values v) {
                    v.min = min(v.min, v.max);
                    v.allowed = v.status == "pending";
                    if (v.allowed) { v.status = "cancelled"; }
                }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        SppDomain invalid = compile("""
                domain rules;
                Enum Status { PENDING }
                Role Values { Status status; }
                atomic calculate decide(Values v) { v.status = "missing"; }
                """);
        assertTrue(invalid.validateAppDeclarations().toString(), invalid.validateAppDeclarations().stream()
                .anyMatch(error -> error.contains("Unknown value")));
        SppDomain wrongWireValue = compile("""
                domain rules;
                Enum Status { ENABLED:"E" }
                Role Values { Status status; }
                atomic calculate decide(Values v) { v.status = "Enabled"; }
                """);
        assertFalse(wrongWireValue.validateAppDeclarations().isEmpty());
    }

    @Test public void controlScopeAndJumpErrorsAreDiagnosed() throws Exception {
        for (String body : new String[] {
                "break;", "continue;", "while (v.a) { break; }",
                "for (int i=0; i<2; i+= 1) {} v.a=i;",
                "if (true) { int n=1; } v.a=n;",
                "int n=1; int n=2;", "int v=1;",
                "int n=true;", "switch (v.allowed) { default: break; }",
                "switch (v.a) { case 1: break; case 1.0: break; }",
                "switch (v.a) { default: break; default: break; }",
                "switch (v.a) { case v.b: break; }", "for (Values item : v) {}"
        }) { assertFalse(body, compile(ROLE + "atomic calculate decide(Values v) { " + body + " }").validateAppDeclarations().isEmpty()); }
    }

    @Test public void checkServicesMayComputeLocalsButCannotMutateParticipantAliases() throws Exception {
        SppDomain valid = compile(ROLE + "atomic check decide(Values v) { int total=0; for (int i=0; i<3; i+= 1) total+=i; require(total==3, Fault.BAD); }");
        assertTrue(valid.validateAppDeclarations().toString(), valid.validateAppDeclarations().isEmpty());
        SppDomain invalid = compile(ROLE + "atomic check decide(Values v) { Values alias=v; alias.a=1; }");
        assertFalse(invalid.validateAppDeclarations().isEmpty());
    }

    @Test public void removedDecisionKeywordsAreSyntaxErrors() {
        assertThrows(java.io.IOException.class, () -> compile(ROLE + "atomic calculate decide(Values v) { when (true) { v.a=1; } otherwise { v.a=2; } }"));
    }

    @Test public void switchEnumLabelsResolveDeclaredNames() throws Exception {
        String declarations = "domain rules; Enum Status { PENDING:\"pending\", ACCEPTED:\"accepted\",\"A\" } Role Values { Status status; decimal a; } ";
        SppDomain domain = compile(declarations
                + "atomic calculate decide(Values v) { switch (v.status) { case PENDING: v.a=1; break; case Status.ACCEPTED: v.a=2; break; default: v.a=0; } }");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        SppDomain repeated = compile(declarations
                + "atomic calculate decide(Values v) { switch (v.status) { case ACCEPTED: break; case \"A\": break; } }");
        assertTrue(repeated.validateAppDeclarations().stream().anyMatch(error -> error.contains("Duplicate switch case")));
    }

    @Test public void stringConcatenationKeepsStringTypeAndConvertsNumbersLikeJava() throws Exception {
        String declarations="domain rules; Role Names { String prefix; String suffix; String key; decimal amount; } ";
        var valid=compile(declarations+"atomic calculate concatenate(Names n) { n.key = n.prefix + n.suffix + \"-ID\"; }");
        assertTrue(valid.validateAppDeclarations().toString(),valid.validateAppDeclarations().isEmpty());
        var numeric=compile(declarations+"atomic calculate concatenate(Names n) { n.key = n.prefix + n.amount; }");
        assertTrue(numeric.validateAppDeclarations().toString(),numeric.validateAppDeclarations().isEmpty());
        assertFalse(compile(declarations+"atomic calculate concatenate(Names n) { n.amount = n.prefix + n.amount; }")
                .validateAppDeclarations().isEmpty());
        assertFalse(compile(declarations+"atomic calculate concatenate(Names n) { n.key = n.prefix - n.suffix; }")
                .validateAppDeclarations().isEmpty());
    }

    @Test public void appQuantumImplementationIsNotMistakenForAnSppBody() throws Exception {
        for (boolean sppBody : new boolean[]{false, true}) {
            SppDomain domain = compile("domain rules; Role Wallet { quantum decimal balance; } "
                    + "quantum update transfer(Wallet debit, Wallet credit) "
                    + (sppBody ? "{ debit.balance -= 1; credit.balance += 1; }" : ";"));
            Path app = Files.createTempFile("quantum-app-body", ".app");
            try {
                Files.writeString(app, "domain rules; services { transfer { debit.balance -= 1; credit.balance += 1; } }");
                SppProject project = new SppProject(); project.getSppDomainMap().put("rules", domain);
                new AppCompiler(app.toFile(), project).compile();
                assertEquals(sppBody, domain.validateAppServiceImplementations().stream()
                        .anyMatch(error -> error.contains("second update implementation")));
            } finally { Files.deleteIfExists(app); }
        }
    }

    @Test public void numericRoundingModesOnFieldsQuantumAttributesAndLocals() throws Exception {
        for (String mode : java.util.List.of("DOWN", "UP", "HALF_UP", "HALF_DOWN", "HALF_EVEN", "CEILING", "FLOOR")) {
            SppDomain domain = compile("""
                    domain rules;
                    Entity Ledger { decimal(15,2,%1$s) amount; }
                    Contract Agreement { decimal(15,2,%1$s) amount; }
                    Role Values { quantum decimal(15,2,%1$s) balance; decimal(15,2,%1$s) amount; }
                    atomic calculate decide(Values v) {
                        decimal(18,6,%1$s) rate = 1 / 3, previous = rate;
                        v.amount = previous;
                    }
                    """.formatted(mode));
            var errors = domain.validateBusinessCalculations();
            assertTrue(errors.toString(), errors.isEmpty());
            var expected = java.math.RoundingMode.valueOf(mode);
            for (String name : java.util.List.of("Ledger", "Agreement", "Values"))
                assertEquals(expected, ((com.servpp.lang.models.SppClass) domain.getSppClass(name)).getField("amount").getDeclaredRoundingMode());
            assertEquals(expected, ((com.servpp.lang.models.SppClass) domain.getSppClass("Values")).getField("balance").getDeclaredRoundingMode());
            assertTrue(domain.numericRoundingWarnings().isEmpty());
        }
        var invalid = compile("""
                domain rules;
                Role Values { decimal(15,2,UNNECESSARY) amount; }
                atomic calculate decide(Values v) { decimal(15,2,BOGUS) rate; }
                """).validateAppDeclarations();
        for (String mode : java.util.List.of("UNNECESSARY", "BOGUS"))
            assertTrue(invalid.toString(), invalid.stream().anyMatch(error -> error.contains("Unsupported numeric rounding mode " + mode)));
    }

    @Test public void numericWarningsTrackExpressionAndCompoundScales() throws Exception {
        SppDomain domain = compile("""
                domain rules;
                Role Values { decimal(15,2) amount; decimal(15,3) rate; }
                atomic calculate decide(Values v) {
                    decimal(15,2) local = v.amount / 3;
                    v.amount = local * v.rate;
                    v.amount += v.rate;
                    v.amount /= 3;
                    v.amount = local + 1.25;
                    v.amount = (v.amount / 3).roundDown(2);
                }
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        var warnings = domain.numericRoundingWarnings();
        assertEquals(warnings.toString(), 4, warnings.size());
        assertTrue(warnings.toString(), warnings.get(0).contains("local may need rounding"));
        assertTrue(warnings.toString(), warnings.subList(1, 4).stream().allMatch(w -> w.contains("v.amount may need rounding")));
    }

    @Test public void quantumWritesRequireTransfersAtTheAssignmentSite() throws Exception {
        String model = "domain rules; Role Wallet { quantum int balance; int copy; }\n";
        for (String update : java.util.List.of("a.balance = 0", "a.balance += 1", "a.balance -= 1",
                "a.balance *= 2", "a.balance /= 2", "a.balance %= 2")) {
            for (String kind : java.util.List.of("atomic calculate", "atomic check", "quantum update")) {
                var errors = compile(model + kind + " change(Wallet a) {\n" + update + "; }").validateBusinessCalculations();
                assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(".spp:3:1 [P0-a]") && e.contains("a -> b : x")));
            }
        }
        assertTrue(compile(model + "quantum update move(Wallet a, Wallet b) { a.balance -> b.copy : 1; }")
                .validateBusinessCalculations().stream().anyMatch(e -> e.contains("quantum parameter attribute")));
        assertTrue(compile(model + "atomic calculate read(Wallet a) { a.copy = a.balance; }")
                .validateBusinessCalculations().isEmpty());
    }

    @Test public void queryCallsAreRejectedAtTheCallSite() throws Exception {
        String model = "domain rules; Role Row { int value; } atomic query read(Row r);\n";
        for (String prefix : java.util.List.of("", "while (true) ", "for (int i=0; i<2; i+= 1) ")) {
            var errors = compile(model + "atomic calculate load(Row r) { " + prefix + "\nread(r); }").validateBusinessCalculations();
            assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(".spp:3:1 [data-access]") && e.contains("array query")));
        }
        var implicit = compile(model + "atomic calculate load(Row r) { while (true) {\nfindRow(r); } }").validateBusinessCalculations();
        assertTrue(implicit.toString(), implicit.stream().anyMatch(e -> e.contains(".spp:3:1 [data-access]") && e.contains("array query")));
        assertTrue(compile(model + "Scenario preview(Row r) { read(r); }").validateScenarioCalls().isEmpty());
        assertThrows(java.io.IOException.class, () -> compile(model + "Scenario preview(Row r) { while (true) { read(r); } }"));
    }

    @Test public void onlyEnumExpressionsSupplyRejectionCodes() throws Exception {
        String model = "domain rules; Enum Fault { INVALID } Role Row { Fault reason; String text; }\n";
        for (String code : java.util.List.of("r.text", "\"INVALID\"", "1")) {
            var errors = compile(model + "atomic check valid(Row r) { require(true,\n" + code + "); }").validateBusinessCalculations();
            assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(".spp:3:1 [require-enum]")));
        }
        assertTrue(compile(model + "atomic check valid(Row r) { require(true, r.reason); require(true, Fault.INVALID); }")
                .validateBusinessCalculations().isEmpty());
    }

    @Test public void rejectNestedServiceCallsButAllowCalculateComposition() throws Exception {
        String model = "domain rules; Role Row { int value; }\n"
                + "atomic calculate twice(Row r) { r.value *= 2; }\n"
                + "atomic check ready(Row r);\nScenario preview(Row r) { ready(r); }\n";
        for (String call : java.util.List.of("ready", "preview")) {
            var errors = compile(model + "atomic calculate compose(Row r) {\n" + call + "(r); }").validateBusinessCalculations();
            assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(".spp:6:1 [service-call]")));
        }
        var nested = compile(model + "Scenario outer(Row r) {\npreview(r); }").validateAppDeclarations();
        assertTrue(nested.toString(), nested.stream().anyMatch(e -> e.contains(".spp:6:1 [service-call]")));
        assertTrue(compile(model + "atomic calculate compose(Row r) { twice(r); }").validateBusinessCalculations().isEmpty());
    }

    @Test public void migrationWarningRetainsSourceLocation() throws Exception {
        String property = "spp.rule.require-enum";
        String previous = System.getProperty(property);
        try {
            System.setProperty(property, "warning");
            var domain = compile("domain rules; Role Row { int value; }\natomic check valid(Row r) { require(true, \"OLD_CODE\"); }");
            assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
            assertEquals(1, domain.migrationWarnings().size());
            assertTrue(domain.migrationWarnings().get(0).contains(".spp:2:"));
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private boolean rejected(String source) {
        try { return !compile(source).validateAppDeclarations().isEmpty(); } catch (Exception failure) { return true; }
    }

    private SppDomain compile(String source) throws Exception {
        Path file = Files.createTempFile("spp-calculation", ".spp"); Files.writeString(file, source);
        SppProject project = new SppProject(); new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules"); domain.dealEntityToRoleMaps(); return domain;
    }
}
