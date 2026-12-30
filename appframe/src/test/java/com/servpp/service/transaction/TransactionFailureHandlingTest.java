package com.servpp.service.transaction;

import java.util.List;
import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class TransactionFailureHandlingTest {
    public static class FailureInfo extends com.servpp.service.ngr.TestModel {
        private String code, reason, serviceName, resourceName, phase, transactionOutcome, recoveryStatus, attribute, actualValue, minimum, maximum;
        private List<String> causes, suppressedCodes;
        public String getCode(){return code;} public void setCode(String v){code=v;}
        public String getReason(){return reason;} public void setReason(String v){reason=v;}
        public String getServiceName(){return serviceName;} public void setServiceName(String v){serviceName=v;}
        public String getResourceName(){return resourceName;} public void setResourceName(String v){resourceName=v;}
        public String getPhase(){return phase;} public void setPhase(String v){phase=v;}
        public String getTransactionOutcome(){return transactionOutcome;} public void setTransactionOutcome(String v){transactionOutcome=v;}
        public String getRecoveryStatus(){return recoveryStatus;} public void setRecoveryStatus(String v){recoveryStatus=v;}
        public String getAttribute(){return attribute;} public void setAttribute(String v){attribute=v;}
        public String getActualValue(){return actualValue;} public void setActualValue(String v){actualValue=v;}
        public String getMinimum(){return minimum;} public void setMinimum(String v){minimum=v;}
        public String getMaximum(){return maximum;} public void setMaximum(String v){maximum=v;}
        public List<String> getCauses(){return causes;} public void setCauses(List<String> v){causes=v;}
        public List<String> getSuppressedCodes(){return suppressedCodes;} public void setSuppressedCodes(List<String> v){suppressedCodes=v;}
    }
    public static class ResultInfo extends com.servpp.service.ngr.TestModel {
        private String status; private Boolean handled; private FailureInfo failure;
        public String getStatus(){return status;} public void setStatus(String v){status=v;}
        public Boolean getHandled(){return handled;} public void setHandled(Boolean v){handled=v;}
        public FailureInfo getFailure(){return failure;} public void setFailure(FailureInfo v){failure=v;}
    }
    public static class Agreement extends com.servpp.service.ngr.TestModel {
        private ResultInfo resultInfo;
        public ResultInfo getResultInfo(){return resultInfo;} public void setResultInfo(ResultInfo v){resultInfo=v;}
    }
    /** A contract participant with a request value (native-fail-restore). */
    public static class Tally extends com.servpp.service.ngr.TestModel {
        private ResultInfo resultInfo; private Long visited; private List<String> marks = new ArrayList<>();
        public ResultInfo getResultInfo(){return resultInfo;} public void setResultInfo(ResultInfo v){resultInfo=v;}
        public Long getVisited(){return visited;} public void setVisited(Long v){visited=v;}
        public List<String> getMarks(){return marks;} public void setMarks(List<String> v){marks=v;}
    }
    private static Tally tally() { var tally = new Tally(); tally.setVisited(3L); tally.getMarks().add("request"); return tally; }
    private static void scribble(Tally tally) { tally.setVisited(tally.getVisited() + 1); tally.getMarks().add("transaction"); }

    @Test public void rolledBackTransactionRestoresParticipantsInPlaceBeforeDisposition() {
        var result = new ResultInfo(); var tally = tally(); var marks = tally.getMarks(); var failure = new IllegalStateException("FROZEN");
        TransactionFailureHandling.execute(result, tally, new Object[]{tally}, () -> {
            scribble(tally); TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK); throw failure;
        }, () -> {
            assertEquals(Long.valueOf(3), tally.getVisited());
            assertSame(marks, tally.getMarks()); assertEquals(List.of("request"), marks);
            // the ResultInfo is still the same object and its facts are written after the restore
            assertSame(result, tally.getResultInfo());
            assertEquals("FAILED", result.getStatus()); assertFalse(result.getHandled());
            assertEquals("ROLLED_BACK", result.getFailure().getRecoveryStatus()); assertEquals("FROZEN", result.getFailure().getCode());
            tally.setVisited(tally.getVisited() + 2000);
        });
        assertEquals(Long.valueOf(2003), tally.getVisited()); assertTrue(result.getHandled()); assertSame(result, tally.getResultInfo());
    }
    @Test public void reversedTransactionWithAnUnreportedOutcomeRestoresParticipants() {
        // LocalBlocks.runStages: quantum stage reversed, no compensation mirror, outcome stays UNREPORTED
        var result = new ResultInfo(); var tally = tally(); var failure = new IllegalStateException("ORDINARY_STAGE_FAILED");
        TransactionFailureHandling.recordReversed(failure);
        TransactionFailureHandling.execute(result, tally, new Object[]{tally}, () -> { scribble(tally); throw failure; }, () -> {
            assertEquals(TransactionOutcomes.Outcome.UNREPORTED, TransactionOutcomes.outcome(failure));
            assertEquals("REVERSED", result.getFailure().getRecoveryStatus());
            assertEquals(Long.valueOf(3), tally.getVisited()); assertEquals(List.of("request"), tally.getMarks());
        });
        assertTrue(result.getHandled());
    }
    @Test public void unconfirmedRecoveryDoesNotRestoreParticipants() {
        for (var outcome : List.of(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.Outcome.UNREPORTED)) {
            var result = new ResultInfo(); var tally = tally(); var failure = new IllegalStateException("COMMIT_CONFIRMATION_LOST");
            if (outcome != TransactionOutcomes.Outcome.UNREPORTED) TransactionOutcomes.record(failure, outcome);
            assertSame(failure, assertThrows(IllegalStateException.class, () -> TransactionFailureHandling.execute(result, tally,
                    new Object[]{tally}, () -> { scribble(tally); throw failure; }, () -> {
                        assertEquals("RECOVERY_REQUIRED", result.getFailure().getRecoveryStatus());
                        assertEquals(Long.valueOf(4), tally.getVisited());
                    })));
            assertEquals(Long.valueOf(4), tally.getVisited()); assertEquals(List.of("request", "transaction"), tally.getMarks());
            assertFalse(result.getHandled());
        }
    }
    @Test public void committedTransactionKeepsItsParticipantWrites() {
        var result = new ResultInfo(); ScenarioResults.initialize(result); var tally = tally();
        TransactionFailureHandling.execute(result, tally, new Object[]{tally}, () -> scribble(tally), () -> fail("fail must not run"));
        assertEquals(Long.valueOf(4), tally.getVisited()); assertEquals(List.of("request", "transaction"), tally.getMarks());
    }
    @Test public void confirmedRecoveryPrecedesDispositionAndExposesFailureFacts() {
        var order = new ArrayList<String>(); var result = new ResultInfo(); var agreement = new Agreement();
        var failure = new IllegalStateException("STOCK_BOUND", new IllegalStateException("INSUFFICIENT_STOCK"));
        TransactionFailureHandling.recordOrigin(failure,"reserveStock","stockLedger","EXECUTION");
        TransactionFailureHandling.execute(result,agreement, () -> {
            order.add("recover"); TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK); throw failure;
        }, () -> {
            assertEquals(List.of("recover"),order);
            assertSame(result,agreement.getResultInfo());
            assertEquals("reserveStock",result.getFailure().getServiceName());
            assertEquals(List.of("INSUFFICIENT_STOCK"),result.getFailure().getCauses());
            order.add("retain application");
        });
        assertEquals(List.of("recover","retain application"),order);
        assertEquals("FAILED",result.getStatus()); assertTrue(result.getHandled());
    }
    @Test public void failedRollbackOverridesARefusalInsideTheTransaction() {
        var refusal = new ScenarioRequestRefusal("SCENARIO_LOOP_BOUND_EXCEEDED");
        var failure = new IllegalStateException("ROLLBACK_FAILED", refusal);
        TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
        var answer = assertThrows(RuntimeException.class, () -> TransactionFailureHandling.execute(
                new ResultInfo(), new Agreement(), () -> { throw failure; }, () -> fail("disposition ran")));
        assertEquals(com.servpp.service.runtime.FailureClassification.Kind.OUTCOME_UNKNOWN,
                com.servpp.service.runtime.FailureClassification.classify(answer));
        assertSame(failure, answer);
    }

    @Test public void aRefusalInTheDispositionCannotHideAnUncertainTransaction() {
        var failure = new IllegalStateException("ROLLBACK_FAILED");
        TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
        var answer = assertThrows(RuntimeException.class, () -> TransactionFailureHandling.execute(
                new ResultInfo(), new Agreement(), () -> { throw failure; },
                () -> { throw new ScenarioRequestRefusal("SCENARIO_LOOP_BOUND_EXCEEDED"); }));
        assertSame(failure, answer);
    }

    @Test public void aRefusalInsideAnUncertainTransactionOfTheDispositionIsNotAnswered() {
        for (var outcome : List.of(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.Outcome.COMMITTED)) {
            var failure = new IllegalStateException("REJECTED");
            TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
            var inner = new IllegalStateException("OUTCOME_LOST", new ScenarioRequestRefusal("SCENARIO_LOOP_BOUND_EXCEEDED"));
            TransactionOutcomes.record(inner, outcome);
            var answer = assertThrows(RuntimeException.class, () -> TransactionFailureHandling.execute(
                    new ResultInfo(), new Agreement(), () -> { throw failure; },
                    // a scenario called by the failure block runs its own transaction
                    () -> TransactionFailureHandling.execute(new ResultInfo(), new Agreement(),
                            () -> { throw inner; }, () -> fail("disposition ran"))));
            assertSame(outcome.name(), inner, answer);
        }
    }

    @Test public void uncertainOutcomeAllowsRecordingButStillPropagatesOriginalFailure() {
        var result = new ResultInfo(); var failure = new IllegalStateException("COMMIT_CONFIRMATION_LOST");
        TransactionOutcomes.record(failure,TransactionOutcomes.Outcome.UNKNOWN);
        assertSame(failure,assertThrows(IllegalStateException.class, () -> TransactionFailureHandling.execute(result,new Agreement(),
                () -> { throw failure; }, () -> assertEquals("RECOVERY_REQUIRED",result.getFailure().getRecoveryStatus()))));
        assertFalse(result.getHandled());
    }
    @Test public void failedDispositionPreservesPrimaryFailureAndItsAdditionalCause() {
        var result = new ResultInfo(); var primary = new IllegalStateException("STOCK_BOUND");
        var secondary = new IllegalStateException("REJECTION_SAVE_FAILED");
        TransactionOutcomes.record(primary,TransactionOutcomes.Outcome.ROLLED_BACK);
        assertSame(primary,assertThrows(IllegalStateException.class, () -> TransactionFailureHandling.execute(result,new Agreement(),
                () -> { throw primary; }, () -> { throw secondary; })));
        assertArrayEquals(new Throwable[]{secondary},primary.getSuppressed()); assertFalse(result.getHandled());
        assertEquals("STOCK_BOUND",result.getFailure().getCode());
        assertEquals(List.of("REJECTION_SAVE_FAILED"),result.getFailure().getSuppressedCodes());
    }
    @Test public void completedReversalIsDistinctFromLocalRollback() {
        var result = new ResultInfo(); var failure = new IllegalStateException("ORDINARY_STAGE_FAILED");
        TransactionFailureHandling.recordReversed(failure);
        TransactionFailureHandling.execute(result,new Agreement(),() -> { throw failure; },
                () -> assertEquals("REVERSED",result.getFailure().getRecoveryStatus()));
        assertTrue(result.getHandled());
    }
    @Test public void successfulTransactionDoesNotRunFailOrProduceFailureFacts() {
        var result = new ResultInfo(); ScenarioResults.initialize(result);
        TransactionFailureHandling.execute(result,new Agreement(),() -> {},() -> fail("fail must not run"));
        ScenarioResults.complete(result); assertEquals("SUCCEEDED",result.getStatus()); assertNull(result.getFailure());
    }

    private static class EqualFailure extends IllegalStateException {
        EqualFailure(String message){super(message);}
        public boolean equals(Object other){return other instanceof EqualFailure;}
        public int hashCode(){return 1;}
    }
    @Test public void failureMetadataUsesExactIdentityEvenWhenExceptionsCompareEqual() {
        var first = new EqualFailure("FIRST"); var second = new EqualFailure("SECOND");
        TransactionFailureHandling.recordOrigin(first,"firstService","records","EXECUTION");
        TransactionFailureHandling.recordOrigin(second,"secondService","records","EXECUTION");
        for (var failure : List.of(first,second)) {
            TransactionOutcomes.record(failure,TransactionOutcomes.Outcome.ROLLED_BACK);
            var result = new ResultInfo();
            TransactionFailureHandling.execute(result,new Agreement(),() -> { throw failure; },
                    () -> assertEquals(failure == first ? "firstService" : "secondService",result.getFailure().getServiceName()));
        }
    }

}
