package com.servpp.service.interfaces;

import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;

/** Runs one front-end scenario and reports its business outcome; a rejection is an outcome, not an exception. */
@FunctionalInterface
public interface ScenarioExecutor {
    record Outcome(boolean passed, String code) { }

    Outcome execute(String service, Object request);

    static ScenarioExecutor of(LocalGeneratedServiceRuntime runtime) {
        return (service, request) -> {
            var previous = BusinessChecks.scenarioResult();
            try {
                runtime.executeGeneratedService(service, request);
                var result = BusinessChecks.scenarioResult();
                return new Outcome(result.passed(), result.code());
            } finally {
                BusinessChecks.restoreScenarioResult(previous);
            }
        };
    }
}
