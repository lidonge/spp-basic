package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The SPP {@code prefab} declaration: grammar, compiler checks with stable ids and locations, the hashed artifact. */
public class PrefabDeclarationTest {
    /** A-546: these fixtures exercise balance-dependent amounts on purpose, so the rule is a warning here. */
    @org.junit.BeforeClass public static void amountReadsAreWarnings() { System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", "warning"); }
    @org.junit.AfterClass public static void amountReadsAreErrorsAgain() { System.clearProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"); }
    private static final String FEE = "prefab decimal(18,2) feeByTier(decimal amount, decimal rate, decimal minimum) "
            + "{ return max((amount * rate).roundHalfUp(2), minimum); }\n";
    private static final String ROLES = """
            domain cashflow;
            Role Account { quantum decimal(15,2) balance; }
            Role Bank { quantum decimal(15,2) balance; }
            Role Ask { decimal(15,2) rate; decimal(15,2) minimum; String tag; }
            const decimal flat = 5;
            """;
    private static final String CHARGE = """
            quantum update charge(Account, Bank, Ask) {
                Account.balance -> Bank.balance : feeByTier(Account.balance, Ask.rate, Ask.minimum);
            }
            """;
    private static final String APP = """
            domain cashflow;
            quantumStore ledger { attribute Account.balance; attribute Bank.balance; }
            scope { local { quantum resource(funds, Account.balance, Bank.balance) charge; } }
            """;

    private SppDomain compile(String declarations, String service) throws Exception {
        File dir = Files.createTempDirectory("spp-prefab-test").toFile();
        File spp = new File(dir, "cashflow.spp"), app = new File(dir, "cashflow.app");
        Files.writeString(spp.toPath(), ROLES + declarations + service, StandardCharsets.UTF_8);
        Files.writeString(app.toPath(), APP, StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(spp, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(app, project).compile();
        return project.getSppDomainMap().values().iterator().next();
    }

    private static void assertRule(List<String> errors, String rule, int line) {
        assertTrue(rule + " expected in " + errors, errors.stream().anyMatch(error -> error.contains("[" + rule + "]")
                && error.contains(".spp:" + line + ":")));
    }

    // ------------------------------------------------------------------ the declaration

    @Test
    public void aDeclarationBuildsTheHashedArtifactAndTheTransferLowersToNameAndHash() throws Exception {
        var domain = compile(FEE, CHARGE);
        assertEquals(List.of(), domain.validateBusinessCalculations());
        var artifact = domain.getPrefabArtifacts().get(0);
        assertEquals("feeByTier", artifact.name());
        assertEquals(List.of("amount", "rate", "minimum"), artifact.parameters());
        assertEquals("max(roundHalfUp((@amount * @rate), 2), @minimum)", artifact.body());
        assertEquals(64, artifact.hash().length());
        assertEquals("spp-prefab/1\nfeeByTier\n1\namount,rate,minimum\nmax(roundHalfUp((@amount * @rate), 2), @minimum)",
                artifact.canonicalText());
        var service = (SppService) domain.getSppClass("Charge");
        domain.applyCalculationNumericBinding(((com.servpp.lang.models.SppClass) domain.getSppClass("Account")).getField("balance"));
        domain.applyCalculationNumericBinding(((com.servpp.lang.models.SppClass) domain.getSppClass("Bank")).getField("balance"));
        String java = service.getPhysicalJavaStatements().get(0).getJavaStatement();
        assertTrue(java, java.contains("Prefabs.feeByTier(($qb0_balance), "));
    }

    @Test
    public void aPrefabCallThatReadsNoBalanceIsStillEvaluatedByTheStore() throws Exception {
        var domain = compile(FEE, """
                quantum update charge(Account, Bank, Ask) {
                    Account.balance -> Bank.balance : feeByTier(100, Ask.rate, Ask.minimum);
                }
                """);
        assertEquals(List.of(), domain.validateBusinessCalculations());
        var service = (SppService) domain.getSppClass("Charge");
        domain.applyCalculationNumericBinding(((com.servpp.lang.models.SppClass) domain.getSppClass("Account")).getField("balance"));
        domain.applyCalculationNumericBinding(((com.servpp.lang.models.SppClass) domain.getSppClass("Bank")).getField("balance"));
        String java = service.getPhysicalJavaStatements().get(0).getJavaStatement();
        assertTrue(java, java.contains("Prefabs.feeByTier(new java.math.BigDecimal(\"100\"), "));
    }

    @Test
    public void theHashIsStableAcrossFormattingAndParameterlessPrefabsWork() throws Exception {
        String first = compile(FEE, CHARGE).getPrefabArtifacts().get(0).hash();
        assertEquals(first, compile(FEE, CHARGE).getPrefabArtifacts().get(0).hash());
        String reformatted = "prefab   decimal(18,2)   feeByTier ( decimal amount ,decimal rate,\n decimal minimum )\n"
                + "{\n    return   max( (amount*rate).roundHalfUp(2),minimum ) ;\n}\n";
        assertEquals(first, compile(reformatted, CHARGE).getPrefabArtifacts().get(0).hash());
        // the artifact does not depend on the declared result type or on where the declaration is
        assertEquals(first, compile(FEE.replace("decimal(18,2) feeByTier", "decimal(20,2) feeByTier"), CHARGE)
                .getPrefabArtifacts().get(0).hash());
        assertNotEquals(first, compile(FEE.replace("roundHalfUp", "roundDown"), CHARGE).getPrefabArtifacts().get(0).hash());
        assertNotEquals(first, compile(FEE.replace("decimal rate", "decimal pct").replace("* rate", "* pct"), CHARGE)
                .getPrefabArtifacts().get(0).hash());
        // a parameterless prefab can be declared (the call syntax needs one argument today)
        var constant = compile("prefab decimal(10,2) five() { return 5; }\n", "");
        assertEquals(List.of(), constant.validateBusinessCalculations());
        assertEquals(List.of(), constant.getPrefabArtifacts().get(0).parameters());
    }

    @Test
    public void theNamesPrefabAndReturnStayUsableAsNames() throws Exception {
        var domain = compile("", """
                quantum update charge(Account, Bank, Ask) {
                    decimal(15,2) prefab = 1;
                    Account.balance -> Bank.balance : prefab;
                }
                """);
        assertEquals(List.of(), domain.validateBusinessCalculations());
        assertTrue(domain.getPrefabs().isEmpty());
    }

    // ------------------------------------------------------------------ the compile errors

    @Test
    public void aBodyThatReadsAnythingButItsParametersIsAnImpureReference() throws Exception {
        for (String body : List.of("return amount * Ask.rate;", "return amount * flat;", "return amount * mystery;")) {
            var domain = compile("prefab decimal(18,2) bad(decimal amount) { " + body + " }\n", "");
            assertRule(domain.validateBusinessCalculations(), "SPP_PREFAB_IMPURE_REFERENCE", 6);
            assertNull(body, domain.findPrefab("bad").artifact());
        }
    }

    @Test
    public void aPrefabCallsNeitherAnotherPrefabNorItselfNorAForeignFunction() throws Exception {
        String decls = FEE + "prefab decimal(18,2) twice(decimal a) { return feeByTier(a, 1, 0); }\n"
                + "prefab decimal(18,2) loop(decimal a) { return loop(a); }\n"
                + "prefab decimal(18,2) foreign(decimal a) { return foreignFunction(a); }\n";
        var errors = compile(decls, CHARGE).validateBusinessCalculations();
        assertRule(errors, "SPP_PREFAB_IMPURE_REFERENCE", 7);
        assertRule(errors, "SPP_PREFAB_IMPURE_REFERENCE", 8);
        assertRule(errors, "SPP_PREFAB_IMPURE_REFERENCE", 9);
        assertEquals(errors.toString(), 3, errors.size());
    }

    @Test
    public void aBodyOtherThanOneReturnIsAWrongBodyShape() throws Exception {
        String[] bodies = {
                "{ }", "{ return a; return a + 1; }",
                "{ while (a > 0) a = a - 1; return a; }", "{ for (int i = 0; i < 3; i += 1) a = a + 1; return a; }",
                "{ decimal b = a * 2; return b; }", "{ a = 3; return a; }", "{ if (a > 0) return a; }"};
        for (String body : bodies) {
            var errors = compile("prefab decimal(18,2) bad(decimal a) " + body + "\n", "").validateBusinessCalculations();
            assertRule(errors, "SPP_PREFAB_BODY_SHAPE", 6);
        }
    }

    @Test
    public void aTransferNamingAPrefabThatWasNeverDeclaredIsUnknown() throws Exception {
        var errors = compile("", CHARGE).validateBusinessCalculations();
        assertRule(errors, "SPP_PREFAB_UNKNOWN", 7);
    }

    @Test
    public void aPrefabCanInitializeALocalButCannotBeUsedInConditionsOrAssignments() throws Exception {
        var domain = compile(FEE, """
                quantum update charge(Account, Bank, Ask) {
                    decimal(15,2) fee = feeByTier(100, Ask.rate, Ask.minimum);
                    Account.balance -> Bank.balance : fee;
                }
                """);
        assertEquals(List.of(), domain.validateBusinessCalculations());
        var charge = (SppService) domain.getSppClass("Charge");
        assertTrue(charge.getPhysicalJavaStatements().getFirst().getJavaStatement()
                .contains(".cashflow.catalog.CashflowPrefabs.feeByTier("));
        for (String invalid : List.of(
                "decimal(15,2) fee = 0; fee = feeByTier(1, 2, 3);",
                "if (feeByTier(1, 2, 3) > 0) { Ask.rate = 0; }",
                "decimal(15,2) fee = feeByTier(1, 2, 3) > 0 ? 1 : 0;",
                "Ask.rate = feeByTier(1, 2, 3);")) {
            var errors = compile(FEE, "atomic calculate calculateFee(Ask) { " + invalid + " }").validateBusinessCalculations();
            assertRule(errors, "SPP_PREFAB_MISUSED", 7);
        }
        var check = compile(FEE, """
                atomic check checkFee(Ask) {
                    decimal(15,2) fee = feeByTier(1, 2, 3);
                }
                """).validateBusinessCalculations();
        assertRule(check, "SPP_PREFAB_MISUSED", 8);
    }

    @Test
    public void typesAreChecked() throws Exception {
        assertRule(compile("prefab String bad(decimal a) { return a; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_TYPE_MISMATCH", 6);
        assertRule(compile("prefab decimal(18,2) bad(decimal a) { return a > 0; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_TYPE_MISMATCH", 6);
        assertRule(compile("prefab decimal(18,2) bad(decimal a) { return \"x\"; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_TYPE_MISMATCH", 6);
        assertRule(compile("prefab decimal(18,2) bad(String a) { return 1; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_PARAMETER_TYPE", 6);
        assertRule(compile("prefab decimal(18,2) bad(boolean a) { return 1; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_PARAMETER_TYPE", 6);
        assertRule(compile("prefab decimal(5,9) bad(decimal a) { return a; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_TYPE_MISMATCH", 6);
        // a call: a non-numeric argument, a wrong number of arguments
        assertRule(compile(FEE, CHARGE.replace("Ask.rate", "Ask.tag")).validateBusinessCalculations(), "SPP_PREFAB_TYPE_MISMATCH", 8);
        assertRule(compile(FEE, CHARGE.replace(", Ask.minimum", "")).validateBusinessCalculations(), "SPP_PREFAB_ARGUMENTS", 8);
    }

    @Test
    public void aNameDeclaredTwiceOrNamedLikeABuiltInIsADuplicate() throws Exception {
        assertRule(compile(FEE + FEE, CHARGE).validateBusinessCalculations(), "SPP_PREFAB_DUPLICATE", 7);
        assertRule(compile("prefab decimal(18,2) max(decimal a) { return a; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_DUPLICATE", 6);
        assertRule(compile("prefab decimal(18,2) bad(decimal a, decimal a) { return a; }\n", "").validateBusinessCalculations(), "SPP_PREFAB_DUPLICATE", 6);
        // the first declaration still stands
        var domain = compile(FEE + FEE.replace("max(", "min("), CHARGE);
        assertEquals(1, domain.getPrefabArtifacts().size());
        assertNotNull(domain.getPrefabArtifacts().get(0));
        assertTrue(domain.getPrefabArtifacts().get(0).body().startsWith("max("));
        assertFalse(domain.validateBusinessCalculations().isEmpty());
    }
}
