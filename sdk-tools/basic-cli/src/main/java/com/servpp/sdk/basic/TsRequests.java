package com.servpp.sdk.basic;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.sdk.CompilationException;

import java.time.Duration;
import java.util.*;

import static com.servpp.sdk.basic.TsNestEmitter.unsupported;
import static com.servpp.sdk.basic.TsScenarios.parameters;

final class TsRequests {
    private TsRequests() { }

    static boolean coordinated(SppScenario scenario) {
        var scope = scenario.getScopeItem();
        return scope != null && scenario.isIdempotencyExecutionRequired()
                && !scope.isOrderKey()
                && !scope.getIdempotencyKeyPaths().isEmpty();
    }

    static boolean needed(SppDomain domain) {
        return domain.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance)
                .map(SppScenario.class::cast).anyMatch(TsRequests::context);
    }

    static boolean context(SppScenario scenario) {
        return coordinated(scenario) || header(scenario) != null;
    }

    static AppHeader header(SppScenario scenario) {
        var scope = scenario.getScopeItem();
        return scope == null || scope.getScopeDefine() == null ? null : scope.getScopeDefine().getIn();
    }

    static String policy(SppScenario scenario) throws CompilationException {
        var domain = scenario.getDeclaringDomain();
        var rules = domain.getRuleBlock();
        var defaults = rules.getRequestPolicies();
        var scope = scenario.getScopeItem();
        Long retention = rules.isSystemServiceEnabled("idempotency") && scenario.isUpdateEntry()
                ? duration(defaults.getOrDefault("requestIdempotencyRetention", "P3D"), scenario) : null;
        Long window = rules.isSystemServiceEnabled("duplicateGuard")
                ? duration(Objects.requireNonNullElse(scope.getDuplicateWindow(),
                        defaults.getOrDefault("requestDuplicateWindow", "PT5S")), scenario) : null;
        var policy = new LinkedHashMap<String, Object>();
        policy.put("service", domain.getName() + "." + scenario.getFuncName());
        policy.put("retentionMs", retention);
        policy.put("windowMs", window);
        policy.put("keys", requestPaths(scenario, scope.getIdempotencyKeyPaths()));
        policy.put("facts", requestPaths(scenario, scope.getIdempotencyFactsPaths()));
        return TsNestEmitter.json(policy);
    }

    static long duration(String value, SppScenario scenario) throws CompilationException {
        long millis = Duration.parse(value).toMillis();
        if (millis <= 0 || millis > 9_007_199_254_740_991L)
            throw unsupported("request coordination duration on " + scenario.getFuncName());
        return millis;
    }

    private static List<List<String>> requestPaths(SppScenario scenario, List<String> facts) throws CompilationException {
        var paths = new ArrayList<List<String>>();
        for (String fact : facts) {
            var segments = new ArrayList<>(List.of(fact.split("\\.")));
            String first = segments.getFirst();
            var matches = parameters(scenario).stream().filter(parameter -> parameter.getName().equals(first)).toList();
            if (matches.isEmpty()) matches = parameters(scenario).stream()
                    .filter(parameter -> parameter.getType().getName().equals(first)).toList();
            if (matches.size() != 1)
                throw unsupported("unresolved or ambiguous request policy fact " + fact + " on " + scenario.getFuncName());
            segments.set(0, matches.getFirst().getParticipantWireName());
            paths.add(segments);
        }
        return paths;
    }

    static String schema() {
        return """

                CREATE TABLE "SPP_REQUEST_OUTCOMES" (
                  request_key VARCHAR(64) PRIMARY KEY,
                  fingerprint VARCHAR(64) NOT NULL,
                  response TEXT NOT NULL,
                  expires_at TIMESTAMPTZ NOT NULL
                );
                """;
    }
}
