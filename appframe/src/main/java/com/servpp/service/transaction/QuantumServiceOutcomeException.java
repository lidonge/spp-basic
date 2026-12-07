package com.servpp.service.transaction;

public class QuantumServiceOutcomeException extends IllegalStateException {
    private final com.servpp.service.quantum.settlement.SettlementResponse.Outcome outcome;

    public QuantumServiceOutcomeException(com.servpp.service.quantum.settlement.SettlementResponse.Outcome outcome, String message) {
        super(message);
        this.outcome = outcome;
    }

    public QuantumServiceOutcomeException(com.servpp.service.quantum.settlement.SettlementResponse.Outcome outcome,
                                          String message, Throwable cause) {
        super(message, cause);
        this.outcome = outcome;
    }

    public com.servpp.service.quantum.settlement.SettlementResponse.Outcome getOutcome() {
        return outcome;
    }
}
