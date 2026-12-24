package com.servpp.service.ngr;

/**
 * An S++ parallel group of a generated scenario (NGR LocalTx (d6)): each member runs on its own thread with the
 * caller's participant identity; the first failed check result of a member becomes the scenario's.
 */
public final class ParallelGroup {
    private ParallelGroup() { }

    /** Runs the members concurrently and waits for all of them; the first failed check result wins. */
    public static void concurrently(Runnable... members) {
        var outcomes = new com.servpp.service.runtime.BusinessChecks.Result[members.length];
        var futures = new java.util.concurrent.CompletableFuture<?>[members.length];
        for (int i = 0; i < members.length; i++) {
            int index = i;
            // The member runs where the caller's ScheduledServices Scope is current (its schedules publish there).
            futures[i] = java.util.concurrent.CompletableFuture.runAsync(com.servpp.service.runtime.ParticipantIdentity.bind(
                    com.servpp.service.runtime.ScheduledServices.bindWorker(() -> {
                var previous = com.servpp.service.runtime.BusinessChecks.scenarioResult();
                com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(null);
                try {
                    members[index].run();
                    outcomes[index] = com.servpp.service.runtime.BusinessChecks.scenarioResult();
                } finally { com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(previous); }
            })));
        }
        try {
            java.util.concurrent.CompletableFuture.allOf(futures).join();
            for (var outcome : outcomes)
                if (outcome != null && !outcome.passed()) {
                    com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(outcome);
                    break;
                }
        } catch (java.util.concurrent.CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) throw runtimeException;
            if (cause instanceof Error error) throw error;
            throw e;
        }
    }
}
