package com.servpp.service.transaction;


/** Accesses generated system result models without coupling the runtime to business domains. */
public final class ScenarioResults {
    private ScenarioResults() { }
    public static void initialize(Object result) {
        write(result, "Status", "PENDING"); write(result, "Handled", false); write(result, "Failure", null);
        com.servpp.service.runtime.ParticipantIdentity.confirm(result, true);
    }
    public static void complete(Object result) {
        if ("PENDING".equals(read(result, "Status")))
            write(result, "Status", com.servpp.service.runtime.BusinessChecks.scenarioResult().passed() ? "SUCCEEDED" : "REJECTED");
    }
    public static void attach(Object contract, Object result) { write(contract, "ResultInfo", result); }
    static Object newFailure(Object result) {
        Object failure = com.servpp.service.ngr.ModelFacts.newNested(result, "Failure");
        write(result, "Failure", failure);
        com.servpp.service.runtime.ParticipantIdentity.confirm(failure, true);
        return failure;
    }
    static Object read(Object target, String name) { return com.servpp.service.ngr.ModelFacts.readDeclared(target, name); }
    static void write(Object target, String name, Object value) { com.servpp.service.ngr.ModelFacts.writeDeclared(target, name, value); }
}
