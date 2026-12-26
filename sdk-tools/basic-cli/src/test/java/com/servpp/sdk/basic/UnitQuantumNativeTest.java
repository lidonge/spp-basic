package com.servpp.sdk.basic;

import java.nio.file.Path;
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
    static final int WRONG = 8;
    static final int AFTER = 2;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "unit-quantum").toAbsolutePath(); }

    /** Updates whose body neither Spring nor TypeScript settles (their scenarios do not build on those targets). */
    static Path unsettled() { return Path.of("src", "test", "resources", "unit-quantum-unsettled").toAbsolutePath(); }

    @Test public void everyLegOfTheUpdateIsChecked() throws Throwable {
        assertPassed(run("quantum-dispatch.spptest"), DISPATCH);
    }

    @Test public void aLegTheUpdateDidNotMoveFails() throws Throwable {
        var outcomes = run("quantum-dispatch-wrong.spptest");
        assertEquals(outcomes.keySet().toString(), WRONG, outcomes.size());
        outcomes.forEach((name, failure) -> {
            assertNotNull(name + " should fail", failure);
            System.out.println("[unit-quantum native] " + name + " fails: " + String.valueOf(failure.getMessage()).lines().findFirst().orElse(""));
        });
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
