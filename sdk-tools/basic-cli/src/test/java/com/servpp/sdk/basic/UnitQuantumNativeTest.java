package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests of quantum updates whose body is more than one transfer, on native (the reference) for the shop of
 * resources/unit-quantum: the runner dispatches to the named update, runs its whole body on the given participants and
 * checks the expectations against the journal of that one command, which holds one net movement per balance. The same
 * suites run on Spring ({@link UnitQuantumSpringTest}) and TypeScript ({@link UnitQuantumTsTest}).
 */
public class UnitQuantumNativeTest {
    static final int DISPATCH = 15;
    static final String BALANCES = "quantum-balances.spptest";
    static final List<String> PROBES = List.of(BALANCES, "quantum-fixtures.spptest", "quantum-opening.spptest",
            "quantum-members.spptest");
    static final int AFTER = 2;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "unit-quantum").toAbsolutePath(); }

    /** Updates whose body neither Spring nor TypeScript settles (their scenarios do not build on those targets). */
    static Path unsettled() { return Path.of("src", "test", "resources", "unit-quantum-unsettled").toAbsolutePath(); }

    @Test public void everyLegOfTheUpdateIsChecked() throws Throwable {
        assertPassed(run("quantum-dispatch.spptest"), DISPATCH);
    }

    @Test public void aLegTheUpdateDidNotMoveFails() throws Throwable {
        checkNative("quantum-dispatch-wrong.spptest", fixture());
    }

    @Test public void balancesAndFixtureAssertionsMatchTheJournal() throws Throwable {
        for (String suite : PROBES) checkNative(suite, fixture());
        checkNative(BALANCES, withoutCallers(temporary));
    }

    static Path withoutCallers(TemporaryFolder temporary) throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.createDirectory(root.resolve("shop"));
        for (String file : List.of("shop.spp", "shop.app", "shop.phy", BALANCES)) {
            Path relative = file.equals(BALANCES) ? Path.of(file) : Path.of("shop", file);
            String content = Files.readString(fixture().resolve(relative))
                    .replaceAll("(?m)^Scenario checkout(?:More|Back|Skip).*\\R", "")
                    .replace(" checkoutMore; checkoutBack; checkoutSkip;", "");
            Files.writeString(root.resolve(relative), content);
        }
        return root;
    }

    private void checkNative(String suite, Path source) throws Throwable {
        var outcomes = UnitTechKeyNativeTest.runNative(temporary, source, suite);
        checkCases(suite, outcomes.keySet(), false);
        outcomes.forEach((name, failure) -> {
            System.out.println("[unit-quantum native] " + suite + " " + name + " "
                    + (failure == null ? "PASS" : failure.getMessage().lines().findFirst().orElseThrow()));
            if (failure != null) assertEquals(name, "com.servpp.service.test.SppTestFailure", failure.getClass().getName());
            checkFailure(suite, name, failure == null ? null : failure.getMessage(), "native");
        });
    }

    // Each negative case must fail at its own statement, after the update has run.
    static void checkCases(String suite, Set<String> names, boolean spring) throws Exception {
        var expected = Files.readAllLines(fixture().resolve(suite)).stream()
                .filter(line -> line.startsWith("unit test "))
                .map(line -> line.split("\"")[1])
                .map(name -> spring ? SpringDomainEmitter.typeWords(suite.split("\\.")[0])
                        + SpringDomainEmitter.typeWords(name) + "Test" : name).toList();
        assertEquals(suite, expected.size(), names.size());
        assertEquals(suite, Set.copyOf(expected), names);
    }

    static void checkFailure(String suite, String name, String message, String target) {
        String title = name.replace(" ", "").toLowerCase(java.util.Locale.ROOT);
        String expected = switch (title) {
            case "mixedstale", "memberstale" -> "3 == 0";
            case "samerow" -> target.equals("native") ? "does not match before value" : "ambiguous unit balance";
            case "mixedcasestale" -> "-12 == 0";
            case "singlestale" -> "-10 == 0";
            case "reversenegative" -> "Invalid transfer amount";
            case "inlinewrong", "fixturewrong" -> "expect transfer Buyer B.wallet -> Merchant M.cash : 10";
            case "onelegofabalancethatmovedtwicefails" -> "expect transfer Buyer B-1.wallet -> Merchant M-1.cash : 10";
            case "naminganotherdestinationfails" -> "expect transfer Buyer B-1.wallet -> Merchant M-9.cash : 10";
            case "naminganotheramountfails" -> "expect transfer Buyer B-1.points -> Partner P-1.cash : 3";
            case "theelselegofaguardthatholdsfails" -> "expect transfer Buyer B-1.wallet -> Merchant M-1.cash : 6";
            case "atransferunderaguardthatfailsfails" -> "expect transfer Buyer B-1.wallet -> Merchant M-1.cash : 4";
            case "onelegtooneofseveralmembersfails" -> "expect transfer Buyer B-1.wallet -> Merchant M-1.cash : 3";
            case "fixturecountzero" -> "journal count 0";
            case "countingacommandforaguardthatfailsfails" -> "journal count 1";
            case "countingacommandperlegfails" -> "journal count 2";
            default -> null;
        };
        if (suite.equals("quantum-opening.spptest") && !title.equals("rejectedstale") && !title.equals("reversenegative"))
            expected = "quantum conservation violated";
        if (expected == null) {
            assertNull(name, message);
            return;
        }
        assertNotNull(name + " should fail", message);
        String detail = name + ": " + message;
        if (expected.startsWith("journal count")) {
            int count = Integer.parseInt(expected.substring(expected.length() - 1));
            int actual = count == 1 ? 0 : 1;
            String assertion = switch (target) {
                case "native" -> expected;
                case "spring" -> "expected: <" + count + "> but was: <" + actual + ">";
                default -> "journal count: expected " + (actual == 0 ? "+0" : "1") + " to be " + (count == 0 ? "+0" : count);
            };
            assertTrue(detail, message.contains(assertion));
        } else if (expected.contains(" == ") && target.equals("native")) {
            String path = switch (title) {
                case "mixedstale" -> "merchant.cash";
                case "memberstale" -> "basket.items.0.cash";
                case "mixedcasestale" -> "buyer.WALLET";
                default -> "buyer.wallet";
            };
            assertTrue(detail, message.contains("expect " + path + " == 0")
                    && message.contains("actual:   " + expected.split(" ")[0] + ".00"));
        } else if (expected.startsWith("expect transfer")) {
            String statement = message.split(";", 2)[0].replaceAll("([A-Za-z]+)\\.([A-Za-z]+)\\[([^]]+)\\]", "$1 $3.$2");
            assertTrue(detail, statement.replace(" ", "").replace("\"", "").contains(expected.replace(" ", "")));
        } else {
            assertTrue(detail, message.replace(" ", "").contains(expected.replace(" ", "")));
        }
    }

    @Test public void aMovedBalanceReadsAfterTheUpdate() throws Throwable {
        assertPassed(run("quantum-after.spptest"), AFTER);
    }

    /** The shapes that Spring and TypeScript keep outside unit dispatch run on native. */
    @Test public void theShapesOutsideTheSettledStatementsRunOnNative() throws Throwable {
        assertPassed(run("quantum-checked.spptest"), 1);
        for (String suite : new String[]{"quantum-bound.spptest", "quantum-local.spptest"})
            assertPassed(UnitTechKeyNativeTest.runNative(temporary, unsettled(), suite), 1);
    }

    private Map<String, Throwable> run(String suite) throws Throwable {
        return UnitTechKeyNativeTest.runNative(temporary, fixture(), suite);
    }

    private static void assertPassed(Map<String, Throwable> outcomes, int count) throws Throwable {
        for (var outcome : outcomes.entrySet()) {
            if (outcome.getValue() != null) throw outcome.getValue();
            assertNull(outcome.getKey(), outcome.getValue());
        }
        assertEquals(outcomes.keySet().toString(), count, outcomes.size());
        assertTrue(count > 0);
    }
}
