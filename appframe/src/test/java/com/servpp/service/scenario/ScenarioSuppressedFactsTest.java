package com.servpp.service.scenario;

import org.junit.Test;
import java.util.List;
import com.servpp.service.transaction.ScenarioFailures;
import static org.junit.Assert.*;

public class ScenarioSuppressedFactsTest {
    @Test public void preservesPrimaryCodeAndProvidesAllImmediateSecondaryCodesInOrder() {
        var primary = new IllegalStateException("PRIMARY");
        primary.addSuppressed(new IllegalArgumentException("SECONDARY"));
        primary.addSuppressed(new IllegalStateException());
        assertEquals("PRIMARY", ScenarioFailures.code(primary));
        assertEquals(List.of("SECONDARY", "IllegalStateException"), ScenarioFailures.suppressedCodes(primary));
        assertEquals(IllegalStateException.class.getName(), ScenarioFailures.kind(primary));
    }
    @Test public void noSecondaryFailureProducesEmptyCollectionRatherThanNull() {
        var error = new IllegalStateException("PRIMARY");
        assertTrue(ScenarioFailures.suppressedCodes(error).isEmpty());
        assertEquals(0, error.getSuppressed().length);
    }
    @Test public void blankMessageFallsBackToTheExceptionName() {
        assertEquals("IllegalStateException", ScenarioFailures.code(new IllegalStateException(" ")));
    }
    @Test public void missingParticipantIsRejected() {
        var failure = assertThrows(IllegalStateException.class, () -> ScenarioFailures.required(null));
        assertEquals("SCENARIO_FAILURE_PARTICIPANT_REQUIRED", failure.getMessage());
    }
}
