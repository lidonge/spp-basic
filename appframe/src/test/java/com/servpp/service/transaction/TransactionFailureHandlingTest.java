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
