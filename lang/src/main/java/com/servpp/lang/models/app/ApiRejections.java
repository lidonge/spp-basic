package com.servpp.lang.models.app;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.expr.*;

import java.util.*;

/** Static candidates from the resolved service graph, including guarded calls and local providers. */
public final class ApiRejections {
    private final Set<SppService> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> codes = new TreeSet<>();

    private ApiRejections() { }

    public static Map<Integer, Set<String>> responses(SppService entry, Map<String, Integer> statuses, Integer fallback) {
        var graph = new ApiRejections();
        graph.visit(entry);
        var responses = new TreeMap<Integer, Set<String>>();
        // APP mappings also cover rejections from opaque adapters with no local check body.
        if (graph.codes.isEmpty()) graph.codes.addAll(statuses.keySet());
        for (String code : graph.codes) {
            int status = statuses.getOrDefault(code, fallback == null ? defaultStatus(code) : fallback);
            if (status >= 400) responses.computeIfAbsent(status, ignored -> new TreeSet<>()).add(code);
        }
        if (fallback != null && fallback >= 400) responses.computeIfAbsent(fallback, ignored -> new TreeSet<>());
        return responses;
    }

    /** Keep aligned with RestProblems and the Nest ProblemFilter for dynamic rejections. */
    private static int defaultStatus(String code) {
        if (code.equals("PERSISTENCE_NOT_FOUND")) return 400;
        if (code.equals("PARTICIPANT_NOT_IDENTIFIED") || code.endsWith("_NOT_FOUND")) return 404;
        if (code.endsWith("_ALREADY_EXISTS") || code.endsWith("_REUSED") || code.contains("STALE")
                || code.equals("REQUEST_IN_PROGRESS") || code.equals("REQUEST_RECOVERY_REQUIRED")) return 409;
        if (code.startsWith("INVALID_") || code.endsWith("_REQUIRED") || code.equals("MALFORMED_REQUEST")) return 400;
        return 400;
    }

    private void visit(SppService service) {
        if (service == null || !visited.add(service)) return;
        visit(service.getLocalServiceProvider());
        if (service.getServiceBody() != null) calls(service.getServiceBody().getSppServiceCallList());
        checks(service.getDeclaredJavaStatements());
        if (service.isDeclaredQuantumService()) {
            codes.add("QUANTUM_BOUND_REJECTED");
            codes.add("QUANTUM_TRANSFER_INVALID_AMOUNT");
            codes.add("QUANTUM_AMOUNT_ARITHMETIC");
            codes.add("PERSISTENCE_NOT_FOUND");
        }
    }

    private void calls(List<IServiceBodyStatement> statements) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getIdentityTarget() != null) codes.add("PARTICIPANT_NOT_IDENTIFIED");
                if (call.isUniqueRead()) literal(call.getUniqueCodeJava());
                calls(call.getGuardStatements());
                visit(call.getCallee());
            } else if (statement instanceof ServiceBaseBody block) {
                if (block instanceof LoopBlock) codes.add(ScenarioLoopRules.BOUND_EXCEEDED);
                calls(block.getSppServiceCallList());
            }
        }
    }

    private void literal(String quoted) {
        if (quoted == null || quoted.length() < 2 || !quoted.startsWith("\"") || !quoted.endsWith("\"")) return;
        String value = quoted.substring(1, quoted.length() - 1);
        try {
            codes.add(value.translateEscapes());
        } catch (IllegalArgumentException unsupportedEscape) {
            codes.add(value);
        }
    }

    private void checks(List<IJavaStatement> statements) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof RequireStatement require) {
                var code = require.getRejectionCode();
                if (require.isQuantumConstraint()) codes.add("QUANTUM_CONSTRAINT_REJECTED");
                else if (code instanceof EnumValue member) codes.add(member.getValue());
                else if (code instanceof Literal value) literal(value.getValue());
                else if (code != null && code.getReturnType() instanceof SppEnum enumeration)
                    for (var member : enumeration.getItems()) codes.add(member.getWireValue());
            } else if (statement instanceof CalculationRule rule) {
                checks(rule.getWhenTrue());
                checks(rule.getWhenFalse());
            } else if (statement instanceof CalculationControl control) checks(control.children());
            else if (statement instanceof CalculationServiceCall call) visit(call.callee);
        }
    }
}
